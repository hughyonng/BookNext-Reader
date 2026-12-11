package com.booknext.app.ai

import kotlin.math.log2
import kotlin.random.Random

data class RankingMetrics(
    val count: Int,
    val hitAt1: Double,
    val hitAt5: Double,
    val hitAtK: Double,
    val mrr: Double,
    val ndcgAtK: Double,
    val hitAtKConfidence: ConfidenceInterval,
    val mrrConfidence: ConfidenceInterval,
)

data class ConfidenceInterval(
    val low: Double,
    val high: Double,
)

object RetrievalMetrics {
    fun summarize(
        ranks: List<Int>,
        k: Int,
        bootstrapSamples: Int = 1_000,
    ): RankingMetrics {
        require(k > 0)
        if (ranks.isEmpty()) {
            return RankingMetrics(
                count = 0,
                hitAt1 = 0.0,
                hitAt5 = 0.0,
                hitAtK = 0.0,
                mrr = 0.0,
                ndcgAtK = 0.0,
                hitAtKConfidence = ConfidenceInterval(0.0, 0.0),
                mrrConfidence = ConfidenceInterval(0.0, 0.0),
            )
        }
        val hits = ranks.map { if (it in 1..k) 1.0 else 0.0 }
        val reciprocalRanks = ranks.map { if (it > 0) 1.0 / it else 0.0 }
        val ndcgs = ranks.map { rank ->
            if (rank in 1..k) 1.0 / log2(rank + 1.0) else 0.0
        }
        return RankingMetrics(
            count = ranks.size,
            hitAt1 = ranks.count { it == 1 }.toDouble() / ranks.size,
            hitAt5 = ranks.count { it in 1..5 }.toDouble() / ranks.size,
            hitAtK = hits.average(),
            mrr = reciprocalRanks.average(),
            ndcgAtK = ndcgs.average(),
            hitAtKConfidence = bootstrap(hits, bootstrapSamples),
            mrrConfidence = bootstrap(reciprocalRanks, bootstrapSamples),
        )
    }

    private fun bootstrap(values: List<Double>, samples: Int): ConfidenceInterval {
        if (values.isEmpty()) return ConfidenceInterval(0.0, 0.0)
        val random = Random(0x4B4F_4E57)
        val means = DoubleArray(samples.coerceAtLeast(1)) {
            var sum = 0.0
            repeat(values.size) {
                sum += values[random.nextInt(values.size)]
            }
            sum / values.size
        }
        means.sort()
        val lowIndex = ((means.size - 1) * 0.025).toInt().coerceIn(means.indices)
        val highIndex = ((means.size - 1) * 0.975).toInt().coerceIn(means.indices)
        return ConfidenceInterval(means[lowIndex], means[highIndex])
    }
}
