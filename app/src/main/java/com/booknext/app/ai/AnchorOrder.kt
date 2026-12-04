package com.booknext.app.ai

/**
 * 2026-12-05 A7 复核修复新增（优先级1 核心）：知识库后台调度按"锚点优先"顺序遍历章节，不再是
 * `for (chapter in chapters)` 从第0章死板顺序跑——复核发现的最大问题就是这样：几千章的超长篇，
 * 用户读到哪都要排在最后面才会被整理，于是"问这本书"永远只有开头几章的材料。
 *
 * 复核意见三定稿的优先级顺序：当前章 → 最近 [KnowledgeCoverage.RECAP_WINDOW] 章（前情提要窗口，
 * 这也是为什么用同一个常量——窗口内的章节是"前情提要"工具马上要用到的，优先级仅次于当前章本身）→
 * 更早的章节（从近到远）→ 之后的章节（从近到远）→ 剩余（理论上不会再新增，留作安全网）。
 *
 * 只做排序，不碰数据库、不管"这一章是不是已经完成"——调度器拿到这个顺序后，每一步仍然要用
 * [com.booknext.app.data.repository.ChapterKnowledgeRepository.isChapterComplete] 判断要不要跳过。
 */
object AnchorOrder {

    /** 返回 0-based 章节下标的遍历顺序，长度等于 [totalChapters]，每个下标出现且只出现一次。
     * [currentChapter] 超出范围时会被夹到 [0, totalChapters-1] 之间；[totalChapters] <= 0 时返回空列表。 */
    fun orderedIndices(totalChapters: Int, currentChapter: Int): List<Int> {
        if (totalChapters <= 0) return emptyList()
        val cur = currentChapter.coerceIn(0, totalChapters - 1)
        val result = LinkedHashSet<Int>()
        result.add(cur)
        // 最近 N 章（前情提要窗口，紧邻当前章之前的部分）
        for (d in 1..KnowledgeCoverage.RECAP_WINDOW) {
            val i = cur - d
            if (i >= 0) result.add(i)
        }
        // 更早：窗口之外、当前章之前的所有章节，从近到远
        var early = cur - KnowledgeCoverage.RECAP_WINDOW - 1
        while (early >= 0) { result.add(early); early-- }
        // 之后：当前章之后的所有章节，从近到远
        var later = cur + 1
        while (later < totalChapters) { result.add(later); later++ }
        // 安全网：理论上上面已经覆盖 0..totalChapters-1 的每一个下标，这里不会再新增任何元素，
        // 只是为了在逻辑有疏漏时也不会漏掉任何一章
        for (i in 0 until totalChapters) result.add(i)
        return result.toList()
    }
}
