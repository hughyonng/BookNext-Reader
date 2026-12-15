package com.booknext.app.ai

import com.booknext.app.data.local.db.KnowledgeConfidence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

data class KnowledgeNarratorIdentity(
    val name: String,
    val chapterIndex: Int,
    val evidence: String,
    val confidence: String = KnowledgeConfidence.MEDIUM.name,
)

data class KnowledgeNarratorProbeOutcome(
    val narrator: KnowledgeNarratorIdentity?,
    val definitive: Boolean,
)

/**
 * 全书级第一人称叙述者探测。只在原文有具体人物名和证据时接受，
 * 第三人称、多人叙述或无法确认时返回 null，不根据出现频率猜主角。
 */
object KnowledgeNarratorProbe {
    private const val MAX_PROBE_CHARS = 8_000
    private val narratorRegex = Regex(
        """(?is)<NARRATOR\s+name\s*=\s*["']([^"']*)["']\s+evidence\s*=\s*["']([^"']*)["']\s*/?>""",
    )
    private val noneRegex = Regex("""(?is)<NARRATOR\s+name\s*=\s*["']\s*["']\s*/?>""")

    fun messages(
        title: String,
        author: String,
        chapters: List<BookChapter>,
    ): List<ChatMessage> {
        val selected = ArrayList<BookChapter>()
        var chars = 0
        chapters.sortedBy { it.index }.forEach { chapter ->
            if (selected.isNotEmpty() && chars + chapter.text.length > MAX_PROBE_CHARS) return@forEach
            selected += chapter
            chars += chapter.text.length
        }
        val system = """
            你只判断给定章节是否采用第一人称叙事，并识别第一人称“我/俺/咱”对应的具体人物。
            只允许使用给定原文，不得补充书外知识。第三人称、多人轮换叙述或无法确认时返回空姓名。
            姓名必须是原文中实际出现的人物名或明确使用的具体称呼；不得只返回“我”“主角”“叙述者”。
            如果整段叙述持续使用“我”，并且原文中任何人物、对话或旁白曾用姓名或具体小名称呼这个叙述者，
            必须返回该姓名或小名，不得因为叙述句本身主要写“我”而返回空值。
            只有在给定原文里找不到任何指向叙述者的姓名、小名或具体称呼时，才返回空姓名。
            evidence 必须是包含该姓名的 6～60 字连续原文，逐字复制，不得改写或拼接。
            只输出以下两种之一，不输出解释、Markdown 或思考：
            <NARRATOR name="具体人物名" evidence="包含姓名的连续原文"/>
            <NARRATOR name=""/>
        """.trimIndent()
        val user = buildString {
            if (title.isNotBlank()) append("<BOOK title=\"").append(escape(title)).append("\"/>\n")
            if (author.isNotBlank()) append("<AUTHOR name=\"").append(escape(author)).append("\"/>\n")
            selected.forEach { chapter ->
                append("<SOURCE id=\"").append(chapter.index).append("\" title=\"")
                    .append(escape(chapter.title)).append("\">\n")
                append(chapter.text.trim()).append("\n</SOURCE>\n")
            }
        }
        return listOf(ChatMessage("system", system), ChatMessage("user", user))
    }

    suspend fun detect(
        generator: TextGenerator,
        title: String,
        author: String,
        chapters: List<BookChapter>,
    ): KnowledgeNarratorIdentity? = detectOutcome(generator, title, author, chapters).narrator

