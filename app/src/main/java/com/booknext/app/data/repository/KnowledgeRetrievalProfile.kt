package com.booknext.app.data.repository

/**
 * 检索路径的共享预算。
 *
 * 生产检索和 benchmark 必须使用同一份配置，否则候选深度变化会让评测结果失去意义。
 */
data class KnowledgeRetrievalProfile(
    val resultLimit: Int,
    val ftsCandidateMultiplier: Int,
    val denseCandidateMultiplier: Int,
    val denseKnnMultiplier: Int,
    val minDenseCandidateDepth: Int,
    val frozenFts: Int,
    val denseSupplementSlots: Int,
) {
    fun ftsCandidateDepth(limit: Int = resultLimit): Int =
        limit * ftsCandidateMultiplier

    fun denseResultLimit(limit: Int = resultLimit): Int =
        limit * denseCandidateMultiplier

    fun denseCandidateDepth(limit: Int = resultLimit): Int =
        (denseResultLimit(limit) * denseKnnMultiplier).coerceAtLeast(minDenseCandidateDepth)
}

object KnowledgeRetrievalProfiles {
    /**
     * 当前线上策略：
     * - 最终返回 8 条；
     * - FTS 候选 32 条；
     * - Dense 候选 16 条；
     * - FTS 前 5 条冻结；
     * - Dense 只补 2 个新 passage，剩余位置用于尾部融合。
     */
    val PRODUCTION = KnowledgeRetrievalProfile(
        resultLimit = 8,
        ftsCandidateMultiplier = 4,
        denseCandidateMultiplier = 2,
        denseKnnMultiplier = 4,
        minDenseCandidateDepth = 16,
        frozenFts = 5,
        denseSupplementSlots = 2,
    )
}
