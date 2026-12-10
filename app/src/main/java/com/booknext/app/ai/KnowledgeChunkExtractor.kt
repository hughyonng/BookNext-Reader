package com.booknext.app.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/**
 * 调用一个已选好的生成器做 V2 分块抽取。这里只负责一次调用、解析和基本校验；
 * 拆分重试、逐章事务写入、实体归并由上层流水线负责。
 */
object KnowledgeChunkExtractor {
    data class Result(
        val draft: KnowledgeChunkDraft?,
        val failed: Boolean,
        val formatMismatch: Boolean = false,
        val errorMessage: String? = null,
        val raw: String = "",
        val resultCategory: String = if (failed) "parse_error" else "success",
        val failureType: KnowledgeCallFailure = KnowledgeCallFailure.NONE,
        val failedChapterIds: Set<Int> = emptySet(),
        val droppedEvents: Int = 0,
        val droppedEntities: Int = 0,
        val finishReason: String? = null,
        val chapterStates: Map<Int, KnowledgeChapterExtractionState> = emptyMap(),
        val eventStates: Map<Int, KnowledgeExtractionCompletion> = emptyMap(),
    ) {
        val completeChapterIds: Set<Int>
            get() = chapterStates.filterValues { it.countsAsComplete }.keys
    }

    private val chTag = Regex("""(?i)<CH\s+[^>]*?\bid\s*=""")
    private val closeChapterTag = Regex("""(?i)</CH\s*>""")

