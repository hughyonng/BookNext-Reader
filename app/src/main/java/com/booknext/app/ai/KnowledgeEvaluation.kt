package com.booknext.app.ai

/**
 * 知识库回归评测的纯函数工具。
 *
 * 题库只记录问题、期望命中的章节和期望实体；不在这里生成“标准答案”，
 * 避免把模型输出冒充人工标注真值。
 */
object KnowledgeEvaluation {
    data class GoldenSample(
        val id: String,
        val question: String,
        val expectedChapters: Set<Int>,
        val expectedEntities: Set<String> = emptySet(),
        val notes: String = "",
    )

    data class HitResult(
        val sampleId: String,
        val hit: Boolean,
        val firstHitRank: Int?,
    )

    data class Report(
        val results: List<HitResult>,
        val hitAtK: Double,
        val misses: List<String>,
    )

    data class SpoilerProbe(
        val id: String,
        val readChapter: Int,
        val forbiddenEntities: List<SpoilerGuard.KnownEntity>,
    )

    data class LeakResult(
        val probeId: String,
        val leakedNames: List<String>,
    ) {
        val leaked: Boolean get() = leakedNames.isNotEmpty()
    }

    fun hitAtK(sample: GoldenSample, retrievedChapters: List<Int>, k: Int = 10): HitResult {
        val rank = retrievedChapters
            .asSequence()
            .take(k)
            .indexOfFirst { it in sample.expectedChapters }
            .let { if (it < 0) null else it + 1 }
        return HitResult(sample.id, rank != null, rank)
    }

    fun report(samples: List<GoldenSample>, retrievedBySample: Map<String, List<Int>>, k: Int = 10): Report {
        if (samples.isEmpty()) return Report(emptyList(), 0.0, emptyList())
        val results = samples.map { hitAtK(it, retrievedBySample[it.id].orEmpty(), k) }
        val misses = results.filterNot { it.hit }.map { it.sampleId }
        return Report(
            results = results,
            hitAtK = results.count { it.hit }.toDouble() / results.size,
            misses = misses,
        )
    }

    fun spoilerLeaks(
        answer: String,
        probes: List<SpoilerProbe>,
    ): List<LeakResult> = probes.map { probe ->
        LeakResult(
            probeId = probe.id,
            leakedNames = SpoilerGuard.unreadMentions(answer, probe.forbiddenEntities, probe.readChapter),
        )
    }
}
