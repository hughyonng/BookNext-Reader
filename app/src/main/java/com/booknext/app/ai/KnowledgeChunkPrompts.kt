package com.booknext.app.ai

import com.booknext.app.data.local.db.KnowledgeConfidence
import com.booknext.app.data.local.db.KnowledgeType

data class KnowledgeEvidenceCandidate(
    /** 逐字摘自所属章节、可供代码核对的证据短句。 */
    val quote: String,
    /** 模型概括出的事件描述；为空时退回 [quote]。 */
    val text: String = quote,
    val participants: List<String> = emptyList(),
    val knowledgeType: String = KnowledgeType.EXPLICIT.name,
    val confidence: String = KnowledgeConfidence.HIGH.name,
)

data class KnowledgeChapterDraft(
    val chapterIndex: Int,
    val summary: String,
    val summaryEvidence: String,
    val events: List<KnowledgeEvidenceCandidate>,
    val characters: List<KnowledgeNamedDraft>,
    val places: List<KnowledgeNamedDraft>,
    val factions: List<KnowledgeNamedDraft>,
    val items: List<KnowledgeNamedDraft>,
)

data class KnowledgeNamedDraft(
    val name: String,
    val note: String,
    val evidence: String,
    val aliases: List<String> = emptyList(),
    val knowledgeType: String = KnowledgeType.EXPLICIT.name,
    val confidence: String = KnowledgeConfidence.HIGH.name,
)

data class KnowledgeChunkDraft(
    val blockSummary: String?,
    val chapters: List<KnowledgeChapterDraft>,
    val issues: List<String> = emptyList(),
)

/**
 * V2 分块抽取协议。使用 XML 风格标签替代斜杠分隔；解析器逐章提取并校验章节编号和证据短语。
 */
object KnowledgeChunkPrompts {
    private val chapterRegex = Regex(
        """(?is)<CH\s+id\s*=\s*["']?(\d+)["']?\s*>(.*?)(?=<CH\s+id\s*=|</BLOCK>|$)""",
    )
    private val blockSummaryRegex = Regex("""(?is)<BLOCK_SUMMARY>(.*?)</BLOCK_SUMMARY>""")
    private val summaryRegex = Regex("""(?is)<SUMMARY(?:\s+[^>]*)?>(.*?)</SUMMARY>""")
    private val eventRegex = Regex("""(?is)<EVENT(?:\s+[^>]*)?>(.*?)</EVENT>""")
    private val namedRegex = Regex("""(?is)<(CHAR|PLACE|FACTION|ITEM)\s+([^>]*?)/?>""")
    private val attrRegex = Regex("""([A-Za-z_][A-Za-z0-9_-]*)\s*=\s*["']([^"']*)["']""")

    fun messages(
        title: String,
        author: String,
        chapters: List<BookChapter>,
        includeBlockSummary: Boolean,
    ): List<ChatMessage> {
        val sys = """
            你是在给电子书建立可核对的结构化知识，不是在聊天。
            只允许使用用户给出的章节原文。不得补充书外知识，不得猜测，不得把一章的人物或事件写到另一章。
            每个事件、人物、地点、势力、物品都必须提供一个 evidence 属性，值必须逐字摘自所属章节原文的短句。
            knowledge_type 只能是 explicit / inferred / uncertain；confidence 只能是 high / medium / low。
            只输出指定 XML，不输出其他说明。
        """.trimIndent()
        val user = buildString {
            if (title.isNotBlank()) append("<BOOK title=\"").append(escapeAttr(title)).append("\"/>\n")
            if (author.isNotBlank()) append("<AUTHOR name=\"").append(escapeAttr(author)).append("\"/>\n")
            append("<CHAPTERS>\n")
            chapters.forEach { chapter ->
                append("<SOURCE id=\"").append(chapter.index).append("\" title=\"")
                    .append(escapeAttr(chapter.title)).append("\">\n")
                append(chapter.text.trim()).append("\n</SOURCE>\n")
            }
            append("</CHAPTERS>\n")
            append(
                """
                请输出：
                ${if (includeBlockSummary) "<BLOCK_SUMMARY>本块 10 章的阶段主线，不得跨出本块</BLOCK_SUMMARY>" else ""}
                <CH id="章节原始 id">
                  <SUMMARY evidence="原文短句">本章 100~150 字摘要</SUMMARY>
                  <EVENT evidence="原文短句" participants="人物A|人物B" type="explicit" confidence="high">一个具体事件</EVENT>
                  <CHAR name="人物名" aliases="别名A|别名B" role="本章身份/关系" evidence="原文短句" type="explicit" confidence="high"/>
                  <PLACE name="地点" evidence="原文短句" type="explicit" confidence="high"/>
                  <FACTION name="势力" evidence="原文短句" type="explicit" confidence="high"/>
                  <ITEM name="物品" note="作用" evidence="原文短句" type="explicit" confidence="high"/>
                </CH>
                每个 SOURCE id 必须且只能输出一个 CH；不得缺章、不得重复、不得改变 id 顺序。
                没有某类内容就不输出该类标签。证据无法核对时不要编造。
                """.trimIndent(),
            )
        }
        return listOf(ChatMessage("system", sys), ChatMessage("user", user))
    }

