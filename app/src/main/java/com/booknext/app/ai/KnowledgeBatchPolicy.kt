package com.booknext.app.ai

/** 建库批次策略；本机和慢速在线模型使用更小批次，避免一次响应过久导致进度长时间不变。 */
object KnowledgeBatchPolicy {
    fun sizeFor(modelLabel: String): Int = when {
        modelLabel.contains("本机") ||
            modelLabel.contains("Gemma", ignoreCase = true) ||
            modelLabel.contains("Qwen", ignoreCase = true) -> 3
        modelLabel.contains("混元", ignoreCase = true) ||
            modelLabel.contains("Hunyuan", ignoreCase = true) -> 4
        else -> 8
    }
}
