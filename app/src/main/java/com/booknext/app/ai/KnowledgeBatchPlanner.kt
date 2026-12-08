package com.booknext.app.ai

/**
 * 知识库 V2 的批次规划：同时满足单批章数和输入字符预算，并优先使用最少批次。
 * 例如 10 章、单批上限 8 时输出 5+5；单批上限 4 时输出 4+3+3。
 */
object KnowledgeBatchPlanner {
    private const val MIN_INPUT_CHARS = 1_200
    private const val BASE_OUTPUT_TOKENS = 600
    private const val BLOCK_SUMMARY_TOKENS = 600

    fun inputCharBudget(generator: TextGenerator): Int =
        inputCharBudget(generator.inputCharLimit)

    fun inputCharBudget(inputCharLimit: Int): Int =
        inputCharLimit.coerceAtLeast(MIN_INPUT_CHARS)

    fun balancedBatches(
        chapters: List<BookChapter>,
        maxChapters: Int,
        maxInputChars: Int,
    ): List<List<BookChapter>> {
        require(maxChapters > 0)
        require(maxInputChars > 0)
        if (chapters.isEmpty()) return emptyList()

        val prefixChars = LongArray(chapters.size + 1)
        chapters.forEachIndexed { index, chapter ->
            prefixChars[index + 1] = prefixChars[index] + chapter.text.length
        }
        val minBatches = (chapters.size + maxChapters - 1) / maxChapters
        for (batchCount in minBatches..chapters.size) {
            val sizes = bestPartition(
                chapterCount = chapters.size,
                batchCount = batchCount,
                maxChapters = maxChapters,
                maxInputChars = maxInputChars,
                prefixChars = prefixChars,
            ) ?: continue
            var start = 0
            return sizes.map { size ->
                val end = start + size
                chapters.subList(start, end).toList().also { start = end }
            }
        }
        error("无法规划知识库批次")
    }

    /**
     * 固定批次数量时，优先让最长批次最短，其次让最重批次的字符数最少。
     * 同一代价下从前往后放大批次，例如 10 章 / 3 批选择 4+3+3。
     */
    private fun bestPartition(
        chapterCount: Int,
        batchCount: Int,
        maxChapters: Int,
        maxInputChars: Int,
        prefixChars: LongArray,
    ): List<Int>? {
        var best: List<Int>? = null
        val current = ArrayList<Int>(batchCount)

        fun maxCharsFor(sizes: List<Int>): Long {
            var start = 0
            return sizes.maxOf { size ->
                val end = start + size
                val chars = prefixChars[end] - prefixChars[start]
                start = end
                chars
            }
        }

        fun better(candidate: List<Int>): Boolean {
            val previous = best ?: return true
            val candidateMaxSize = candidate.max()
            val previousMaxSize = previous.max()
            if (candidateMaxSize != previousMaxSize) return candidateMaxSize < previousMaxSize
            val candidateMaxChars = maxCharsFor(candidate)
            val previousMaxChars = maxCharsFor(previous)
            if (candidateMaxChars != previousMaxChars) return candidateMaxChars < previousMaxChars
            return candidate.zip(previous).firstOrNull { (a, b) -> a != b }
                ?.let { (a, b) -> a > b } == true
        }

        fun search(start: Int, remainingBatches: Int) {
            val remainingChapters = chapterCount - start
            if (remainingBatches == 0) {
                if (remainingChapters == 0 && better(current)) best = current.toList()
                return
            }
            if (remainingChapters < remainingBatches ||
                remainingChapters > remainingBatches * maxChapters
            ) return

            val minimum = maxOf(1, remainingChapters - (remainingBatches - 1) * maxChapters)
            val maximum = minOf(maxChapters, remainingChapters)
            for (size in maximum downTo minimum) {
                val chars = prefixChars[start + size] - prefixChars[start]
                // 已由上层拒绝超长单章；这里只在单章批次时放行超预算内容。
                if (chars > maxInputChars && size > 1) continue
                current += size
                search(start + size, remainingBatches - 1)
                current.removeAt(current.lastIndex)
            }
        }

        search(0, batchCount)
        return best
    }

    /** 按模型 completion 上限反推一批最多能容纳几章。 */
    fun maxChaptersForOutput(generator: TextGenerator): Int {
        val available = (generator.outputTokenLimit - BASE_OUTPUT_TOKENS).coerceAtLeast(1)
        val perChapter = generator.knowledgeOutputTokensPerChapter.coerceAtLeast(600)
        return (available / perChapter).coerceAtLeast(1)
    }

    fun maxTokensFor(
        generator: TextGenerator,
        chapters: List<BookChapter>,
        includeBlockSummary: Boolean,
    ): Int {
        val requested = BASE_OUTPUT_TOKENS +
            chapters.size * generator.knowledgeOutputTokensPerChapter +
            if (includeBlockSummary) BLOCK_SUMMARY_TOKENS else 0
        return requested.coerceIn(1_200, generator.outputTokenLimit.coerceAtLeast(1_200))
    }
}