    fun parse(raw: String, expectedChapterIds: List<Int>): KnowledgeChunkDraft {
        val issues = ArrayList<String>()
        val parsed = LinkedHashMap<Int, KnowledgeChapterDraft>()
        chapterRegex.findAll(raw).forEach { match ->
            val id = match.groupValues[1].toIntOrNull()
            val body = match.groupValues[2]
            if (id == null) {
                issues += "无法解析章节 id"
                return@forEach
            }
            if (id in parsed) issues += "章节 $id 重复输出"
            val summary = summaryRegex.find(body)?.groupValues?.get(1)?.stripTags()?.trim().orEmpty()
            val summaryEvidence = summaryRegex.find(body)?.value?.let(::attrs)?.get("evidence").orEmpty()
            if (summary.isBlank()) issues += "章节 $id 缺少 SUMMARY"
            if (summaryEvidence.isBlank()) issues += "章节 $id 的 SUMMARY 缺少 evidence"
            val events = eventRegex.findAll(body).mapNotNull { m ->
                val quote = attrs(m.value)["evidence"].orEmpty()
                val text = m.groupValues[1].stripTags().trim()
                if (text.isBlank() || quote.isBlank()) {
                    issues += "章节 $id 有事件缺少正文或 evidence"
                    null
                } else {
                    KnowledgeEvidenceCandidate(
                        quote = quote,
                        text = text,
                        participants = attrs(m.value)["participants"].orEmpty()
                            .split('|').map { it.trim() }.filter { it.isNotBlank() }.distinct(),
                        knowledgeType = attrs(m.value)["type"].orEmpty().validType(),
                        confidence = attrs(m.value)["confidence"].orEmpty().validConfidence(),
                    )
                }
            }.toList()
            val named = namedRegex.findAll(body).mapNotNull { m ->
                val tag = m.groupValues[1].uppercase()
                val a = attrs(m.value)
                val name = a["name"].orEmpty().trim()
                val evidence = a["evidence"].orEmpty().trim()
                if (name.isBlank() || evidence.isBlank()) {
                    issues += "章节 $id 的 $tag 缺少 name 或 evidence"
                    null
                } else {
                    tag to KnowledgeNamedDraft(
                        name = name,
                        note = a["role"] ?: a["note"].orEmpty(),
                        evidence = evidence,
                        aliases = a["aliases"].orEmpty().split('|').map { it.trim() }.filter { it.isNotBlank() },
                        knowledgeType = a["type"].orEmpty().validType(),
                        confidence = a["confidence"].orEmpty().validConfidence(),
                    )
                }
            }.toList()
            parsed[id] = KnowledgeChapterDraft(
                chapterIndex = id,
                summary = summary,
                summaryEvidence = summaryEvidence,
                events = events,
                characters = named.filter { it.first == "CHAR" }.map { it.second },
                places = named.filter { it.first == "PLACE" }.map { it.second },
                factions = named.filter { it.first == "FACTION" }.map { it.second },
                items = named.filter { it.first == "ITEM" }.map { it.second },
            )
        }
        val expected = expectedChapterIds.sorted()
        val actual = parsed.keys.sorted()
        if (actual != expected) issues += "章节集合不一致：期望=$expected 实际=$actual"
        if (actual != actual.distinct().sorted()) issues += "章节顺序或重复异常"
        val block = blockSummaryRegex.find(raw)?.groupValues?.get(1)?.stripTags()?.trim()
        return KnowledgeChunkDraft(block, expected.mapNotNull { parsed[it] }, issues)
    }

    private fun String.validType(): String {
        val v = uppercase()
        return if (v in setOf(KnowledgeType.EXPLICIT.name, KnowledgeType.INFERRED.name, KnowledgeType.UNCERTAIN.name)) v else KnowledgeType.EXPLICIT.name
    }

    private fun String.validConfidence(): String {
        val v = uppercase()
        return if (v in setOf(KnowledgeConfidence.HIGH.name, KnowledgeConfidence.MEDIUM.name, KnowledgeConfidence.LOW.name)) v else KnowledgeConfidence.MEDIUM.name
    }

    private fun attrs(tag: String): Map<String, String> =
        attrRegex.findAll(tag).associate { it.groupValues[1].lowercase() to unescape(it.groupValues[2]) }

    private fun escapeAttr(value: String): String =
        value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")

    private fun unescape(value: String): String =
        value.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private fun String.stripTags(): String = replace(Regex("(?is)<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
}
