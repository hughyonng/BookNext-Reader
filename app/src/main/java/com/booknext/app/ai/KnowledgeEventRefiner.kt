package com.booknext.app.ai

import com.booknext.app.data.local.db.KnowledgeConfidence
import com.booknext.app.data.local.db.KnowledgeType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

/**
 * 只处理事件过密章节。第一阶段已经产生候选事件；这里重新判断叙事价值，
 * 合并同一场景中的微动作，不重新读取整章，也不创建候选列表之外的原文证据。
 */
object KnowledgeEventRefiner {
    private const val MAX_CANDIDATES_PER_BATCH = 36

    data class Result(
        val events: List<KnowledgeEvidenceCandidate> = emptyList(),
        val confirmedEmpty: Boolean = false,
        val failed: Boolean = false,
        val raw: String = "",
        val finishReason: String? = null,
        val failureType: KnowledgeCallFailure = KnowledgeCallFailure.NONE,
        val errorMessage: String? = null,
        val method: String = "llm",
    )

    private val eventRegex = Regex("""(?is)<EVENT(?:\s+([^>]*?))?>(.*?)</EVENT>""")
    private val noEventsRegex = Regex("""(?is)<NO_EVENTS\s*/>""")
    private val attrRegex = Regex("""([A-Za-z_][A-Za-z0-9_-]*)\s*=\s*["']([^"']*)["']""")
    fun messages(
        chapterTitle: String,
        chapterSummary: String,
        candidates: List<KnowledgeEvidenceCandidate>,
    ): List<ChatMessage> {
        val system = """
            你是小说叙事事件编辑，只负责从候选事件中筛选和合并重要事件。
            只使用给定候选，不得补充候选之外的事件或原文证据。

            一个事件只有改变以下至少一项才值得保留：
            - 人物关系：结盟、背叛、决裂、结仇。
            - 人物认知：发现秘密、获得线索、识破骗局。
            - 目标或决定：改变计划、接受任务、放弃目标。
            - 资源：物品获得、失去、易主、藏匿、毁坏。
            - 身份和地位：身份暴露、获得权力、失去地位。
            - 身体和存在状态：死亡、受伤、囚禁、失能。
            - 剧情处境：秘密公开、道路封锁、阵营迁移。

            走路、坐下、穿衣、吃饭、寒暄、看人、开门、关灯等微动作不是独立事件。
            同一场景内连续发生的微动作必须合并到真正改变状态的事件中；纯过场直接删除。
            但不要把多个不同的状态变化压成一个：例如“分配财物”“提出婚事”“答应婚事”“会议结束”
            是不同事件，应分别保留。不要输出“感到难以置信、神情恍惚、心里难过”等没有触发行动或决定的纯情绪。
            过渡章节可以输出 0 个事件。事件数量不是配额，完全由候选中的独立状态变化决定；
            后置密度检查只用于发现异常拆分，不作为抽取目标。
            被合并事件的 evidence 必须从给定候选中原样选择，不得改写或拼接。

            只输出以下 XML，不输出解释：
            <EVENT_LIST>
              <EVENT candidate_ids="1|2" evidence="候选事件中逐字复制的原文证据"
                     participants="人物A|人物B" actor="人物A" patient="人物B"
                     event_type="action/dialogue/conflict/travel/discovery/state_change"
                     importance="high/medium/low">一个完整的重要事件</EVENT>
            </EVENT_LIST>
            如果一个事件都不值得保留，只输出 <NO_EVENTS/>。
        """.trimIndent()
        val candidateText = candidates.mapIndexed { index, event ->
            val participants = event.participants.joinToString("|")
            "<C id=\"${index + 1}\" evidence=\"${escapeAttr(event.quote)}\" " +
                "participants=\"${escapeAttr(participants)}\" event_type=\"${event.eventType}\">" +
                "${escapeText(event.text)}</C>"
        }.joinToString("\n")
        val user = """
            章节：${escapeText(chapterTitle)}
            章节摘要：${escapeText(chapterSummary)}
            候选事件：
            <CANDIDATES>
            $candidateText
            </CANDIDATES>
            请重新筛选并合并。候选 id 从 1 开始。
        """.trimIndent()
        return listOf(ChatMessage("system", system), ChatMessage("user", user))
    }

