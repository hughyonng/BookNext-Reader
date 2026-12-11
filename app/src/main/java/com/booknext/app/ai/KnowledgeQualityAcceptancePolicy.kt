package com.booknext.app.ai

enum class KnowledgeAcceptanceStatus {
    PASS,
    WARN,
    FAIL,
}

data class KnowledgeAcceptanceMetric(
    val key: String,
    val value: Double,
    val passThreshold: Double,
    val warnThreshold: Double,
    val higherIsBetter: Boolean,
    val status: KnowledgeAcceptanceStatus,
)

data class KnowledgeQualityAcceptanceReport(
    val status: KnowledgeAcceptanceStatus,
    val metrics: List<KnowledgeAcceptanceMetric>,
) {
    val failedMetrics: List<KnowledgeAcceptanceMetric>
        get() = metrics.filter { it.status == KnowledgeAcceptanceStatus.FAIL }

    val warningMetrics: List<KnowledgeAcceptanceMetric>
        get() = metrics.filter { it.status == KnowledgeAcceptanceStatus.WARN }
}

/**
 * 知识质量统一验收阈值。
 *
 * PASS 表示达到当前端侧可接受水平；WARN 表示仍可用但应进入下一轮优化；
 * FAIL 表示不应宣称本轮质量达标。
 */
object KnowledgeQualityAcceptancePolicy {
    data class Metrics(
        val retrievalHitAtK: Double,
        val retrievalMrr: Double,
        val coreEventRecall: Double,
        val coreEventPrecision: Double,
        val microActionRate: Double,
        val participantAccuracy: Double,
        val keyItemRecall: Double,
        val keyItemPrecision: Double,
    )

    fun evaluate(metrics: Metrics): KnowledgeQualityAcceptanceReport {
        val results = listOf(
            metric(
                key = "retrieval.hitAtK",
                value = metrics.retrievalHitAtK,
                passThreshold = 0.75,
                warnThreshold = 0.65,
                higherIsBetter = true,
            ),
            metric(
                key = "retrieval.mrr",
                value = metrics.retrievalMrr,
                passThreshold = 0.45,
                warnThreshold = 0.35,
                higherIsBetter = true,
            ),
            metric(
                key = "event.coreRecall",
                value = metrics.coreEventRecall,
                passThreshold = 0.60,
                warnThreshold = 0.45,
                higherIsBetter = true,
            ),
            metric(
                key = "event.corePrecision",
                value = metrics.coreEventPrecision,
                passThreshold = 0.15,
                warnThreshold = 0.10,
                higherIsBetter = true,
            ),
            metric(
                key = "event.microActionRate",
                value = metrics.microActionRate,
                passThreshold = 0.05,
                warnThreshold = 0.10,
                higherIsBetter = false,
            ),
            metric(
                key = "event.participantAccuracy",
                value = metrics.participantAccuracy,
                passThreshold = 0.45,
                warnThreshold = 0.35,
                higherIsBetter = true,
            ),
            metric(
                key = "item.keyRecall",
                value = metrics.keyItemRecall,
                passThreshold = 0.70,
                warnThreshold = 0.50,
                higherIsBetter = true,
            ),
            metric(
                key = "item.keyPrecision",
                value = metrics.keyItemPrecision,
                passThreshold = 0.30,
                warnThreshold = 0.20,
                higherIsBetter = true,
            ),
        )
        val overall = when {
            results.any { it.status == KnowledgeAcceptanceStatus.FAIL } ->
                KnowledgeAcceptanceStatus.FAIL
            results.any { it.status == KnowledgeAcceptanceStatus.WARN } ->
                KnowledgeAcceptanceStatus.WARN
            else -> KnowledgeAcceptanceStatus.PASS
        }
        return KnowledgeQualityAcceptanceReport(overall, results)
    }

    private fun metric(
        key: String,
        value: Double,
        passThreshold: Double,
        warnThreshold: Double,
        higherIsBetter: Boolean,
    ): KnowledgeAcceptanceMetric {
        val status = if (higherIsBetter) {
            when {
                value >= passThreshold -> KnowledgeAcceptanceStatus.PASS
                value >= warnThreshold -> KnowledgeAcceptanceStatus.WARN
                else -> KnowledgeAcceptanceStatus.FAIL
            }
        } else {
            when {
                value <= passThreshold -> KnowledgeAcceptanceStatus.PASS
                value <= warnThreshold -> KnowledgeAcceptanceStatus.WARN
                else -> KnowledgeAcceptanceStatus.FAIL
            }
        }
        return KnowledgeAcceptanceMetric(
            key = key,
            value = value,
            passThreshold = passThreshold,
            warnThreshold = warnThreshold,
            higherIsBetter = higherIsBetter,
            status = status,
        )
    }
}
