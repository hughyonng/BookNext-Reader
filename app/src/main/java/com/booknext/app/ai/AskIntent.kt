package com.booknext.app.ai

/**
 * 2026-12-05 A7 复核修复新增（优先级2）：问这本书（[com.booknext.app.ui.reader.AiBookViewModel.ask]）
 * 按问题意图做一个很轻量的启发式分流，不做真正的语义分类、也不做同义词扩展（复核意见十一明确定稿的
 * 简化版）——这正是 B10 要验证"是否需要上向量检索"的问题，这一轮不提前下重注：
 * - 含"从头到尾/整体/主线/人物关系"这类词 → [Route.OVERVIEW]：走人物时间线/分层摘要（知识库材料），
 *   不对全书做逐段 BM25（那样既慢又容易命中不相关的零散片段）；
 * - 含位置词（开头/开篇/结尾/第N章）→ [Route.POSITIONAL]：直接定位到那个位置附近的材料，
 *   不靠关键词在全书里"广撒网"搜索；
 * - 其余 → [Route.SEARCH]：维持原来的做法（摘要辅助定位 + BM25 精排）。
 */
object AskIntent {
    enum class Route { OVERVIEW, POSITIONAL, SEARCH }

    private val OVERVIEW_WORDS = listOf("从头到尾", "整体", "主线", "人物关系", "总的来说", "总体", "全书", "总共", "一共")
    private val OPENING_WORDS = listOf("开头", "开篇", "最开始")
    private val ENDING_WORDS = listOf("结尾", "最后", "结局")

    /** 「第N章/回/节」这种明确的章节引用——用正则而不是单独认"章"这个字，避免"一共多少章"这类
     * 本该走 OVERVIEW 的问题被错误地当成位置词 */
    private val CHAPTER_REF = Regex("""第[0-9〇一二三四五六七八九十百千]+[章回节]""")

    /** 纯数字的章节引用，例如「第107章」「第23回」——用来直接定位到那一章的材料。
     * 中文数字引用（"第二十三回"）不在这里转换成下标——交给常规 BM25：章节标题本身往往就带着中文数字，
     * 分词后已经有一定命中率，不是完全没处理，只是不单独加一套中文数字转阿拉伯数字的换算逻辑
     * （成本和收益不成比例，这种问题远比纯数字引用少见）。解析失败返回 null。 */
    private val CHAPTER_REF_DIGITS = Regex("""第(\d+)[章回节]""")

    fun route(question: String): Route {
        val q = question.trim()
        if (q.isEmpty()) return Route.SEARCH
        if (OVERVIEW_WORDS.any { q.contains(it) }) return Route.OVERVIEW
        if (OPENING_WORDS.any { q.contains(it) } || ENDING_WORDS.any { q.contains(it) } || CHAPTER_REF.containsMatchIn(q)) return Route.POSITIONAL
        return Route.SEARCH
    }

    /** 解析出的 0-based 章节下标；不是"第N章"这种数字引用时返回 null */
    fun explicitChapterIndex(question: String): Int? {
        val m = CHAPTER_REF_DIGITS.find(question) ?: return null
        return m.groupValues[1].toIntOrNull()?.minus(1)?.takeIf { it >= 0 }
    }

    fun wantsOpening(question: String): Boolean = OPENING_WORDS.any { question.contains(it) }
    fun wantsEnding(question: String): Boolean = ENDING_WORDS.any { question.contains(it) }
}