    fun parse(
        raw: String,
        source: String,
        candidates: List<KnowledgeEvidenceCandidate>,
        hardMax: Int = 16,
    ): Result {
        val candidateEvidence = candidates.map {
            ChapterIdentityPlanner.normalizeForIdentity(it.quote)
        }.toSet()
        val events = eventRegex.findAll(raw).mapNotNull { match ->
            val attrs = attrRegex.findAll(match.groupValues[1]).associate {
                it.groupValues[1].lowercase() to it.groupValues[2]
            }
            val evidence = attrs["evidence"].orEmpty().trim()
            val normalizedEvidence = ChapterIdentityPlanner.normalizeForIdentity(evidence)
            val text = match.groupValues[2]
                .replace(Regex("(?is)<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            val located = KnowledgeEvidenceMatcher.verifyStrict(source, evidence)
            if (
                text.isBlank() ||
                normalizedEvidence.isBlank() ||
                normalizedEvidence !in candidateEvidence ||
                !located.found
            ) {
                null
            } else {
                KnowledgeEvidenceCandidate(
                    quote = located.originalQuote,
                    text = text,
                    participants = (attrs["participants"].orEmpty())
                        .split("|", "、")
                        .map(String::trim)
                        .filter(String::isNotBlank),
                    actorMention = attrs["actor"].orEmpty().trim(),
                    patientMention = attrs["patient"].orEmpty().trim(),
                    eventType = attrs["event_type"].orEmpty().validEventType(),
                    importance = attrs["importance"].orEmpty().validImportance(),
                    knowledgeType = KnowledgeType.EXPLICIT.name,
                    confidence = KnowledgeConfidence.HIGH.name,
                    charStart = located.start.toLong(),
                    charEnd = located.end.toLong(),
                )
            }
        }.distinctBy {
            ChapterIdentityPlanner.normalizeForIdentity(it.text) + "\u0000" +
                ChapterIdentityPlanner.normalizeForIdentity(it.quote)
        }.toList()
        val confirmedEmpty = noEventsRegex.containsMatchIn(raw)
        val overdense = events.size > hardMax
        return when {
            events.isEmpty() && !confirmedEmpty -> Result(
                failed = true,
                raw = raw,
                failureType = KnowledgeCallFailure.PARSE_ERROR,
                errorMessage = "事件精炼没有返回有效 EVENT 或 NO_EVENTS",
            )
            events.isNotEmpty() && confirmedEmpty -> Result(
                events = events,
                failed = true,
                raw = raw,
                failureType = KnowledgeCallFailure.FORMAT,
                errorMessage = "事件精炼同时返回了 EVENT 和 NO_EVENTS",
            )
            overdense -> Result(
                events = events,
                failed = true,
                raw = raw,
                failureType = KnowledgeCallFailure.EVENT_OVERDENSE,
                errorMessage = "事件精炼后仍超过 $hardMax 个",
            )
            else -> Result(
                events = events,
                confirmedEmpty = confirmedEmpty,
                raw = raw,
            )
        }
    }

    suspend fun refine(
        generator: TextGenerator,
        bookTitle: String,
        chapter: BookChapter,
        chapterSummary: String,
        candidates: List<KnowledgeEvidenceCandidate>,
        attempt: Int,
    ): Result {
        if (candidates.isEmpty()) {
            return Result(confirmedEmpty = true)
        }
        if (candidates.size <= MAX_CANDIDATES_PER_BATCH) {
            return applyRecallGuard(
                refineBatch(
                    generator = generator,
                    bookTitle = bookTitle,
                    chapter = chapter,
                    chapterSummary = chapterSummary,
                    candidates = candidates,
                    attempt = attempt,
                    passLabel = "事件重要性精炼",
                ),
                candidates,
            )
        }

        val ordered = candidates.sortedBy { candidate ->
            candidate.charStart.takeIf { it > 0L } ?: Long.MAX_VALUE
        }
        val batches = ordered.chunked(MAX_CANDIDATES_PER_BATCH)
        val results = ArrayList<Result>(batches.size)
        batches.forEachIndexed { index, batch ->
            var result = refineBatch(
                generator = generator,
                bookTitle = bookTitle,
                chapter = chapter,
                chapterSummary = chapterSummary,
                candidates = batch,
                attempt = attempt,
                passLabel = "事件分批精炼 ${index + 1}/${batches.size}",
            )
            if (result.failed && batch.size > 18) {
                val left = refineBatch(
                    generator = generator,
                    bookTitle = bookTitle,
                    chapter = chapter,
                    chapterSummary = chapterSummary,
                    candidates = batch.take(batch.size / 2),
                    attempt = attempt,
                    passLabel = "事件分批回退 ${index + 1}a/${batches.size}",
                )
                val right = if (!left.failed) {
                    refineBatch(
                        generator = generator,
                        bookTitle = bookTitle,
                        chapter = chapter,
                        chapterSummary = chapterSummary,
                        candidates = batch.drop(batch.size / 2),
                        attempt = attempt,
                        passLabel = "事件分批回退 ${index + 1}b/${batches.size}",
                    )
                } else {
                    left
                }
                result = if (!left.failed && !right.failed) {
                    mergeBatchResults(listOf(left, right))
                } else {
                    left.takeIf { it.failed } ?: right
                }
            }
            if (result.failed) {
                return result.copy(
                    method = "llm_batched_failed",
                    raw = (results.map { it.raw } + result.raw)
                        .filter(String::isNotBlank)
                        .joinToString("\n"),
                )
            }
            results += result
        }
        val events = results
            .flatMap { it.events }
            .distinctBy {
                ChapterIdentityPlanner.normalizeForIdentity(it.text) + "\u0000" +
                    ChapterIdentityPlanner.normalizeForIdentity(it.quote)
            }
            .sortedBy { it.charStart }
        val result = Result(
            events = events,
            confirmedEmpty = events.isEmpty() && results.all { it.confirmedEmpty },
            raw = results.map { it.raw }
                .filter(String::isNotBlank)
                .joinToString("\n"),
            finishReason = results.lastOrNull { it.finishReason != null }?.finishReason,
            method = "llm_batched",
        )
        return applyRecallGuard(result, candidates)
    }

    private fun applyRecallGuard(
        result: Result,
        candidates: List<KnowledgeEvidenceCandidate>,
    ): Result {
        if (result.failed) return result
        val retained = KnowledgeEventRecallGuard.retain(candidates)
        val guarded = (result.events + retained)
            .distinctBy {
                ChapterIdentityPlanner.normalizeForIdentity(it.text) + "\u0000" +
                    ChapterIdentityPlanner.normalizeForIdentity(it.quote)
            }
            .sortedBy { it.charStart }
        val events = KnowledgeEventSceneConsolidator.consolidate(guarded)
        return result.copy(
            events = events,
            confirmedEmpty = events.isEmpty(),
            method = result.method + if (retained.isEmpty()) "_scene" else "_guard_scene",
        )
    }

    private fun mergeBatchResults(results: List<Result>): Result {
        val events = results
            .flatMap { it.events }
            .distinctBy {
                ChapterIdentityPlanner.normalizeForIdentity(it.text) + "\u0000" +
                    ChapterIdentityPlanner.normalizeForIdentity(it.quote)
            }
            .sortedBy { it.charStart }
        return Result(
            events = events,
            confirmedEmpty = events.isEmpty() && results.all { it.confirmedEmpty },
            raw = results.map { it.raw }
                .filter(String::isNotBlank)
                .joinToString("\n"),
            finishReason = results.lastOrNull { it.finishReason != null }?.finishReason,
            method = "llm_batched",
        )
    }

    private suspend fun refineBatch(
        generator: TextGenerator,
        bookTitle: String,
        chapter: BookChapter,
        chapterSummary: String,
        candidates: List<KnowledgeEvidenceCandidate>,
        attempt: Int,
        passLabel: String,
    ): Result {
        val initialMessages = messages(chapter.title, chapterSummary, candidates)
        return request(
            generator = generator,
            bookTitle = bookTitle,
            chapter = chapter,
            candidates = candidates,
            messages = initialMessages,
            attempt = attempt,
            passLabel = passLabel,
        )
    }

    private suspend fun request(
        generator: TextGenerator,
        bookTitle: String,
        chapter: BookChapter,
        candidates: List<KnowledgeEvidenceCandidate>,
        messages: List<ChatMessage>,
        attempt: Int,
        passLabel: String,
    ): Result {
        val maxTokens = (candidates.size * 120 + 500)
            .coerceAtLeast(1_200)
            .coerceAtMost(generator.outputTokenLimit.coerceAtLeast(1_200))
        val trace = KnowledgeCallLogger.start(
            bookTitle = bookTitle,
            model = generator.label,
            chapterNumbers = listOf(chapter.index + 1),
            attempt = attempt,
            messages = messages,
            maxTokens = maxTokens,
            passLabel = passLabel,
        )
        KnowledgeLiveStatus.start(trace)
        val startedAt = System.nanoTime()
        var raw = ""
        var category = "unknown"
        var error: String? = null
        try {
            val complete = withContext(trace) {
                generator.complete(messages, maxTokens, temperature = 0.0)
            }
            if (complete != null) {
                raw = complete.getOrElse { failure ->
                    val type = KnowledgeRetryPolicy.classify(failure)
                    category = KnowledgeRetryPolicy.category(type)
                    error = failure.message ?: "事件精炼失败"
                    return Result(
                        failed = true,
                        finishReason = trace.finishReason,
                        failureType = type,
                        errorMessage = error,
                    )
                }
            } else {
                val text = StringBuilder()
                var streamFailure: String? = null
                withContext(trace) {
                    generator.stream(messages, maxTokens, temperature = 0.0).collect { chunk ->
                        when (chunk) {
                            is AiChunk.Text -> text.append(chunk.text)
                            is AiChunk.Failed -> streamFailure = chunk.message
                            AiChunk.Done, is AiChunk.Stalled -> Unit
                        }
                    }
                }
                raw = text.toString()
                if (streamFailure != null) {
                    val type = KnowledgeRetryPolicy.classify(AiException(streamFailure))
                    category = KnowledgeRetryPolicy.category(type)
                    error = streamFailure
                    return Result(
                        failed = true,
                        raw = raw,
                        finishReason = trace.finishReason,
                        failureType = type,
                        errorMessage = error,
                    )
                }
            }
            if (trace.finishReason.equals("length", ignoreCase = true)) {
                category = "output_truncated"
                error = "事件精炼被 max_tokens 截断"
                return Result(
                    failed = true,
                    raw = raw,
                    finishReason = trace.finishReason,
                    failureType = KnowledgeCallFailure.OUTPUT_TRUNCATED,
                    errorMessage = error,
                )
            }
            val hardMax = KnowledgeEventDensityPolicy.evaluate(
                chapter.text.length,
                candidates.size,
            ).hardMax
            val parsed = parse(raw, chapter.text, candidates, hardMax)
            category = if (parsed.failed) {
                KnowledgeRetryPolicy.category(parsed.failureType)
            } else {
                "success"
            }
            error = parsed.errorMessage
            return parsed.copy(finishReason = trace.finishReason)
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
                trace = trace,
                result = category,
                durationMs = (System.nanoTime() - startedAt) / 1_000_000,
                raw = raw,
                error = error,
            )
        }
    }

    private fun String.validEventType(): String = when (trim().lowercase()) {
        "dialogue", "conflict", "travel", "discovery", "state_change" -> trim().lowercase()
        else -> "action"
    }

    private fun String.validImportance(): String = when (trim().lowercase()) {
        "high", "low" -> trim().lowercase()
        else -> "medium"
    }

    private fun escapeText(value: String): String =
        value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun escapeAttr(value: String): String =
        escapeText(value).replace("\"", "&quot;")
}
