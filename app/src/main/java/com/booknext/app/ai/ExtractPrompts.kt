package com.booknext.app.ai

/**
 * B2：逐章一次调用提取摘要/事件/人物/地点/势力/物品。
 *
 * 为什么不用 JSON：本机这档小模型（Gemma/Qwen3.5）输出合规 JSON 的概率本身不稳定，括号或引号错一个，
 * 整段就解析失败；改成「一行一条、固定前缀」的行格式，解析时按行处理，坏一行只丢那一行，不连累其余内容
 * （计划书第十七节 17.12.3 B2）。
 *
 * 这里只负责「提示词 + 解析」两件纯函数的事（可单元测试，不碰协程、不碰网络）：
 * - 持久化（章节表、逐章摘要表、逐章人物表）是 B4 的事；
 * - 「整章解析失败率超阈值就降材料量重试一次」的调用+重试逻辑在 [ChapterExtractor] 里（它才碰协程/TextGenerator）；
 * - 本机参数（材料量、温度、重试次数的具体取值）按 A0 真机日志定，是 B3 的事，这里先给个能跑的默认格式。
 */
object ExtractPrompts {

    private const val SYS = "你是在给电子书逐章建一份结构化笔记，不是在跟读者聊天。" +
        "只根据给你的这一章原文内容整理，不要补充这一章没提到的信息，不要猜测、不要联想到其他章节或后面的内容。" +
        "严格按下面的行格式输出，每一行必须以冒号前的词开头；某一类没有内容就不写那一行，不认识的类别也不要编；" +
        "不要输出任何别的文字（不要寒暄、不要用 markdown 标题或表格、不要在前面加「好的」之类的话）。"

    private val PREFIXES = listOf("SUMMARY", "EVENT", "CHARS", "PLACES", "FACTIONS", "ITEMS")

    /** 认前缀的那一行，大小写不敏感，冒号认中英文；内容在第 2 个分组里 */
    private val LINE = Regex("""^(${PREFIXES.joinToString("|")})\s*[:：]\s*(.*)$""", RegexOption.IGNORE_CASE)

    private val LEADING_BULLET = Regex("""^[-*•·]\s*""")
    private val LEADING_NUMBER = Regex("""^\d+[.、)]\s*""")

    /** CHARS 行里用来明确表示"这一章真的没有人物"的几种写法——必须是模型主动这样写，
     * 不是漏输出整行；只有命中这几种才允许 [com.booknext.app.data.repository.ChapterKnowledgeRepository]
     * 真的清空这一章的旧人物记录，否则宁可保留旧数据、标记"本章人物抽取不完整，等待重试"。 */
    private val EXPLICIT_EMPTY_TOKENS = setOf("无", "没有", "none", "n/a", "无。")

    /** CHARS / ITEMS 行里「名字｜备注」的分隔符，中英文竖线都认；没有分隔符就整段当名字，备注留空 */
    private fun splitNote(content: String): NamedNote {
        val i = content.indexOfFirst { it == '|' || it == '｜' }
        return if (i < 0) NamedNote(content.trim()) else NamedNote(content.substring(0, i).trim(), content.substring(i + 1).trim())
    }

    data class NamedNote(val name: String, val note: String = "")

    data class ChapterExtraction(
        val summary: String = "",
        val events: List<String> = emptyList(),
        val characters: List<NamedNote> = emptyList(),
        val places: List<String> = emptyList(),
        val factions: List<String> = emptyList(),
        val items: List<NamedNote> = emptyList(),
        /** 认出前缀但冒号后面是空的行数（这是唯一算"坏行"的情况；模型多余的寒暄、空行不算，直接忽略） */
        val droppedLines: Int = 0,
        /** A7 复核修复新增：这次输出里有没有出现过「CHARS:」这一行（不管内容是不是"无"）——
         * 没出现过，说明模型大概率漏写了整行，不能当成"这一章真的没有人物"去清空旧记录，
         * 只有明确写了 CHARS: 无（见 [charsExplicitlyEmpty]）才算真的确认为空。 */
        val sawCharsLine: Boolean = false,
        /** CHARS 行内容命中 [EXPLICIT_EMPTY_TOKENS] 之一——模型主动表示这一章没有人物，不是漏写 */
        val charsExplicitlyEmpty: Boolean = false,
    ) {
        /** 六类都没抽到任何东西——这才算这次调用「什么都没提取到」，交给 [ChapterExtractor] 判断是否要降材料量重试 */
        val isEmpty: Boolean
            get() = summary.isBlank() && events.isEmpty() && characters.isEmpty() && places.isEmpty() && factions.isEmpty() && items.isEmpty()
    }

