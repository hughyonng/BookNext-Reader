package com.booknext.app.ai

data class KnowledgeBlockPlan(
    val blockIndex: Int,
    val startChapterIndex: Int,
    val endChapterIndex: Int,
    val chapters: List<BookChapter>,
)

object KnowledgeBlockPlanner {
    const val BLOCK_SIZE = 10

    fun blocks(
        chapters: List<BookChapter>,
        blockSize: Int = BLOCK_SIZE,
    ): List<KnowledgeBlockPlan> {
        if (chapters.isEmpty()) return emptyList()
        require(blockSize > 0)
        val sorted = chapters.sortedBy { it.index }
        return sorted.groupBy { it.index / blockSize }
            .toSortedMap()
            .map { (blockIndex, group) ->
                val start = blockIndex * blockSize
                val end = (start + blockSize - 1).coerceAtMost(sorted.last().index)
                KnowledgeBlockPlan(blockIndex, start, end, group)
            }
    }

    /**
     * 当前阅读位置所在块最先。
     * 防剧透开启时先向已读方向扫完，再处理未读方向；关闭时前后交替。
     */
    fun prioritizedBlocks(
        chapters: List<BookChapter>,
        currentChapter: Int,
        guardEnabled: Boolean = false,
        blockSize: Int = BLOCK_SIZE,
    ): List<KnowledgeBlockPlan> {
        val all = blocks(chapters, blockSize)
        if (all.isEmpty()) return emptyList()
        val current = all.indexOfFirst { currentChapter in it.startChapterIndex..it.endChapterIndex }
            .takeIf { it >= 0 } ?: 0
        val ordered = ArrayList<KnowledgeBlockPlan>(all.size)
        ordered += all[current]
        if (guardEnabled) {
            for (index in current - 1 downTo 0) ordered += all[index]
            for (index in current + 1 until all.size) ordered += all[index]
            return ordered
        }
        var distance = 1
        while (ordered.size < all.size) {
            all.getOrNull(current - distance)?.let(ordered::add)
            all.getOrNull(current + distance)?.let(ordered::add)
            distance++
        }
        return ordered
    }

    /** 在固定块内部按字数和章数拆批次，绝不跨块。 */
    fun batchesWithinBlock(block: KnowledgeBlockPlan, maxChars: Int, maxChapters: Int): List<List<BookChapter>> {
        require(maxChars > 0)
        require(maxChapters > 0)
        val out = ArrayList<List<BookChapter>>()
        var batch = ArrayList<BookChapter>()
        var chars = 0
        block.chapters.forEach { chapter ->
            val wouldExceed = batch.isNotEmpty() &&
                (chars + chapter.text.length > maxChars || batch.size >= maxChapters)
            if (wouldExceed) {
                out += batch
                batch = ArrayList()
                chars = 0
            }
            batch += chapter
            chars += chapter.text.length
        }
        if (batch.isNotEmpty()) out += batch
        return out
    }
}