    suspend fun extract(
        generator: TextGenerator,
        title: String,
        author: String,
        chapters: List<BookChapter>,
        includeBlockSummary: Boolean,
        attempt: Int = 1,
        forceEvents: Boolean = false,
        localPass: KnowledgeLocalPass? = null,
        knownCharacters: List<String> = emptyList(),
    ): Result {
        if (chapters.isEmpty()) return Result(null, failed = true, errorMessage = "没有待抽取章节")
        if (localPass != null && chapters.size != 1) {
            return Result(null, failed = true, errorMessage = "本地分遍抽取每次必须只处理一章")
        }
        val basicLocal = generator.isLocal && !forceEvents
        val eventsRequired = localPass == KnowledgeLocalPass.EVENTS || (localPass == null && !basicLocal)
        val messages = if (localPass != null) {
            KnowledgeChunkPrompts.localPassMessages(
                title = title,
                author = author,
                chapter = chapters.single(),
                pass = localPass,
                knownCharacters = knownCharacters,
            )
        } else {
            KnowledgeChunkPrompts.messages(
                title,
                author,
                chapters,
                includeBlockSummary,
                includeEvents = !basicLocal,
            )
        }
        val calculatedTokens = KnowledgeBatchPlanner.maxTokensFor(generator, chapters, includeBlockSummary)
        val maxTokens = when {
            localPass != null -> minOf(localPass.maxOutputTokens, generator.outputTokenLimit)
                .coerceAtLeast(1_200)
            basicLocal -> minOf(calculatedTokens, 1_400 + if (includeBlockSummary) 600 else 0)
            else -> calculatedTokens
        }
        val trace = KnowledgeCallLogger.start(
            bookTitle = title,
            model = generator.label,
            chapterNumbers = chapters.map { it.index + 1 },
            attempt = attempt,
            messages = messages,
            maxTokens = maxTokens,
            passLabel = localPass?.let { "第 ${it.index}/3 遍 · ${it.label}" },
        )
        KnowledgeLiveStatus.start(trace)
        val startedAt = System.nanoTime()
        var resultCategory = "unknown"
        var rawForLog = ""
        var errorForLog: String? = null
        var droppedEventsForLog = 0
        var droppedEntitiesForLog = 0
        try {
            val complete = withContext(trace) {
                generator.complete(
                    messages,
                    maxTokens = maxTokens,
                    temperature = ChapterExtractor.TEMPERATURE,
                )
            }
            if (complete != null) {
                val value = complete.getOrElse { error ->
                    val failureType = KnowledgeRetryPolicy.classify(error)
                    resultCategory = KnowledgeRetryPolicy.category(failureType)
                    errorForLog = error.message ?: "模型请求失败"
                    return Result(
                        null,
                        failed = true,
                        errorMessage = errorForLog,
                        resultCategory = resultCategory,
                        failureType = failureType,
                        finishReason = trace.finishReason,
                    )
                }
                rawForLog = value
                KnowledgeLiveStatus.validating(trace)
                if (value.isBlank()) {
                    resultCategory = "empty_response"
                    errorForLog = "模型返回空内容，未生成任何章节知识"
                    return Result(
                        null,
                        failed = true,
                        errorMessage = errorForLog,
                        resultCategory = resultCategory,
                        failureType = KnowledgeCallFailure.EMPTY_RESPONSE,
                        finishReason = trace.finishReason,
                    )
                }
                val parsed = parseResult(
                    raw = value,
                    chapters = chapters,
                    includeBlockSummary = includeBlockSummary,
                    localFallback = generator.isLocal && localPass == null,
                    localModel = generator.isLocal,
                    localPass = localPass,
                    finishReason = trace.finishReason,
                    eventsRequired = eventsRequired,
                )
                droppedEventsForLog = parsed.droppedEvents
                droppedEntitiesForLog = parsed.droppedEntities
                resultCategory = parsed.resultCategory
                errorForLog = parsed.errorMessage
                return parsed
            }
            val raw = StringBuilder()
            var failure: String? = null
            withContext(trace) {
                generator.stream(
                    messages,
                    maxTokens = maxTokens,
                    temperature = ChapterExtractor.TEMPERATURE,
                ).collect { chunk ->
                    when (chunk) {
                        is AiChunk.Text -> raw.append(chunk.text)
                        is AiChunk.Failed -> failure = chunk.message
                        AiChunk.Done -> Unit
                        is AiChunk.Stalled -> Unit
                    }
                }
            }
            rawForLog = raw.toString()
            KnowledgeLiveStatus.validating(trace)
            if (failure != null) {
                val failureType = KnowledgeRetryPolicy.classify(AiException(failure))
                resultCategory = KnowledgeRetryPolicy.category(failureType)
                errorForLog = failure
                return Result(
                    null,
                    failed = true,
                    errorMessage = failure,
                    raw = rawForLog,
                    resultCategory = resultCategory,
                    failureType = failureType,
                    finishReason = trace.finishReason,
                )
            }
            if (raw.isBlank()) {
                resultCategory = "empty_response"
                errorForLog = "模型返回空内容，未生成任何章节知识"
                return Result(
                    null,
                    failed = true,
                    errorMessage = errorForLog,
                    raw = rawForLog,
                    resultCategory = resultCategory,
                    failureType = KnowledgeCallFailure.EMPTY_RESPONSE,
                    finishReason = trace.finishReason,
                )
            }
            val parsed = parseResult(
                raw = rawForLog,
                chapters = chapters,
                includeBlockSummary = includeBlockSummary,
                localFallback = generator.isLocal && localPass == null,
                localModel = generator.isLocal,
                localPass = localPass,
                finishReason = trace.finishReason,
                eventsRequired = eventsRequired,
            )
            droppedEventsForLog = parsed.droppedEvents
            droppedEntitiesForLog = parsed.droppedEntities
            resultCategory = parsed.resultCategory
            errorForLog = parsed.errorMessage
            return parsed
        } catch (cancelled: CancellationException) {
            resultCategory = "cancelled"
            errorForLog = cancelled.message
            throw cancelled
        } catch (error: Throwable) {
            resultCategory = "http_or_transport_error"
            errorForLog = error.message ?: error::class.simpleName
            throw error
        } finally {
            KnowledgeLiveStatus.clear(trace)
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
            KnowledgeCallLogger.finish(
                trace,
                resultCategory,
                elapsedMs,
                rawForLog,
                errorForLog,
                droppedEventsForLog,
                droppedEntitiesForLog,
            )
        }
    }

