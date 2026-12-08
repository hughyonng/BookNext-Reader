package com.booknext.app.ai

/**
 * 知识库结构化抽取的运行时参数。参数按在线服务分别保存，修改后从下一批建库任务开始生效。
 */
data class KnowledgeTuning(
    val blockChapters: Int = 10,
    val batchChapters: Int = 2,
    val inputCharLimit: Int = 12_000,
    val concurrency: Int = 1,
    val outputTokensPerChapter: Int = 1_500,
    val outputTokenLimit: Int = 6_000,
) {
    fun normalized(): KnowledgeTuning {
        val perChapter = outputTokensPerChapter.coerceIn(MIN_OUTPUT_PER_CHAPTER, MAX_OUTPUT_PER_CHAPTER)
        return copy(
            blockChapters = blockChapters.coerceIn(MIN_BLOCK_CHAPTERS, MAX_BLOCK_CHAPTERS),
            batchChapters = batchChapters.coerceIn(MIN_BATCH_CHAPTERS, MAX_BATCH_CHAPTERS),
            inputCharLimit = inputCharLimit.coerceIn(MIN_INPUT_CHARS, MAX_INPUT_CHARS),
            concurrency = concurrency.coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY),
            outputTokensPerChapter = perChapter,
            outputTokenLimit = outputTokenLimit
                .coerceIn(MIN_OUTPUT_TOKEN_LIMIT, MAX_OUTPUT_TOKEN_LIMIT)
                .coerceAtLeast(perChapter + BASE_OUTPUT_TOKENS),
        )
    }

    /**
     * 本机模型同时受上下文长度和单线程推理约束：
     * 输入最多占上下文约 55%，输出最多占一半，并发固定为 1。
     */
    fun normalizedForLocal(contextTokens: Int): KnowledgeTuning {
        val maxOutput = localMaxOutputTokens(contextTokens)
        val maxPerChapter = (maxOutput - BASE_OUTPUT_TOKENS)
            .coerceIn(MIN_OUTPUT_PER_CHAPTER, MAX_OUTPUT_PER_CHAPTER)
        val perChapter = outputTokensPerChapter.coerceIn(MIN_OUTPUT_PER_CHAPTER, maxPerChapter)
        return copy(
            blockChapters = blockChapters.coerceIn(MIN_BLOCK_CHAPTERS, MAX_BLOCK_CHAPTERS),
            batchChapters = batchChapters.coerceIn(MIN_BATCH_CHAPTERS, MAX_BATCH_CHAPTERS),
            inputCharLimit = inputCharLimit.coerceIn(
                MIN_LOCAL_INPUT_CHARS,
                localMaxInputChars(contextTokens),
            ),
            concurrency = 1,
            outputTokensPerChapter = perChapter,
            outputTokenLimit = outputTokenLimit
                .coerceIn(MIN_OUTPUT_TOKEN_LIMIT, maxOutput)
                .coerceAtLeast(perChapter + BASE_OUTPUT_TOKENS),
        )
    }

    val outputBoundedChapterLimit: Int
        get() = ((outputTokenLimit - BASE_OUTPUT_TOKENS).coerceAtLeast(1) / outputTokensPerChapter)
            .coerceAtLeast(1)

    val effectiveBatchChapters: Int
        get() = batchChapters.coerceAtMost(outputBoundedChapterLimit)

    companion object {
        const val MIN_BLOCK_CHAPTERS = 1
        const val MAX_BLOCK_CHAPTERS = 30
        const val MIN_BATCH_CHAPTERS = 1
        const val MAX_BATCH_CHAPTERS = 10
        const val MIN_INPUT_CHARS = 4_000
        const val MAX_INPUT_CHARS = 128_000
        const val MIN_CONCURRENCY = 1
        const val MAX_CONCURRENCY = 4
        const val MIN_OUTPUT_PER_CHAPTER = 600
        const val MAX_OUTPUT_PER_CHAPTER = 8_000
        const val MIN_OUTPUT_TOKEN_LIMIT = 1_200
        const val MAX_OUTPUT_TOKEN_LIMIT = 64_000
        const val BASE_OUTPUT_TOKENS = 600

        fun defaultsFor(provider: AiProvider): KnowledgeTuning = KnowledgeTuning(
            blockChapters = provider.knowledgeBlockChapters,
            batchChapters = provider.knowledgeBatchSize,
            inputCharLimit = provider.knowledgeInputCharLimit,
            concurrency = provider.knowledgeConcurrency,
            outputTokensPerChapter = provider.knowledgeOutputTokensPerChapter,
            outputTokenLimit = provider.knowledgeOutputTokenLimit,
        ).normalized()

        /**
         * 离线默认保持最初验证过的形状：2 章、1 路、约 3600 输出。
         * 4K 上下文模型自动缩到上下文允许的输出上限。
         */
        fun defaultsForLocal(contextTokens: Int): KnowledgeTuning {
            val maxOutput = localMaxOutputTokens(contextTokens)
            val outputLimit = minOf(LOCAL_BASIC_OUTPUT_LIMIT, maxOutput)
            val perChapter = minOf(1_000, outputLimit - BASE_OUTPUT_TOKENS)
                .coerceAtLeast(MIN_OUTPUT_PER_CHAPTER)
            return KnowledgeTuning(
                blockChapters = 10,
                batchChapters = 2,
                inputCharLimit = localMaxInputChars(contextTokens),
                concurrency = 1,
                outputTokensPerChapter = perChapter,
                outputTokenLimit = outputLimit,
            ).normalizedForLocal(contextTokens)
        }

        fun localMaxInputChars(contextTokens: Int): Int =
            (contextTokens.coerceAtLeast(2_048) * 0.55)
                .toInt()
                .coerceIn(MIN_LOCAL_INPUT_CHARS, MAX_INPUT_CHARS)

        fun localMaxOutputTokens(contextTokens: Int): Int =
            (contextTokens.coerceAtLeast(2_400) / 2)
                .coerceIn(MIN_OUTPUT_TOKEN_LIMIT, MAX_OUTPUT_TOKEN_LIMIT)

        const val MIN_LOCAL_INPUT_CHARS = 4_000
        const val LOCAL_DEFAULT_OUTPUT_LIMIT = 3_600
        const val LOCAL_BASIC_OUTPUT_LIMIT = 1_600
    }
}
