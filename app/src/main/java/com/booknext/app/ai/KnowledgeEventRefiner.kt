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
    private val stateChangeMarkers = Regex(
        """发现|决定|提出|答应|同意|拒绝|分给|交给|送给|赠送|争夺|抢|偷|藏|毁|打|杀|救|投河|婚事|做媒|承认|追究|暴露|身份|明白|认出|怀疑|证明|离开|返回|封锁|调解|责备|冲突|救上岸|昏迷|死亡|受伤|获得|失去|剩余|散会""",
    )

    fun messages(
        chapterTitle: String,
        chapterSummary: String,
        candidates: List<KnowledgeEvidenceCandidate>,
        softMax: Int,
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
            过渡章节可以输出 0 个事件。本章软目标最多 $softMax 个，
            绝对不得超过 ${KnowledgeEventDensityPolicy.hardMaxFor(softMax)} 个。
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
        softMax: Int,
        attempt: Int,
    ): Result {
        if (candidates.isEmpty()) {
            return Result(confirmedEmpty = true)
        }
        val initialMessages = messages(chapter.title, chapterSummary, candidates, softMax)
        val first = request(generator, bookTitle, chapter, candidates, initialMessages, attempt, "事件重要性精炼")
        if (first.failed || first.confirmedEmpty) return first
        val minimumRecall = if (candidates.size < 6) {
            1
        } else {
            minOf(softMax, maxOf(2, candidates.size / 4))
        }
        if (first.events.size >= minimumRecall) return first

        val repairMessages = initialMessages + listOf(
            ChatMessage("assistant", first.raw),
            ChatMessage(
                "user",
                "上一轮只保留了 ${first.events.size} 个事件，低于本章候选密度的召回底线 $minimumRecall。" +
                    "请重新输出完整事件列表，补回被遗漏的独立状态变化；不要恢复走路、穿衣、寒暄等微动作，" +
                    "也不要同时输出旧列表和补充列表。",
            ),
        )
        val repaired = request(
            generator = generator,
            bookTitle = bookTitle,
            chapter = chapter,
            candidates = candidates,
            messages = repairMessages,
            attempt = attempt,
            passLabel = "事件召回补漏",
        )
        if (repaired.failed) return repaired
        if (repaired.events.size < minimumRecall) {
            val fallback = heuristicSelect(candidates, softMax)
            return if (fallback.isNotEmpty()) {
                Result(
                    events = fallback,
                    raw = repaired.raw,
                    finishReason = repaired.finishReason,
                    method = "heuristic_fallback",
                )
            } else {
                Result(
                    events = repaired.events,
                    failed = true,
                    raw = repaired.raw,
                    finishReason = repaired.finishReason,
                    failureType = KnowledgeCallFailure.EVENT_UNDER_EXTRACTED,
                    errorMessage = "事件精炼后只有 ${repaired.events.size} 个，低于召回底线 $minimumRecall",
                )
            }
        }
        return repaired
    }

    fun heuristicSelect(
        candidates: List<KnowledgeEvidenceCandidate>,
        softMax: Int,
    ): List<KnowledgeEvidenceCandidate> = candidates.mapIndexed { index, event ->
        val text = event.text.trim()
        var score = when (event.eventType.lowercase()) {
            "conflict", "discovery", "state_change" -> 4
            "dialogue" -> 1
            "travel" -> -1
            else -> 0
        }
        if (stateChangeMarkers.containsMatchIn(text)) score += 3
        if (event.participants.size >= 2) score += 1
        if (KnowledgeGoldenEvaluation.isLikelyMicroAction(text, event.participants)) {
            score -= 5
        }
        Triple(event, index, score)
    }.filter { it.third > 0 }
        .sortedWith(compareByDescending<Triple<KnowledgeEvidenceCandidate, Int, Int>> { it.third }.thenBy { it.second })
        .take(softMax.coerceIn(1, 36))
        .sortedBy { it.second }
        .map { it.first }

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
