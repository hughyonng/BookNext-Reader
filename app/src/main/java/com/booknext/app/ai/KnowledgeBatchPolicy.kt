package com.booknext.app.ai

/** 建库批次策略；本机和慢速在线模型使用更小批次，避免一次响应过久导致进度长时间不变。 */
object KnowledgeBatchPolicy {
    fun sizeFor(generator: TextGenerator): Int =
        generator.knowledgeBatchSize.coerceAtMost(KnowledgeBatchPlanner.maxChaptersForOutput(generator))
            .coerceAtLeast(1)

    fun sizeFor(modelLabel: String, isLocal: Boolean = modelLabel.startsWith("本机")): Int = when {
        isLocal -> 2
        modelLabel.contains("DeepSeek", ignoreCase = true) -> 4
        modelLabel.contains("混元", ignoreCase = true) ||
            modelLabel.contains("Hunyuan", ignoreCase = true) -> 3
        else -> 2
    }
}