    /**
     * 容错解析：按行处理。先去掉模型常加的装饰（**加粗**、- 或 * 开头的列表符号、1. 这种编号），
     * 再按行首前缀识别；识别不出前缀的行（寒暄、空行、多余说明）直接忽略，不计入 [ChapterExtraction.droppedLines]；
     * 只有「认出前缀但冒号后面是空的」才算坏行，只丢这一行，不影响其余行。
     */
    fun parse(raw: String): ChapterExtraction {
        val summaries = ArrayList<String>()
        val events = ArrayList<String>()
        val chars = ArrayList<NamedNote>()
        val places = ArrayList<String>()
        val factions = ArrayList<String>()
        val items = ArrayList<NamedNote>()
        var dropped = 0
        var sawCharsLine = false
        var charsExplicitlyEmpty = false
        for (rawLine in raw.replace("\r\n", "\n").split('\n')) {
            val cleaned = rawLine.trim().replace("**", "")
                .let { LEADING_BULLET.replace(it, "") }
                .let { LEADING_NUMBER.replace(it, "") }
            val m = LINE.find(cleaned.trim()) ?: continue
            val tag = m.groupValues[1].uppercase()
            val content = m.groupValues[2].trim()
            if (tag == "CHARS") {
                sawCharsLine = true
                if (content.lowercase() in EXPLICIT_EMPTY_TOKENS) { charsExplicitlyEmpty = true; continue }
            }
            if (content.isEmpty()) { dropped++; continue }
            when (tag) {
                "SUMMARY" -> summaries.add(content)
                "EVENT" -> events.add(content)
                "CHARS" -> chars.add(splitNote(content))
                "PLACES" -> places.add(content)
                "FACTIONS" -> factions.add(content)
                "ITEMS" -> items.add(splitNote(content))
            }
        }
        return ChapterExtraction(summaries.joinToString(" "), events, chars, places, factions, items, dropped, sawCharsLine, charsExplicitlyEmpty)
    }

    /** [material] 是已经按预算截断好的这一章原文（截断在 [ChapterExtractor] 里做，这里只管拼提示词） */
    fun messages(title: String, author: String, chapterTitle: String, material: String): List<ChatMessage> {
        val user = buildString {
            if (title.isNotBlank()) append("书名：《").append(title.trim()).append("》\n")
            if (author.isNotBlank()) append("作者：").append(author.trim()).append('\n')
            if (chapterTitle.isNotBlank()) append("章节：").append(chapterTitle.trim()).append('\n')
            append("\n请按下面的格式整理这一章的内容（每类最多这么多条：事件 8 条、人物 10 个、地点 6 个、势力 4 个、物品 6 个；没有就不写那一行）：\n")
            append("SUMMARY: 这一章讲了什么，100~150字\n")
            append("EVENT: 一件具体发生的事\n")
            append("CHARS: 人物名｜在这一章里的身份或和其他人的关系，不超过20字。如果这一章确实没有任何人物出现或提及，写 CHARS: 无——不要漏写这一行\n")
            append("PLACES: 出现的地点名\n")
            append("FACTIONS: 出现的门派/势力/组织名\n")
            append("ITEMS: 出现的重要物品名｜简要说明，不超过20字\n")
            append("\n【这一章原文】\n").append(material.trim())
        }
        return listOf(ChatMessage("system", SYS), ChatMessage("user", user))
    }
}
