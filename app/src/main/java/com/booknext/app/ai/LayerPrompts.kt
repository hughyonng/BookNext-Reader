package com.booknext.app.ai

/**
 * B5：把同一层里若干条逐章摘要（来自 B2/B4）综合成一条分层摘要（RAPTOR 式分层摘要）。
 *
 * 和 B2 的 [ExtractPrompts] 不一样：这里喂给模型的材料已经是摘要，不是原文，模型要做的是"综合改写"
 * 不是"从原文抽取"，所以不需要行格式解析——模型直接输出一段连贯文字，[parse] 只做去除模型常加的
 * 装饰（markdown 加粗、列表符号、首尾引号、"好的，以下是…"之类的寒暄不在这里处理，留给提示词约束）。
 */
object LayerPrompts {
    private const val SYS = "你在给一部长篇小说的连续若干章写一段承上启下的综合摘要，读者是已经读到这里的人。" +
        "材料是这些章节各自的摘要，不是原文；把它们按顺序综合改写成一段连贯的话，保留具体的人物和事件，" +
        "不要罗列成一条一条，不要补充材料没提到的内容，不要评论或推荐。" +
        "直接输出这段摘要正文，不要加标题、不要用 markdown、不要寒暄（不要在前面加「好的」之类的话）。"

    private val LEADING_BULLET = Regex("""^[-*•·]\s*""")
    private val WRAPPING_QUOTES = Regex("""^[\u201c\u2018"']|[\u201d\u2019"']$""")

    /** 容错清理：去掉模型常加的装饰；和 [ExtractPrompts.parse] 不同，这里材料本身就是一段连贯的话，
     * 不认行格式前缀，只做去装饰。 */
    fun parse(raw: String): String {
        var t = raw.trim().replace("**", "")
        t = LEADING_BULLET.replace(t, "")
        t = WRAPPING_QUOTES.replace(t, "")
        return t.trim()
    }

    /** [chapterSummaries] 按章节顺序排列的（展示标签, 摘要），例如标签"第3章"；[rangeLabel] 给模型看的
     * 整层范围描述，例如"第1~30章" */
    fun messages(title: String, author: String, rangeLabel: String, chapterSummaries: List<Pair<String, String>>): List<ChatMessage> {
        val user = buildString {
            if (title.isNotBlank()) append("书名：《").append(title.trim()).append("》\n")
            if (author.isNotBlank()) append("作者：").append(author.trim()).append('\n')
            append("范围：").append(rangeLabel).append('\n')
            append("\n【各章摘要】\n")
            chapterSummaries.forEach { (label, summary) -> append(label).append("：").append(summary.trim()).append('\n') }
            append("\n请把以上内容综合改写成一段 150~250 字的连贯摘要。")
        }
        return listOf(ChatMessage("system", SYS), ChatMessage("user", user))
    }
}
