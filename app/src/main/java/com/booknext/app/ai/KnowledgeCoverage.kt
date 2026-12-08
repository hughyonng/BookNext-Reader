package com.booknext.app.ai

/** 建库目标：本地基础库，或包含事件/证据的完整 V2。 */
enum class KnowledgeCoverageTarget {
    BASIC,
    FULL_V2,
}

/**
 * 2026-12-05 A7 复核修复新增（优先级1 第3点）：三个全书类工具（人物关系/前情提要/全书概括）各自判断
 * 「知识库覆盖得够不够回答这个问题」，不再用单一的"全书10%阈值"这种粗糙标准（复核意见二）：
 * - [Tool.PEOPLE]（人物关系）：要求当前章已覆盖 + 已读范围内没有大段空洞；
 * - [Tool.RECAP]（前情提要）：要求最近若干章连续覆盖（含当前章）；
 * - [Tool.SUMMARY]（全书概括，对应 ask() 里被 [AskIntent] 判定为"整体性问题"的情况）：允许部分覆盖，
 *   只要有任何章节完成就可以用，附带"基于已整理的第1~N章"这种措辞，不强求全覆盖。
 *
 * 三层覆盖判定建在已完成章节号集合（[ChapterKnowledgeStatus.DONE]/[ChapterKnowledgeStatus.EMPTY_CONFIRMED]
 * 都算"这一章完成"，由调用方从 [com.booknext.app.data.repository.ChapterKnowledgeRepository] 查出集合）上，
 * 这里只做纯计算，不接数据库，方便单元测试。
 */
object KnowledgeCoverage {
    enum class Tool { PEOPLE, RECAP, SUMMARY, TIMELINE, MYSTERY }

    /** [ok]：知识库覆盖得够不够支撑这个工具；[coveredUpTo]：从第0章开始连续覆盖到的最后一章下标
     * （-1 表示连第0章都没覆盖）；[note]：给用户看的措辞，目前只有 SUMMARY 会用到。 */
    data class Verdict(val ok: Boolean, val coveredUpTo: Int, val note: String = "")

    /** 前情提要要求连续覆盖的窗口大小（含当前章）：最近这么多章都要有，才认为"前情"接得上 */
    const val RECAP_WINDOW = 10

    /** 人物关系要求已读范围内的覆盖比例至少达到这个值，才认为"没有大段空洞" */
    const val PEOPLE_MIN_COVERAGE_RATIO = 0.8

    /** 从第0章开始，[completed] 里连续覆盖到的最后一章下标；一上来第0章就没覆盖时返回 -1。
     * 这是"找断点"的核心：只认从头连续的那一段，断点之后哪怕又有零散完成的章节也不算数——
     * 后面工具要用这个数字当"目前稳定可用到第几章"的标尺，不能有跳着完成的假象。 */
    fun continuousCoverage(completed: Set<Int>): Int {
        var n = -1
        while ((n + 1) in completed) n++
        return n
    }

    /**
     * 按工具类型给出覆盖判定。[currentChapter] 是用户当前阅读到的章节下标（从0开始）。
     */
    fun evaluate(tool: Tool, completed: Set<Int>, currentChapter: Int): Verdict {
        val coveredUpTo = continuousCoverage(completed)
        return when (tool) {
            Tool.PEOPLE -> {
                val readRange = 0..currentChapter.coerceAtLeast(0)
                val readCount = readRange.count()
                val coveredCount = readRange.count { it in completed }
                val ratio = if (readCount == 0) 1.0 else coveredCount.toDouble() / readCount
                val ok = currentChapter in completed && ratio >= PEOPLE_MIN_COVERAGE_RATIO
                Verdict(ok, coveredUpTo)
            }
            Tool.RECAP -> {
                val windowStart = (currentChapter - RECAP_WINDOW + 1).coerceAtLeast(0)
                val ok = (windowStart..currentChapter).all { it in completed }
                Verdict(ok, coveredUpTo)
            }
            Tool.SUMMARY -> {
                val ok = coveredUpTo >= 0
                Verdict(ok, coveredUpTo, if (ok) "基于已整理的第1~${coveredUpTo + 1}章" else "")
            }
            Tool.TIMELINE -> {
                val readRange = 0..currentChapter.coerceAtLeast(0)
                val ok = readRange.all { it in completed }
                val note = when {
                    ok -> ""
                    coveredUpTo >= 0 -> "基于已整理的第1~${coveredUpTo + 1}章，时间线可能缺少未整理章节"
                    else -> "知识库尚未覆盖开头，时间线可能不完整"
                }
                Verdict(ok, coveredUpTo, note)
            }
            Tool.MYSTERY -> {
                val readRange = 0..currentChapter.coerceAtLeast(0)
                val readCount = readRange.count()
                val coveredCount = readRange.count { it in completed }
                val ratio = if (readCount == 0) 1.0 else coveredCount.toDouble() / readCount
                val ok = currentChapter in completed && ratio >= PEOPLE_MIN_COVERAGE_RATIO
                val note = when {
                    ok -> ""
                    coveredUpTo >= 0 -> "基于已整理的第1~${coveredUpTo + 1}章，线索和疑点可能不完整"
                    else -> "知识库尚未覆盖开头，线索和疑点可能不完整"
                }
                Verdict(ok, coveredUpTo, note)
            }
        }
    }
}
