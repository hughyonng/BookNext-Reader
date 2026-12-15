package com.booknext.app.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/**
 * 调用一个已选好的生成器做 V2 分块抽取。这里只负责一次调用、解析和基本校验；
 * 拆分重试、逐章事务写入、实体归并由上层流水线负责。
 */
object KnowledgeChunkExtractor {
    private const val EVENT_COVERAGE_RETRY_MAX_CHARS = 6_000

    enum class EventPresence {
        PRESENT,
        NONE,
        UNKNOWN,
    }

    data class EventPresenceResult(
        val status: EventPresence,
        val failed: Boolean,
        val raw: String = "",
        val finishReason: String? = null,
        val failureType: KnowledgeCallFailure = KnowledgeCallFailure.NONE,
        val errorMessage: String? = null,
    )

    data class EventCandidateResult(
        val events: List<KnowledgeEvidenceCandidate> = emptyList(),
        val confirmedEmpty: Boolean = false,
        val failed: Boolean = false,
        val raw: String = "",
        val finishReason: String? = null,
        val failureType: KnowledgeCallFailure = KnowledgeCallFailure.NONE,
        val errorMessage: String? = null,
    )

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

    private data class CoverageRepair(
        val chapter: KnowledgeChapterDraft,
        val attempted: Boolean,
        val addedEvents: Int = 0,
        val issue: String? = null,
        val raw: String = "",
    )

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
        checkpoints: SegmentCheckpoints? = null,
        perChapter: Map<Int, SegmentCheckpoints> = emptyMap(),
    ): Result {
        val plans = chapters.map { KnowledgeChapterSegmenter.plan(it, generator) }
        if (plans.any { it.requiresSplit }) {
            if (plans.size == 1) {
                return extractSplit(
                    generator = generator,
                    title = title,
                    author = author,
                    plan = plans.single(),
                    checkpoints = checkpoints ?: perChapter[plans.single().original.index],
                    attempt = attempt,
                    forceEvents = forceEvents,
                    localPass = localPass,
                    knownCharacters = knownCharacters,
                    includeBlockSummary = includeBlockSummary,
                )
            }
            return extractChapterwise(
                generator = generator,
                title = title,
                author = author,
                plans = plans,
                perChapter = perChapter,
                includeBlockSummary = includeBlockSummary,
                attempt = attempt,
                forceEvents = forceEvents,
                knownCharacters = knownCharacters,
            )
        }
        return extractOnce(
            generator, title, author, chapters, includeBlockSummary,
            attempt, forceEvents, localPass, knownCharacters,
        )
    }

    private suspend fun extractChapterwise(
        generator: TextGenerator,
        title: String,
        author: String,
        plans: List<KnowledgeChapterSegmentPlan>,
        perChapter: Map<Int, SegmentCheckpoints>,
        includeBlockSummary: Boolean,
        attempt: Int,
        forceEvents: Boolean,
        knownCharacters: List<String>,
    ): Result {
        val results = plans.map { plan ->
            if (plan.requiresSplit) {
                extractSplit(
                    generator = generator,
                    title = title,
                    author = author,
                    plan = plan,
                    checkpoints = perChapter[plan.original.index],
                    attempt = attempt,
                    forceEvents = forceEvents,
                    localPass = null,
                    knownCharacters = knownCharacters,
                    includeBlockSummary = false,
                )
            } else {
                extractOnce(
                    generator = generator,
                    title = title,
                    author = author,
                    chapters = listOf(plan.original),
                    includeBlockSummary = false,
                    attempt = attempt,
                    forceEvents = forceEvents,
                    localPass = null,
                    knownCharacters = knownCharacters,
                )
            }
        }
        val chapters = results.flatMap { it.draft?.chapters.orEmpty() }
            .sortedBy { it.chapterIndex }
        val issues = results.flatMap { it.draft?.issues.orEmpty() }.distinct()
        val blockSummary = if (includeBlockSummary) {
            chapters.map { it.summary.trim() }
                .filter(String::isNotBlank)
                .distinct()
                .joinToString("；")
                .take(1_500)
                .ifBlank { null }
        } else {
            null
        }
        val failedResult = results.firstOrNull { it.failed }
        val completed = failedResult == null
        return Result(
            draft = if (chapters.isEmpty()) {
                null
            } else {
                KnowledgeChunkDraft(blockSummary = blockSummary, chapters = chapters, issues = issues)
            },
            failed = !completed,
            formatMismatch = results.any { it.formatMismatch },
            errorMessage = issues.takeIf { it.isNotEmpty() }?.joinToString("；"),
            raw = results.mapIndexed { index, result ->
                "<!-- CHAPTER ${index + 1}/${results.size} -->\n${result.raw}"
            }.joinToString("\n"),
            resultCategory = if (completed) {
                "success_chapterwise_long_batch"
            } else {
                failedResult?.resultCategory ?: "parse_error"
            },
            failureType = if (completed) {
                KnowledgeCallFailure.NONE
            } else {
                failedResult?.failureType ?: KnowledgeCallFailure.PARSE_ERROR
            },
            failedChapterIds = results.flatMap { it.failedChapterIds }.toSet(),
            droppedEvents = results.sumOf { it.droppedEvents },
            droppedEntities = results.sumOf { it.droppedEntities },
            finishReason = failedResult?.finishReason
                ?: results.firstNotNullOfOrNull { it.finishReason },
            chapterStates = results.flatMap { it.chapterStates.entries }
                .associate { it.key to it.value },
            eventStates = results.flatMap { it.eventStates.entries }
                .associate { it.key to it.value },
        )
    }

    private suspend fun extractOnce(
        generator: TextGenerator,
        title: String,
        author: String,
        chapters: List<BookChapter>,
        includeBlockSummary: Boolean,
        attempt: Int = 1,
        forceEvents: Boolean = false,
        localPass: KnowledgeLocalPass? = null,
        knownCharacters: List<String> = emptyList(),
        auditEventCoverage: Boolean = true,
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
                return if (auditEventCoverage) {
                    auditAndRepairEventCoverage(
                        generator = generator,
                        title = title,
                        author = author,
                        chapters = chapters,
                        eventsRequired = eventsRequired,
                        attempt = attempt,
                        result = parsed,
                    )
                } else {
                    parsed
                }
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
            return if (auditEventCoverage) {
                auditAndRepairEventCoverage(
                    generator = generator,
                    title = title,
                    author = author,
                    chapters = chapters,
                    eventsRequired = eventsRequired,
                    attempt = attempt,
                    result = parsed,
                )
            } else {
                parsed
            }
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

    private suspend fun auditAndRepairEventCoverage(
        generator: TextGenerator,
        title: String,
        author: String,
        chapters: List<BookChapter>,
        eventsRequired: Boolean,
        attempt: Int,
        result: Result,
    ): Result {
        if (!eventsRequired || result.failed || result.draft == null) return result
        val sourceByIndex = chapters.associateBy { it.index }
        val repairs = result.draft.chapters.map { chapter ->
            val source = sourceByIndex[chapter.chapterIndex]
            if (source == null) {
                CoverageRepair(chapter, attempted = false)
            } else {
                repairEventCoverageForChapter(
                    generator = generator,
                    title = title,
                    author = author,
                    source = source,
                    chapter = chapter,
                    attempt = attempt,
                )
            }
        }
        val coverageIssues = repairs.mapNotNull { it.issue }
        if (repairs.none { it.attempted }) return result

        val eventStates = result.eventStates.toMutableMap()
        repairs.forEach { repair ->
            if (repair.addedEvents > 0) {
                eventStates[repair.chapter.chapterIndex] = KnowledgeExtractionCompletion.COMPLETE
            }
        }
        val issues = (result.draft.issues + coverageIssues).distinct()
        val overdenseChapterIds = repairs.mapNotNull { repair ->
            val source = sourceByIndex[repair.chapter.chapterIndex] ?: return@mapNotNull null
            val density = KnowledgeEventDensityPolicy.evaluate(
                source.text.length,
                repair.chapter.events.size,
            )
            repair.chapter.chapterIndex.takeIf { density.overdense }
        }.toSet()
        val raw = (listOf(result.raw) + repairs.map { it.raw })
            .filter(String::isNotBlank)
            .joinToString("\n")
        val coverageAddedOverdensity = !result.failed && overdenseChapterIds.isNotEmpty()
        return result.copy(
            draft = result.draft.copy(
                chapters = repairs.map { it.chapter },
                issues = issues,
            ),
            raw = raw,
            eventStates = eventStates,
            failed = result.failed || coverageAddedOverdensity,
            resultCategory = if (coverageAddedOverdensity) "event_overdense" else result.resultCategory,
            failureType = if (coverageAddedOverdensity) {
                KnowledgeCallFailure.EVENT_OVERDENSE
            } else {
                result.failureType
            },
            failedChapterIds = if (coverageAddedOverdensity) {
                result.failedChapterIds + overdenseChapterIds
            } else {
                result.failedChapterIds
            },
            errorMessage = if (coverageAddedOverdensity) {
                (
                    listOfNotNull(result.errorMessage) +
                        coverageIssues +
                        overdenseChapterIds.map { "章节 $it 覆盖补抽后超过事件密度上限" }
                    )
                    .filter(String::isNotBlank)
                    .distinct()
                    .joinToString("；")
            } else {
                result.errorMessage
            },
        )
    }

    private suspend fun repairEventCoverageForChapter(
        generator: TextGenerator,
        title: String,
        author: String,
        source: BookChapter,
        chapter: KnowledgeChapterDraft,
        attempt: Int,
    ): CoverageRepair {
        val audit = KnowledgeEventCoveragePolicy.evaluate(
            source = source.text,
            events = chapter.events,
            explicitEmpty = chapter.eventsConfirmedEmpty,
        )
        if (audit.covered) return CoverageRepair(chapter, attempted = false)
        val window = eventCoverageRetryWindow(source.text, audit)
            ?: return CoverageRepair(
                chapter = chapter,
                attempted = true,
                issue = "章节 ${chapter.chapterIndex} 事件覆盖审计：${audit.reason}；尾部窗口为空",
            )
        val tailChapter = BookChapter(
            index = source.index,
            title = source.title,
            text = window.second,
        )
        val candidateResult = runCatching {
            extractEventCandidates(
                generator = generator,
                title = title,
                author = author,
                chapter = tailChapter,
                attempt = attempt,
            )
        }.getOrElse { failure ->
            return CoverageRepair(
                chapter = chapter,
                attempted = true,
                issue = "章节 ${chapter.chapterIndex} 事件覆盖审计：${audit.reason}；尾部补抽异常 " +
                    (failure.message ?: failure::class.simpleName.orEmpty()),
            )
        }
        if (candidateResult.failed) {
            return CoverageRepair(
                chapter = chapter,
                attempted = true,
                issue = "章节 ${chapter.chapterIndex} 事件覆盖审计：${audit.reason}；尾部补抽失败 " +
                    (candidateResult.errorMessage ?: candidateResult.failureType.name),
                raw = candidateResult.raw,
            )
        }

        val offset = window.first
        val rebased = candidateResult.events.map { event ->
            event.copy(
                charStart = event.charStart + offset,
                charEnd = event.charEnd + offset,
            )
        }
        val seen = chapter.events
            .map { ChapterIdentityPlanner.normalizeForIdentity(it.quote) }
            .toMutableSet()
        val added = rebased.filter { event ->
            seen.add(ChapterIdentityPlanner.normalizeForIdentity(event.quote))
        }
        if (added.isEmpty()) {
            return CoverageRepair(
                chapter = chapter,
                attempted = true,
                issue = "章节 ${chapter.chapterIndex} 事件覆盖审计：${audit.reason}；尾部复核未发现新增可验证事件",
                raw = candidateResult.raw,
            )
        }
        val merged = (chapter.events + added).sortedBy { it.charStart }
        return CoverageRepair(
            chapter = chapter.copy(
                events = merged,
                eventsConfirmedEmpty = false,
            ),
            attempted = true,
            addedEvents = added.size,
            issue = "章节 ${chapter.chapterIndex} 事件覆盖审计：${audit.reason}；尾部补抽新增 ${added.size} 个事件",
            raw = candidateResult.raw,
        )
    }

    private fun eventCoverageRetryWindow(
        source: String,
        audit: KnowledgeEventCoveragePolicy.Decision,
    ): Pair<Int, String>? {
        val tail = KnowledgeSentenceIndex.split(source)
            .filter { it.end > audit.lastEventEnd }
        if (tail.isEmpty()) return null
        val selected = ArrayList<KnowledgeSentenceSlice>()
        var chars = 0
        for (sentence in tail.asReversed()) {
            if (
                selected.isNotEmpty() &&
                chars + sentence.text.length > EVENT_COVERAGE_RETRY_MAX_CHARS
            ) {
                break
            }
            selected += sentence
            chars += sentence.text.length
        }
        selected.reverse()
        val start = selected.firstOrNull()?.start ?: return null
        return start to source.substring(start)
    }

    interface SegmentCheckpoints {
        fun read(index: Int, chapter: BookChapter): KnowledgeChapterDraft?
        suspend fun save(index: Int, draft: KnowledgeChapterDraft, raw: String)
    }

    private suspend fun extractSplit(
        checkpoints: SegmentCheckpoints? = null,
        generator: TextGenerator,
        title: String,
        author: String,
        plan: KnowledgeChapterSegmentPlan,
        attempt: Int,
        forceEvents: Boolean,
        localPass: KnowledgeLocalPass?,
        knownCharacters: List<String>,
        includeBlockSummary: Boolean,
    ): Result {
        val segmentResults = plan.segments.mapIndexed { index, segment ->
            checkpoints?.read(index, segment)?.let {
                return@mapIndexed Result(KnowledgeChunkDraft(null, listOf(it)), failed = false)
            }
            val extracted = extractOnce(
                generator = generator,
                title = title,
                author = author,
                chapters = listOf(segment),
                includeBlockSummary = false,
                attempt = attempt,
                forceEvents = forceEvents,
                localPass = localPass,
                knownCharacters = knownCharacters,
                auditEventCoverage = false,
            )
            val summaryRepaired = repairMissingSplitSegmentSummary(
                generator = generator,
                title = title,
                author = author,
                segment = segment,
                attempt = attempt,
                forceEvents = forceEvents,
                localPass = localPass,
                result = extracted,
            )
            val repaired = repairSegmentEventAspect(
                generator = generator,
                title = title,
                author = author,
                chapter = segment,
                attempt = attempt,
                result = summaryRepaired,
            )
            if (!repaired.failed) repaired.draft?.chapters?.singleOrNull()?.let {
                checkpoints?.save(index, it, repaired.raw)
            }
            repaired
        }
        val drafts = segmentResults.mapIndexedNotNull { index, result ->
            result.draft?.chapters
                ?.firstOrNull()
                ?.let { plan.rebaseDraft(it, index) }
        }
        var merged = KnowledgeChapterSegmentMerger.merge(plan, drafts)
        var failedResult = segmentResults.firstOrNull { it.failed && it.failureType != KnowledgeCallFailure.EVENT_OVERDENSE }
            ?: segmentResults.firstOrNull { it.failed }
        if (drafts.size != plan.segments.size) merged = null
        val issues = buildList {
            addAll(segmentResults.flatMap { it.draft?.issues.orEmpty() })
            segmentResults.mapIndexedNotNull { index, result ->
                result.errorMessage?.takeIf { it.isNotBlank() }?.let { "第 ${index + 1} 段：$it" }
            }.forEach(::add)
        }.distinct()
        val eventsRequired = localPass == KnowledgeLocalPass.EVENTS ||
            (localPass == null && !(generator.isLocal && !forceEvents))
        var refinementFailure: KnowledgeCallFailure? = null
        var refinementCategory: String? = null
        var refinementIssue: String? = null
        if (eventsRequired && merged != null && (failedResult == null || failedResult.failureType == KnowledgeCallFailure.EVENT_OVERDENSE)) {
            val density = KnowledgeEventDensityPolicy.evaluate(
                plan.original.text.length,
                merged.events.size,
            )
            val microActionCount = merged.events.count { event ->
                KnowledgeGoldenEvaluation.isLikelyMicroAction(event.text, event.participants)
            }
            if (density.overdense || microActionCount > 0) {
                val refined = KnowledgeEventRefiner.refine(
                    generator = generator,
                    bookTitle = title,
                    chapter = plan.original,
                    chapterSummary = merged.summary,
                    candidates = merged.events,
                    attempt = attempt,
                )
                if (refined.failed) {
                    refinementFailure = refined.failureType
                    refinementCategory = KnowledgeRetryPolicy.category(refined.failureType)
                    refinementIssue = refined.errorMessage
                        ?.takeIf(String::isNotBlank)
                        ?: "章节 ${plan.original.index} 事件精炼失败"
                } else {
                    merged = merged.copy(
                        events = if (refined.confirmedEmpty) emptyList() else refined.events,
                        eventsConfirmedEmpty = refined.confirmedEmpty,
                    )
                }
            }
        }
        var coverageRaw = ""
        val coverageIssues = if (
            eventsRequired &&
            merged != null &&
            failedResult == null &&
            refinementFailure == null
        ) {
            val repair = repairEventCoverageForChapter(
                generator = generator,
                title = title,
                author = author,
                source = plan.original,
                chapter = merged,
                attempt = attempt,
            )
            merged = repair.chapter
            coverageRaw = repair.raw
            listOfNotNull(repair.issue)
        } else {
            emptyList()
        }
        val stillOverdense = if (
            eventsRequired &&
            merged != null &&
            refinementFailure == null &&
            (failedResult == null || failedResult.failureType == KnowledgeCallFailure.EVENT_OVERDENSE)
        ) {
            KnowledgeEventDensityPolicy.evaluate(
                plan.original.text.length,
                merged.events.size,
            ).overdense
        } else {
            false
        }
        if (stillOverdense) {
            refinementFailure = KnowledgeCallFailure.EVENT_OVERDENSE
            refinementCategory = "event_overdense"
            refinementIssue = "章节 ${plan.original.index} 事件精炼后仍超过密度上限"
        } else if (failedResult?.failureType == KnowledgeCallFailure.EVENT_OVERDENSE) {
            failedResult = null
        }
        val mergedEvents = merged?.events.orEmpty()
        val eventState = when {
            failedResult != null || refinementFailure != null -> KnowledgeExtractionCompletion.PARTIAL
            mergedEvents.isNotEmpty() -> KnowledgeExtractionCompletion.COMPLETE
            merged?.eventsConfirmedEmpty == true -> KnowledgeExtractionCompletion.EMPTY_CONFIRMED
            else -> KnowledgeExtractionCompletion.PARTIAL
        }
        val completed = failedResult == null && refinementFailure == null && merged != null &&
            (
                !eventsRequired ||
                    eventState == KnowledgeExtractionCompletion.COMPLETE ||
                    eventState == KnowledgeExtractionCompletion.EMPTY_CONFIRMED
                )
        val allIssues = (issues + coverageIssues + listOfNotNull(refinementIssue)).distinct()
        return Result(
            draft = merged?.let {
                KnowledgeChunkDraft(
                    blockSummary = it.summary.takeIf { summary -> includeBlockSummary && summary.isNotBlank() }
                        ?.take(600),
                    chapters = listOf(it),
                    issues = allIssues,
                )
            },
            failed = !completed,
            formatMismatch = segmentResults.any { it.formatMismatch },
            errorMessage = allIssues.takeIf { it.isNotEmpty() }?.joinToString("；"),
            raw = (
                segmentResults.mapIndexed { index, result ->
                    "<!-- SEGMENT ${index + 1}/${segmentResults.size} -->\n${result.raw}"
                } + listOf(coverageRaw)
                )
                .filter(String::isNotBlank)
                .joinToString("\n"),
            resultCategory = when {
                completed -> "success_chunked_long_chapter"
                else -> failedResult?.resultCategory ?: refinementCategory ?: "parse_error"
            },
            failureType = if (completed) {
                KnowledgeCallFailure.NONE
            } else {
                failedResult?.failureType ?: refinementFailure ?: KnowledgeCallFailure.PARSE_ERROR
            },
            failedChapterIds = if (completed) emptySet() else setOf(plan.original.index),
            droppedEvents = segmentResults.sumOf { it.droppedEvents },
            droppedEntities = segmentResults.sumOf { it.droppedEntities },
            finishReason = failedResult?.finishReason
                ?: segmentResults.firstNotNullOfOrNull { it.finishReason },
            chapterStates = mapOf(
                plan.original.index to KnowledgeChapterExtractionState(
                    status = if (completed) {
                        KnowledgeExtractionCompletion.COMPLETE
                    } else if (failedResult != null || drafts.size != plan.segments.size || refinementFailure != null) {
                        KnowledgeExtractionCompletion.INVALID
                    } else {
                        KnowledgeExtractionCompletion.PARTIAL
                    },
                    issues = allIssues,
                ),
            ),
            eventStates = if (eventsRequired) {
                mapOf(plan.original.index to eventState)
            } else {
                emptyMap()
            },
        )
    }

    private suspend fun repairMissingSplitSegmentSummary(
        generator: TextGenerator,
        title: String,
        author: String,
        segment: BookChapter,
        attempt: Int,
        forceEvents: Boolean,
        localPass: KnowledgeLocalPass?,
        result: Result,
    ): Result {
        if (!result.failed || result.formatMismatch || result.finishReason.equals("length", ignoreCase = true)) {
            return result
        }
        if (localPass != null && localPass != KnowledgeLocalPass.SUMMARY_AND_CHARACTERS) return result
        val partial = result.draft?.chapters?.singleOrNull { it.chapterIndex == segment.index } ?: return result
        if (partial.summary.isNotBlank()) return result
        val summaryOnly = runCatching {
            extractOnce(
                generator = generator,
                title = title,
                author = author,
                chapters = listOf(segment),
                includeBlockSummary = false,
                attempt = attempt,
                forceEvents = true,
                localPass = KnowledgeLocalPass.SUMMARY_AND_CHARACTERS,
                knownCharacters = emptyList(),
                auditEventCoverage = false,
            )
        }.getOrNull() ?: return result
        val summary = summaryOnly.draft
            ?.chapters
            ?.singleOrNull { it.chapterIndex == segment.index }
            ?.summary
            ?.trim()
            .orEmpty()
        if (summaryOnly.failed || summary.isBlank()) return result

        val eventsRequired = localPass == KnowledgeLocalPass.EVENTS ||
            (localPass == null && !(generator.isLocal && !forceEvents))
        val eventState = when {
            !eventsRequired -> null
            partial.events.isNotEmpty() -> KnowledgeExtractionCompletion.COMPLETE
            partial.eventsConfirmedEmpty -> KnowledgeExtractionCompletion.EMPTY_CONFIRMED
            else -> KnowledgeExtractionCompletion.PARTIAL
        }
        val eventsReady = eventState == null ||
            eventState == KnowledgeExtractionCompletion.COMPLETE ||
            eventState == KnowledgeExtractionCompletion.EMPTY_CONFIRMED
        val remainingIssues = result.draft.issues.filterNot {
            it.contains("SUMMARY 为空") || it.contains("缺少 SUMMARY")
        }.distinct()
        val remainingFailed = result.failedChapterIds - segment.index
        val stillFailed = !eventsReady || remainingFailed.isNotEmpty()
        val repairedDraft = result.draft.copy(
            chapters = listOf(partial.copy(summary = summary, summaryEvidence = "")),
            issues = remainingIssues,
        )
        return result.copy(
            draft = repairedDraft,
            failed = stillFailed,
            errorMessage = remainingIssues.takeIf { it.isNotEmpty() }?.joinToString("；"),
            raw = listOf(result.raw, "<!-- SUMMARY_REPAIR -->", summaryOnly.raw)
                .filter(String::isNotBlank)
                .joinToString("\n"),
            resultCategory = if (stillFailed) result.resultCategory else "success_with_summary_repair",
            failureType = if (stillFailed) result.failureType else KnowledgeCallFailure.NONE,
            failedChapterIds = if (stillFailed) result.failedChapterIds else remainingFailed,
            finishReason = result.finishReason ?: summaryOnly.finishReason,
            chapterStates = result.chapterStates + (
                segment.index to KnowledgeChapterExtractionState(
                    status = if (stillFailed) {
                        KnowledgeExtractionCompletion.PARTIAL
                    } else {
                        KnowledgeExtractionCompletion.COMPLETE
                    },
                    issues = remainingIssues,
                )
                ),
            eventStates = if (eventState == null) {
                result.eventStates
            } else {
                result.eventStates + (segment.index to eventState)
            },
        )
    }

    private suspend fun repairSegmentEventAspect(
        generator: TextGenerator,
        title: String,
        author: String,
        chapter: BookChapter,
        attempt: Int,
        result: Result,
    ): Result {
        val eventPartial = result.eventStates[chapter.index] == KnowledgeExtractionCompletion.PARTIAL
        val chapterPartial = result.chapterStates[chapter.index]?.status == KnowledgeExtractionCompletion.PARTIAL
        if (!result.failed || !eventPartial || !chapterPartial) return result
        val presenceAttempt = runCatching {
            confirmEventPresence(
                generator = generator,
                title = title,
                author = author,
                chapter = chapter,
                attempt = attempt,
            )
        }
        val presence = presenceAttempt.getOrNull()
            ?: return result.withIssue(
                "章节 ${chapter.index} 事件恢复失败：存在性复核异常 ${presenceAttempt.exceptionOrNull()?.message.orEmpty()}",
            )
        if (presence.failed) {
            return result.withIssue(
                "章节 ${chapter.index} 事件恢复失败：${presence.errorMessage ?: presence.failureType.name}",
            )
        }
        return when (presence.status) {
            EventPresence.NONE ->
                KnowledgeEventConfirmationPolicy.applyNoEvents(result, chapter.index)
            EventPresence.PRESENT -> {
                val candidatesAttempt = runCatching {
                    extractEventCandidates(
                        generator = generator,
                        title = title,
                        author = author,
                        chapter = chapter,
                        attempt = attempt,
                    )
                }
                val candidates = candidatesAttempt.getOrNull()
                    ?: return result.withIssue(
                        "章节 ${chapter.index} 事件恢复失败：原句补抽异常 ${candidatesAttempt.exceptionOrNull()?.message.orEmpty()}",
                    )
                if (candidates.failed) {
                    return result.withIssue(
                        "章节 ${chapter.index} 事件恢复失败：${candidates.errorMessage ?: candidates.failureType.name}",
                    )
                }
                when {
                    candidates.events.isNotEmpty() ->
                        KnowledgeEventConfirmationPolicy.applyEvents(result, chapter.index, candidates.events)
                    candidates.confirmedEmpty ->
                        KnowledgeEventConfirmationPolicy.applyNoEvents(result, chapter.index)
                    else -> result
                }
            }
            EventPresence.UNKNOWN -> result
        }
    }

    private fun Result.withIssue(message: String): Result {
        val issues = (draft?.issues.orEmpty() + message).distinct()
        return copy(
            draft = draft?.copy(issues = issues),
            errorMessage = (listOfNotNull(errorMessage) + message)
                .distinct()
                .joinToString("；"),
        )
    }

    suspend fun confirmEventPresence(
        generator: TextGenerator,
        title: String,
        author: String,
        chapter: BookChapter,
        attempt: Int = 1,
    ): EventPresenceResult {
        val messages = KnowledgeChunkPrompts.eventPresenceMessages(title, author, chapter)
        val maxTokens = 96
        val trace = KnowledgeCallLogger.start(
            bookTitle = title,
            model = generator.label,
            chapterNumbers = listOf(chapter.index + 1),
            attempt = attempt,
            messages = messages,
            maxTokens = maxTokens,
            passLabel = "事件存在性复核",
        )
        KnowledgeLiveStatus.start(trace)
        val startedAt = System.nanoTime()
        var raw = ""
        var category = "unknown"
        var error: String? = null
        try {
            val complete = withContext(trace) {
                generator.complete(messages, maxTokens = maxTokens, temperature = 0.0)
            }
            if (complete != null) {
                val value = complete.getOrElse { failure ->
                    val failureType = KnowledgeRetryPolicy.classify(failure)
                    category = KnowledgeRetryPolicy.category(failureType)
                    error = failure.message ?: "事件存在性复核失败"
                    return EventPresenceResult(
                        status = EventPresence.UNKNOWN,
                        failed = true,
                        finishReason = trace.finishReason,
                        failureType = failureType,
                        errorMessage = error,
                    )
                }
                raw = value
            } else {
                val text = StringBuilder()
                var streamFailure: String? = null
                withContext(trace) {
                    generator.stream(messages, maxTokens = maxTokens, temperature = 0.0).collect { chunk ->
                        when (chunk) {
                            is AiChunk.Text -> text.append(chunk.text)
                            is AiChunk.Failed -> streamFailure = chunk.message
                            AiChunk.Done, is AiChunk.Stalled -> Unit
                        }
                    }
                }
                raw = text.toString()
                if (streamFailure != null) {
                    val failureType = KnowledgeRetryPolicy.classify(AiException(streamFailure))
                    category = KnowledgeRetryPolicy.category(failureType)
                    error = streamFailure
                    return EventPresenceResult(
                        status = EventPresence.UNKNOWN,
                        failed = true,
                        raw = raw,
                        finishReason = trace.finishReason,
                        failureType = failureType,
                        errorMessage = error,
                    )
                }
            }
            val finishReason = trace.finishReason
            if (finishReason.equals("length", ignoreCase = true)) {
                category = "output_truncated"
                error = "事件存在性复核被 max_tokens 截断"
                return EventPresenceResult(
                    status = EventPresence.UNKNOWN,
                    failed = true,
                    raw = raw,
                    finishReason = finishReason,
                    failureType = KnowledgeCallFailure.OUTPUT_TRUNCATED,
                    errorMessage = error,
                )
            }
            val normalized = raw.uppercase()
            val status = when {
                Regex("""<EVENT_STATUS>\s*NONE\s*</EVENT_STATUS>""").containsMatchIn(normalized) ->
                    EventPresence.NONE
                Regex("""<EVENT_STATUS>\s*PRESENT\s*</EVENT_STATUS>""").containsMatchIn(normalized) ->
                    EventPresence.PRESENT
                else -> EventPresence.UNKNOWN
            }
            if (status == EventPresence.UNKNOWN) {
                category = "parse_error"
                error = "事件存在性复核没有返回 PRESENT 或 NONE"
                return EventPresenceResult(
                    status = status,
                    failed = true,
                    raw = raw,
                    finishReason = finishReason,
                    failureType = KnowledgeCallFailure.PARSE_ERROR,
                    errorMessage = error,
                )
            }
            category = "success"
            return EventPresenceResult(
                status = status,
                failed = false,
                raw = raw,
                finishReason = finishReason,
            )
        } catch (cancelled: CancellationException) {
            category = "cancelled"
            error = cancelled.message
            throw cancelled
        } catch (failure: Throwable) {
            category = "http_or_transport_error"
            error = failure.message ?: failure::class.simpleName
            throw failure
        } finally {
            KnowledgeLiveStatus.clear(trace)
            KnowledgeCallLogger.finish(
                trace,
                category,
                (System.nanoTime() - startedAt) / 1_000_000,
                raw,
                error,
            )
        }
    }

    suspend fun extractEventCandidates(
        generator: TextGenerator,
        title: String,
        author: String,
        chapter: BookChapter,
        attempt: Int = 1,
    ): EventCandidateResult {
        val sentences = KnowledgeSentenceIndex.split(chapter.text)
        if (sentences.isEmpty()) {
            return EventCandidateResult(failed = true, errorMessage = "章节没有可用于事件提取的原句")
        }
        val messages = KnowledgeChunkPrompts.eventCandidateMessages(title, author, chapter, sentences)
        val maxTokens = minOf(3_000, generator.outputTokenLimit).coerceAtLeast(800)
        val trace = KnowledgeCallLogger.start(
            bookTitle = title,
            model = generator.label,
            chapterNumbers = listOf(chapter.index + 1),
            attempt = attempt,
            messages = messages,
            maxTokens = maxTokens,
            passLabel = "事件原句补提取",
        )
        KnowledgeLiveStatus.start(trace)
        val startedAt = System.nanoTime()
        var raw = ""
        var category = "unknown"
        var error: String? = null
        try {
            val complete = withContext(trace) {
                generator.complete(messages, maxTokens = maxTokens, temperature = 0.0)
            }
            if (complete != null) {
                raw = complete.getOrElse { failure ->
                    val failureType = KnowledgeRetryPolicy.classify(failure)
                    category = KnowledgeRetryPolicy.category(failureType)
                    error = failure.message ?: "事件原句补提取失败"
                    return EventCandidateResult(
                        failed = true,
                        finishReason = trace.finishReason,
                        failureType = failureType,
                        errorMessage = error,
                    )
                }
            } else {
                val text = StringBuilder()
                var streamFailure: String? = null
                withContext(trace) {
                    generator.stream(messages, maxTokens = maxTokens, temperature = 0.0).collect { chunk ->
                        when (chunk) {
                            is AiChunk.Text -> text.append(chunk.text)
                            is AiChunk.Failed -> streamFailure = chunk.message
                            AiChunk.Done, is AiChunk.Stalled -> Unit
                        }
                    }
                }
                raw = text.toString()
                if (streamFailure != null) {
                    val failureType = KnowledgeRetryPolicy.classify(AiException(streamFailure))
                    category = KnowledgeRetryPolicy.category(failureType)
                    error = streamFailure
                    return EventCandidateResult(
                        failed = true,
                        raw = raw,
                        finishReason = trace.finishReason,
                        failureType = failureType,
                        errorMessage = error,
                    )
                }
            }
            if (trace.finishReason.equals("length", ignoreCase = true)) {
                category = "output_truncated"
                error = "事件原句补提取被 max_tokens 截断"
                return EventCandidateResult(
                    failed = true,
                    raw = raw,
                    finishReason = trace.finishReason,
                    failureType = KnowledgeCallFailure.OUTPUT_TRUNCATED,
                    errorMessage = error,
                )
            }
            val byId = sentences.associateBy { it.id }
            val attr = Regex("""([A-Za-z_][A-Za-z0-9_-]*)\s*=\s*["']([^"']*)["']""")
            val eventTags = Regex("""(?is)<EVENT(?:\s+([^>]*?))?>(.*?)</EVENT>""")
            val parsed = eventTags.findAll(raw).mapNotNull { match ->
                val values = attr.findAll(match.groupValues[1]).associate {
                    it.groupValues[1].lowercase() to it.groupValues[2]
                }
                val sentence = values["sentence"]?.toIntOrNull()?.let(byId::get) ?: return@mapNotNull null
                val description = match.groupValues[2]
                    .replace(Regex("(?is)<[^>]+>"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (description.isBlank()) return@mapNotNull null
                KnowledgeSentenceIndex.eventCandidate(
                    slice = sentence,
                    text = description,
                    participants = (values["participants"] ?: "").split("|", "、")
                        .map { it.trim() }
                        .filter { it.isNotBlank() },
                    actor = values["actor"].orEmpty(),
                    patient = values["patient"].orEmpty(),
                    eventType = values["event_type"].orEmpty().ifBlank { "ACTION" }.uppercase(),
                    importance = values["importance"].orEmpty().ifBlank { "NORMAL" }.uppercase(),
                )
            }.distinctBy { ChapterIdentityPlanner.normalizeForIdentity(it.quote) }.toList()
            val noEvents = Regex("""(?is)<NO_EVENTS\s*/>""").containsMatchIn(raw)
            if (parsed.isEmpty() && !noEvents) {
                category = "parse_error"
                error = "事件原句补提取没有返回可验证事件或 NO_EVENTS"
                return EventCandidateResult(
                    failed = true,
                    raw = raw,
                    finishReason = trace.finishReason,
                    failureType = KnowledgeCallFailure.PARSE_ERROR,
                    errorMessage = error,
                )
            }
            category = "success"
            return EventCandidateResult(
                events = parsed,
                confirmedEmpty = parsed.isEmpty() && noEvents,
                raw = raw,
                finishReason = trace.finishReason,
            )
        } catch (cancelled: CancellationException) {
            category = "cancelled"
            error = cancelled.message
            throw cancelled
        } catch (failure: Throwable) {
            category = "http_or_transport_error"
            error = failure.message ?: failure::class.simpleName
            throw failure
        } finally {
            KnowledgeLiveStatus.clear(trace)
            KnowledgeCallLogger.finish(
                trace,
                category,
                (System.nanoTime() - startedAt) / 1_000_000,
                raw,
                error,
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
        val chaptersWithAllEventEvidenceDropped = LinkedHashSet<Int>()
        val sanitizedChapters = draft.chapters.map { chapter ->
            val source = chapters.firstOrNull { it.index == chapter.chapterIndex }?.text.orEmpty()
            val hadEventTags = chapter.events.isNotEmpty()
            val summary = if (localModel) KnowledgeSummaryPolicy.sanitize(chapter.summary) else chapter.summary
            val summaryRequired = localPass == null || localPass == KnowledgeLocalPass.SUMMARY_AND_CHARACTERS
            val summaryOk = !summaryRequired || summary.isNotBlank()
            if (!summaryOk) {
                summaryFailures += chapter.chapterIndex
                droppedIssues += "章节 ${chapter.chapterIndex} 的 SUMMARY 为空"
            }
            val validEvents = chapter.events.mapNotNull {
                val located = KnowledgeEvidenceMatcher.verifyEventEvidence(source, it.quote)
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
            if (hadEventTags && validEvents.isEmpty()) {
                chaptersWithAllEventEvidenceDropped += chapter.chapterIndex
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
                            name = if (canonicalName in source) canonicalName else hit.originalQuote,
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
                eventsConfirmedEmpty = chapter.eventsConfirmedEmpty && !hadEventTags,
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
        if (localPass == KnowledgeLocalPass.WORLD_ENTITIES) {
            val emptyMarker = Regex("""(?is)<CH\b[^>]*>\s*<NO_ENTITIES\s*/>\s*</CH>""").containsMatchIn(raw)
            val anyMarker = Regex("""(?i)<NO_ENTITIES\s*/>""").containsMatchIn(raw)
            val hasEntities = sanitizedChapters.any {
                it.characters.isNotEmpty() || it.places.isNotEmpty() || it.factions.isNotEmpty() || it.items.isNotEmpty()
            }
            if ((!hasEntities && !emptyMarker) || (hasEntities && anyMarker)) {
                invalidChapterIds += chapters.map { it.index }
                blockingIssues += "第二轮没有有效实体或明确的空结果，或空标记与实体冲突"
            }
        }
        if (truncated) invalidChapterIds += chapters.map { it.index }
        if (formatMismatch) blockingIssues += "模型没有返回 V2 分章格式"
        val missingIds = chapters.map { it.index }.toSet() - parsedIds
        if (missingIds.isNotEmpty()) blockingIssues += "缺少章节：${KnowledgeProgressFormat.formatRanges(missingIds)}"
        blockingIssues += summaryFailures.map { "章节 $it 的 SUMMARY 为空" }
        if (truncated) blockingIssues += "模型输出被 max_tokens 截断"
        val coverageFailures = if (truncated && localPass == null) {
            sanitizedChapters.mapNotNull { chapter ->
                val source = chapters.firstOrNull { it.index == chapter.chapterIndex }?.text.orEmpty()
                val covered = KnowledgeChapterCoveragePolicy.isCoveredToEnd(source, chapter.endAnchor)
                chapter.chapterIndex.takeUnless { covered }
            }.toSet()
        } else {
            emptySet()
        }
        invalidChapterIds += coverageFailures
        blockingIssues += coverageFailures.map {
            "章节 $it 被截断且无法证明已读到正文末尾"
        }
        val eventPendingChapterIds = if (eventsRequired) {
            sanitizedChapters
                .filter { it.events.isEmpty() && !it.eventsConfirmedEmpty }
                .map { it.chapterIndex }
                .toSet()
        } else {
            emptySet()
        }
        val overdenseChapterIds = if (eventsRequired) {
            sanitizedChapters.mapNotNull { chapter ->
                val sourceLength = chapters.firstOrNull { it.index == chapter.chapterIndex }?.text?.length ?: 0
                val density = KnowledgeEventDensityPolicy.evaluate(sourceLength, chapter.events.size)
                chapter.chapterIndex.takeIf { density.overdense }
            }.toSet()
        } else {
            emptySet()
        }
        blockingIssues += eventPendingChapterIds.map { chapterIndex ->
            if (chapterIndex in chaptersWithAllEventEvidenceDropped) {
                "章节 $chapterIndex 的事件证据全部无法回填原文"
            } else {
                "章节 $chapterIndex 未输出 EVENT 或 NO_EVENTS"
            }
        }
        blockingIssues += overdenseChapterIds.map {
            "章节 $it 事件候选超过密度上限 16"
        }
        val nonBlockingIssues = (draft.issues + droppedIssues)
            .filterNot { it.contains("章节集合不一致") || it.contains("重复输出") }
            .filterNot {
                localPass != null &&
                    localPass != KnowledgeLocalPass.SUMMARY_AND_CHARACTERS &&
                    it.contains("缺少 SUMMARY")
            }
        val resultCategory = when {
            truncated -> "output_truncated"
            formatMismatch -> "no_ch"
            missingIds.isNotEmpty() -> "chapter_set_mismatch"
            invalidChapterIds.isNotEmpty() -> "parse_error"
            chaptersWithAllEventEvidenceDropped.isNotEmpty() -> "evidence_mismatch"
            eventPendingChapterIds.isNotEmpty() -> "parse_error"
            overdenseChapterIds.isNotEmpty() -> "event_overdense"
            nonBlockingIssues.isNotEmpty() -> "success_with_drops"
            else -> "success"
        }
        val allIssues = blockingIssues + nonBlockingIssues
        val failedChapterIds = LinkedHashSet(invalidChapterIds)
        failedChapterIds += overdenseChapterIds.filterNot { it in invalidChapterIds }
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
                    chapter.chapterIndex in invalidChapterIds -> KnowledgeExtractionCompletion.INVALID
                    chapter.events.isNotEmpty() -> KnowledgeExtractionCompletion.COMPLETE
                    chapter.eventsConfirmedEmpty -> KnowledgeExtractionCompletion.EMPTY_CONFIRMED
                    else -> KnowledgeExtractionCompletion.PARTIAL
                }
            }
        }
        return Result(
            draft = draft.copy(chapters = sanitizedChapters, issues = allIssues),
            failed = failedChapterIds.isNotEmpty() || formatMismatch || truncated,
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
