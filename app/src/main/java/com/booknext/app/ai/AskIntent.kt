package com.booknext.app.ai

/**
 * 问这本书（[com.booknext.app.ui.reader.AiBookViewModel.ask]）按问题意图做一个很轻量的启发式分流，
 * 不做真正的语义分类、也不做同义词扩展（2026-12-05 A7 复核意见十一明确定稿的简化版）——这正是 B10
 * 要验证"是否需要上向量检索"的问题，这一轮不提前下重注：
 * - 含"从头到尾/整体/主线/人物关系"这类词 → [Route.OVERVIEW]：走人物时间线/分层摘要（知识库材料），
 *   不对全书做逐段 BM25（那样既慢又容易命中不相关的零散片段）；
 * - 含"第N章之后/以后""第N章之前/以前"这类范围词 → [Route.RANGE]（2026-12-05 第三轮复核修复新增）：
 *   把检索池限定在这个范围内，不是无约束关键词搜索全书——真实案例：凡人修仙传"1500章之后的重要人物
 *   有哪些"，旧版因为不认识"N章之后"这种写法，退化成普通 BM25，答案全跑到了1500章之前。
 *   **范围识别的优先级排在 OVERVIEW 之前**："1500章之后的重要人物关系"同时含两类词，必须先走范围路由，
 *   否则会被 OVERVIEW 词表（"人物关系"）截走，范围限定就没有意义了。
 * - 含位置词（开头/开篇/结尾/第N章）→ [Route.POSITIONAL]：直接定位到那个位置附近的材料，
 *   不靠关键词在全书里"广撒网"搜索；
 * - 其余 → [Route.SEARCH]：维持原来的做法（摘要辅助定位 + BM25 精排）。
 */
object AskIntent {
    enum class Route { OVERVIEW, POSITIONAL, RANGE, SEARCH }

    enum class RangeDirection { AFTER, BEFORE }

    /** [number] 是用户问题里解析出来的"第N章"编号（1-based，不是 0-based 下标——下标要调用方
     * 用 [BookCorpus.findChapterIndexByNumber] 反查，查不到再退回 `number - 1`）。 */
    data class ChapterRangeRef(val number: Int, val direction: RangeDirection)

    private val OVERVIEW_WORDS = listOf(
        "从头到尾", "整体", "主线", "人物关系", "总的来说", "总体", "全书", "总共", "一共",
        "到目前为止", "目前剧情", "讲到现在", "读到现在",
    )
    private val OPENING_WORDS = listOf("开头", "开篇", "最开始")
    private val ENDING_WORDS = listOf("结尾", "最后", "结局")

    /** 「第N章/回/节」这种明确的章节引用——用正则而不是单独认"章"这个字，避免"一共多少章"这类
     * 本该走 OVERVIEW 的问题被错误地当成位置词 */
    private val CHAPTER_REF = Regex("""第[0-9〇一二三四五六七八九十百千]+[章回节]""")

    /** 「第N章」的编号部分——阿拉伯数字或中文数字都认，交给 [ChineseNumeral] 统一解析 */
    private val CHAPTER_REF_NUMBER = Regex("""第\s*([0-9〇一二三四五六七八九十百千两]+)\s*[章回节]""")

    /** 范围型："第N章之后/以后"、不带"第"字的"N章之后"也要认（真实测试题就是这么问的）；
     * 2026-12-05 第三轮复核修复新增，见类注释 */
    private val RANGE_AFTER_REGEX = Regex("""第?\s*([0-9〇一二三四五六七八九十百千两]+)\s*[章回节]\s*(?:之后|以后)""")
    private val RANGE_BEFORE_REGEX = Regex("""第?\s*([0-9〇一二三四五六七八九十百千两]+)\s*[章回节]\s*(?:之前|以前)""")

    /** 识别范围型位置引用；没有命中返回 null */
    fun rangeRef(question: String): ChapterRangeRef? {
        RANGE_AFTER_REGEX.find(question)?.let { m ->
            ChineseNumeral.parse(m.groupValues[1])?.let { return ChapterRangeRef(it, RangeDirection.AFTER) }
        }
        RANGE_BEFORE_REGEX.find(question)?.let { m ->
            ChineseNumeral.parse(m.groupValues[1])?.let { return ChapterRangeRef(it, RangeDirection.BEFORE) }
        }
        return null
    }

    fun route(question: String): Route {
        val q = question.trim()
        if (q.isEmpty()) return Route.SEARCH
        // 范围识别必须优先于整体性问题识别——"1500章之后的重要人物关系"同时含两类词，要先走范围路由
        if (rangeRef(q) != null) return Route.RANGE
        if (OVERVIEW_WORDS.any { q.contains(it) }) return Route.OVERVIEW
        if (OPENING_WORDS.any { q.contains(it) } || ENDING_WORDS.any { q.contains(it) } || CHAPTER_REF.containsMatchIn(q)) return Route.POSITIONAL
        return Route.SEARCH
    }

    /** 解析出的"第N章"编号（1-based）；不是"第N章"这种数字引用时返回 null。
     * 2026-12-05 第三轮复核修复：改名自 explicitChapterIndex，不再在这里直接减一当下标——
     * 调用方要先用 [BookCorpus.findChapterIndexByNumber] 按标题反查真实下标，查不到才退回 `number - 1`
     * （旧版直接 `number - 1` 当下标，在章节标题前面插了扉页/版权页/卷标题的书上会系统性地跑偏）。 */
    fun explicitChapterNumber(question: String): Int? {
        val m = CHAPTER_REF_NUMBER.find(question) ?: return null
        return ChineseNumeral.parse(m.groupValues[1])
    }

    fun wantsOpening(question: String): Boolean = OPENING_WORDS.any { question.contains(it) }
    fun wantsEnding(question: String): Boolean = ENDING_WORDS.any { question.contains(it) }
}