    private fun parseResult(
        raw: String,
        chapters: List<BookChapter>,
        includeBlockSummary: Boolean,
        localFallback: Boolean,
        localModel: Boolean,
        localPass: KnowledgeLocalPass?,
        finishReason: String?,
        eventsRequired: Boolean,
    ): Result {
        val truncated = finishReason.equals("length", ignoreCase = true)
        val formatMismatch = raw.isNotBlank() && !chTag.containsMatchIn(raw)
        val draft = KnowledgeChunkPrompts.parse(raw, chapters.map { it.index })
        val droppedIssues = ArrayList<String>()
        val summaryFailures = LinkedHashSet<Int>()
        var droppedEventCount = 0
        var droppedEntityCount = 0
        val sanitizedChapters = draft.chapters.map { chapter ->
            val source = chapters.firstOrNull { it.index == chapter.chapterIndex }?.text.orEmpty()
            val summary = if (localModel) KnowledgeSummaryPolicy.sanitize(chapter.summary) else chapter.summary
            val summaryRequired = localPass == null || localPass == KnowledgeLocalPass.SUMMARY_AND_CHARACTERS
            val summaryOk = !summaryRequired || summary.isNotBlank()
            if (!summaryOk) {
                summaryFailures += chapter.chapterIndex
                droppedIssues += "章节 ${chapter.chapterIndex} 的 SUMMARY 为空"
            }
            val validEvents = chapter.events.mapNotNull {
                val located = KnowledgeEvidenceMatcher.verifyStrict(source, it.quote)
                if (!located.found) {
                    droppedEventCount++
                    droppedIssues += evidenceIssue(chapter.chapterIndex, "EVENT", it.quote)
                    null
                } else {
                    it.copy(
                        quote = located.originalQuote,
                        knowledgeType = if (localFallback) {
                            com.booknext.app.data.local.db.KnowledgeType.LOCAL_FALLBACK.name
                        } else {
                            it.knowledgeType
                        },
                        charStart = located.start.toLong(),
                        charEnd = located.end.toLong(),
                    )
                }
            }
            fun validNamed(values: List<KnowledgeNamedDraft>, type: String): List<KnowledgeNamedDraft> =
                values.mapNotNull {
                    val canonicalName = if (localModel) {
                        KnowledgeNamePolicy.canonicalLocalName(it.name, type)
                    } else {
                        it.name
                    }
                    if (canonicalName.isBlank()) {
                        droppedEntityCount++
                        droppedIssues += "章节 ${chapter.chapterIndex} 的实体「${it.name}」被质量规则过滤"
                        return@mapNotNull null
                    }
                    val hit = sequenceOf(canonicalName, it.name)
                        .plus(it.aliases.asSequence())
                        .map { candidate -> candidate to KnowledgeEvidenceMatcher.locateName(source, candidate) }
                        .firstOrNull { (_, match) -> match.found }
                        ?.second
                    if (hit == null) {
                        droppedEntityCount++
                        droppedIssues += "章节 ${chapter.chapterIndex} 的实体「${it.name}」不在原文"
                        null
                    } else if (
                        type == "PERSON" &&
                        KnowledgeEntityContextPolicy.rejectPersonMention(
                            canonicalName,
                            source,
                            hit.start,
                            hit.end,
                        )
                    ) {
                        droppedEntityCount++
                        droppedIssues += "章节 ${chapter.chapterIndex} 的实体「${it.name}」是奖项或出版机构上下文"
                        null
                    } else {
                        it.copy(
                            name = canonicalName,
                            evidence = hit.originalQuote,
                            knowledgeType = if (localFallback) {
                                com.booknext.app.data.local.db.KnowledgeType.LOCAL_FALLBACK.name
                            } else {
                                it.knowledgeType
                            },
                            charStart = hit.start.toLong(),
                            charEnd = hit.end.toLong(),
                        )
                    }
                }
            chapter.copy(
                summary = summary,
                summaryEvidence = "",
                events = validEvents,
                characters = validNamed(chapter.characters, "PERSON"),
                places = validNamed(chapter.places, "PLACE"),
                factions = validNamed(chapter.factions, "FACTION"),
                items = validNamed(chapter.items, "ITEM"),
            )
        }
        val parsedIds = draft.chapters.map { it.chapterIndex }.toSet()
        val invalidChapterIds = LinkedHashSet<Int>()
        if (formatMismatch) invalidChapterIds += chapters.map { it.index }
        invalidChapterIds += chapters.map { it.index }.toSet() - parsedIds
        invalidChapterIds += summaryFailures
        draft.issues.filter { it.contains("重复输出") }.forEach { issue ->
            Regex("""章节\s+(\d+)""").find(issue)?.groupValues?.get(1)?.toIntOrNull()
                ?.let(invalidChapterIds::add)
        }
        val blockingIssues = ArrayList<String>()
        if (formatMismatch) blockingIssues += "模型没有返回 V2 分章格式"
        val missingIds = chapters.map { it.index }.toSet() - parsedIds
        if (missingIds.isNotEmpty()) blockingIssues += "缺少章节：${KnowledgeProgressFormat.formatRanges(missingIds)}"
        blockingIssues += summaryFailures.map { "章节 $it 的 SUMMARY 为空" }
        val hasUnclosedChapter = chTag.findAll(raw).count() > closeChapterTag.findAll(raw).count()
        val truncatedTailChapter = if (truncated && hasUnclosedChapter) {
            draft.chapters.maxOfOrNull { it.chapterIndex }
        } else {
            null
        }
        if (truncated) blockingIssues += "模型输出被 max_tokens 截断"
        val eventPendingChapterIds = if (eventsRequired) {
            sanitizedChapters
                .filter { it.events.isEmpty() && !it.eventsConfirmedEmpty }
                .map { it.chapterIndex }
                .toSet()
        } else {
            emptySet()
        }
        blockingIssues += eventPendingChapterIds.map {
            "章节 $it 未输出 EVENT 或 NO_EVENTS"
        }
        val nonBlockingIssues = (draft.issues + droppedIssues)
            .filterNot { it.contains("章节集合不一致") || it.contains("重复输出") }
            .filterNot {
                localPass != null &&
                    localPass != KnowledgeLocalPass.SUMMARY_AND_CHARACTERS &&
                    it.contains("缺少 SUMMARY")
            }
        val resultCategory = when {
            formatMismatch -> "no_ch"
            truncated -> "output_truncated"
            missingIds.isNotEmpty() -> "chapter_set_mismatch"
            summaryFailures.isNotEmpty() -> "parse_error"
            eventPendingChapterIds.isNotEmpty() -> "parse_error"
            nonBlockingIssues.isNotEmpty() -> "success_with_drops"
            else -> "success"
        }
        val allIssues = blockingIssues + nonBlockingIssues
        val failedChapterIds = LinkedHashSet(invalidChapterIds)
        if (
            truncatedTailChapter != null &&
            truncatedTailChapter in parsedIds &&
            truncatedTailChapter !in invalidChapterIds
        ) {
            failedChapterIds += truncatedTailChapter
        }
        failedChapterIds += eventPendingChapterIds.filterNot { it in invalidChapterIds }
        val chapterStates = chapters.associate { chapter ->
            val status = when {
                chapter.index in invalidChapterIds -> KnowledgeExtractionCompletion.INVALID
                chapter.index in failedChapterIds -> KnowledgeExtractionCompletion.PARTIAL
                else -> KnowledgeExtractionCompletion.COMPLETE
            }
            chapter.index to KnowledgeChapterExtractionState(
                status = status,
                issues = allIssues.filter { issue -> issue.contains("章节 ${chapter.index}") },
            )
        }
        val eventStates = if (!eventsRequired) {
            emptyMap()
        } else {
            sanitizedChapters.associate { chapter ->
                chapter.chapterIndex to when {
                    chapter.events.isNotEmpty() -> KnowledgeExtractionCompletion.COMPLETE
                    chapter.eventsConfirmedEmpty -> KnowledgeExtractionCompletion.EMPTY_CONFIRMED
                    else -> KnowledgeExtractionCompletion.PARTIAL
                }
            }
        }
        return Result(
            draft = draft.copy(chapters = sanitizedChapters, issues = allIssues),
            failed = failedChapterIds.isNotEmpty() || formatMismatch,
            formatMismatch = formatMismatch,
            errorMessage = allIssues.takeIf { it.isNotEmpty() }?.distinct()?.joinToString("；"),
            raw = raw,
            resultCategory = resultCategory,
            failureType = KnowledgeRetryPolicy.fromCategory(resultCategory),
            failedChapterIds = failedChapterIds,
            droppedEvents = droppedEventCount,
            droppedEntities = droppedEntityCount,
            finishReason = finishReason,
            chapterStates = chapterStates,
            eventStates = eventStates,
        )
    }

    fun parseStoredLocalPass(
        raw: String,
        chapter: BookChapter,
        pass: KnowledgeLocalPass,
    ): Result = parseResult(
        raw = raw,
        chapters = listOf(chapter),
        includeBlockSummary = false,
        localFallback = false,
        localModel = true,
        localPass = pass,
        finishReason = null,
        eventsRequired = pass == KnowledgeLocalPass.EVENTS,
    ).let { it.copy(raw = raw) }

    private fun evidenceIssue(chapterIndex: Int, label: String, quote: String): String =
        "章节 $chapterIndex $label evidence 不在原文（模型值：${quote.replace(Regex("\\s+"), " ").take(60)}）"
}