    suspend fun detectOutcome(
        generator: TextGenerator,
        title: String,
        author: String,
        chapters: List<BookChapter>,
    ): KnowledgeNarratorProbeOutcome {
        if (chapters.isEmpty()) return KnowledgeNarratorProbeOutcome(null, definitive = false)
        val messages = messages(title, author, chapters)
        val maxTokens = minOf(300, generator.outputTokenLimit).coerceAtLeast(120)
        val trace = KnowledgeCallLogger.start(
            bookTitle = title,
            model = generator.label,
            chapterNumbers = chapters.map { it.index + 1 },
            attempt = 1,
            messages = messages,
            maxTokens = maxTokens,
            passLabel = "全书第一人称叙述者探测",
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
            raw = if (complete != null) {
                complete.getOrElse { failure ->
                    category = "http_or_transport_error"
                    error = failure.message ?: "叙述者探测失败"
                    return KnowledgeNarratorProbeOutcome(null, definitive = false)
                }
            } else {
                val text = StringBuilder()
                withContext(trace) {
                    generator.stream(messages, maxTokens, temperature = 0.0).collect { chunk ->
                        when (chunk) {
                            is AiChunk.Text -> text.append(chunk.text)
                            is AiChunk.Failed -> error = chunk.message
                            AiChunk.Done, is AiChunk.Stalled -> Unit
                        }
                    }
                }
                text.toString()
            }
            if (error != null) {
                category = "http_or_transport_error"
                return KnowledgeNarratorProbeOutcome(null, definitive = false)
            }
            if (trace.finishReason.equals("length", ignoreCase = true)) {
                category = "output_truncated"
                error = "叙述者探测被 max_tokens 截断"
                return KnowledgeNarratorProbeOutcome(null, definitive = false)
            }
            val parsed = parse(raw, chapters)
            category = if (parsed == null) "not_first_person_or_uncertain" else "success"
            return KnowledgeNarratorProbeOutcome(
                narrator = parsed,
                definitive = parsed != null || noneRegex.containsMatchIn(raw),
            )
        } catch (cancelled: CancellationException) {
            category = "cancelled"
            throw cancelled
        } catch (failure: Throwable) {
            category = "http_or_transport_error"
            error = failure.message ?: failure::class.simpleName
            return KnowledgeNarratorProbeOutcome(null, definitive = false)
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

    fun fingerprint(modelCacheTag: String, chapters: List<BookChapter>): String =
        ChapterIdentityPlanner.sha256(
            buildString {
                append(modelCacheTag)
                chapters.sortedBy { it.index }.forEach { chapter ->
                    append('\u0000').append(chapter.index).append('\u0000').append(chapter.text)
                }
            },
        )

    fun parse(
        raw: String,
        chapters: List<BookChapter>,
    ): KnowledgeNarratorIdentity? {
        if (noneRegex.containsMatchIn(raw)) return null
        val match = narratorRegex.find(raw) ?: return null
        val name = match.groupValues[1].trim()
        val quote = match.groupValues[2].trim()
        if (name.isBlank() || name in setOf("我", "俺", "咱", "主角", "叙述者")) return null
        val locatedInChapter = chapters.sortedBy { it.index }.firstNotNullOfOrNull { chapter ->
            val located = KnowledgeEvidenceMatcher.verifyEventEvidence(chapter.text, quote)
            if (!located.found) return@firstNotNullOfOrNull null
            val evidence = located.originalQuote
            // 作者小传不构成叙述者身份的证据。
            if (Regex("""(?:作者简介|作者介绍|著者简介|\d{4}年.{0,12}(?:生于|出生)|(?:出生于|生于).{0,8}\d{4}年)""")
                    .containsMatchIn(evidence)) return@firstNotNullOfOrNull null
            val evidenceNormalized = ChapterIdentityPlanner.normalizeForIdentity(evidence)
            val nameNormalized = ChapterIdentityPlanner.normalizeForIdentity(name)
            val shortName = nameNormalized.takeLast(2)
            if (
                evidenceNormalized.contains(nameNormalized) ||
                (shortName.length >= 2 && evidenceNormalized.contains(shortName))
            ) {
                chapter to evidence
            } else {
                null
            }
        } ?: return null
        return KnowledgeNarratorIdentity(
            name = name,
            chapterIndex = locatedInChapter.first.index,
            evidence = locatedInChapter.second,
        )
    }

    private fun escape(value: String): String =
        value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
}
