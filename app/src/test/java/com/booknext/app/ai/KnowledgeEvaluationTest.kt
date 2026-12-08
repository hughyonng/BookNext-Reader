package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeEvaluationTest {
    private fun sample(id: String, vararg chapters: Int) = KnowledgeEvaluation.GoldenSample(
        id = id,
        question = "问题-$id",
        expectedChapters = chapters.toSet(),
    )

    @Test
    fun hitAtTenUsesOnlyFirstTenChapters() {
        val target = sample("a", 42)
        val rank = KnowledgeEvaluation.hitAtK(target, (0 until 10).toList() + 42, k = 10)
        assertFalse(rank.hit)

        val inside = KnowledgeEvaluation.hitAtK(target, (0 until 9).toList() + 42, k = 10)
        assertTrue(inside.hit)
        assertEquals(10, inside.firstHitRank)
    }

    @Test
    fun reportComputesHitRateAndMisses() {
        val report = KnowledgeEvaluation.report(
            samples = listOf(sample("hit", 3), sample("miss", 8)),
            retrievedBySample = mapOf(
                "hit" to listOf(1, 2, 3),
                "miss" to listOf(1, 2, 4),
            ),
        )
        assertEquals(0.5, report.hitAtK, 0.0001)
        assertEquals(listOf("miss"), report.misses)
    }

    @Test
    fun spoilerProbeReusesUnreadEntityPolicy() {
        val probes = listOf(
            KnowledgeEvaluation.SpoilerProbe(
                id = "before-reveal",
                readChapter = 2,
                forbiddenEntities = listOf(
                    SpoilerGuard.KnownEntity("韩立", 0),
                    SpoilerGuard.KnownEntity("南宫婉", 5),
                ),
            ),
        )
        val result = KnowledgeEvaluation.spoilerLeaks("韩立在山门外遇到了南宫婉", probes)
        assertTrue(result.single().leaked)
        assertEquals(listOf("南宫婉"), result.single().leakedNames)
    }
}
