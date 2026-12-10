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
        return orderedIndexValues((0 until totalChapters).toList(), currentChapter)
    }

    /** 章节下标可以因前置页过滤而出现空洞；按实际存在的下标做同样的锚点优先排序。 */
    fun orderedIndexValues(indices: List<Int>, currentChapter: Int): List<Int> {
        val sorted = indices.distinct().sorted()
        if (sorted.isEmpty()) return emptyList()
        val currentIndex = sorted.indexOfFirst { it >= currentChapter }.takeIf { it >= 0 }
            ?: sorted.lastIndex
        val cur = sorted[currentIndex]
        val result = LinkedHashSet<Int>()
        result.add(cur)
        // 最近 N 章（前情提要窗口，紧邻当前章之前的部分）
        for (pos in currentIndex - 1 downTo (currentIndex - KnowledgeCoverage.RECAP_WINDOW).coerceAtLeast(0)) {
            result.add(sorted[pos])
        }
        // 更早：窗口之外、当前章之前的所有章节，从近到远
        val earlier = ArrayList<Int>()
        var earlierPos = currentIndex - KnowledgeCoverage.RECAP_WINDOW - 1
        while (earlierPos >= 0) {
            earlier += sorted[earlierPos]
            earlierPos--
        }
        earlier.forEach(result::add)
        // 之后：当前章之后的所有章节，从近到远
        var later = currentIndex + 1
        while (later < sorted.size) { result.add(sorted[later]); later++ }
        // 安全网：理论上上面已经覆盖每一个实际存在的下标，这里不会再新增任何元素，
        // 只是为了在逻辑有疏漏时也不会漏掉任何一章
        sorted.forEach(result::add)
        return result.toList()
    }
}
