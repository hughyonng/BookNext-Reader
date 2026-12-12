package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeQualityAcceptancePolicyTest {
    @Test
    fun currentUnifiedBaselinePasses() {
        val report = KnowledgeQualityAcceptancePolicy.evaluate(
            KnowledgeQualityAcceptancePolicy.Metrics(
                retrievalHitAtK = 0.80,
                retrievalMrr = 0.5078,
                coreEventRecall = 0.691,
                coreEventPrecision = 0.171,
                microActionRate = 0.003,
                participantAccuracy = 0.498,
                keyItemRecall = 0.875,
                keyItemPrecision = 0.387,
            ),
        )

        assertEquals(KnowledgeAcceptanceStatus.PASS, report.status)
        assertTrue(report.failedMetrics.isEmpty())
        assertTrue(report.warningMetrics.isEmpty())
    }

    @Test
    fun warningAndFailureBoundariesAreDistinguished() {
        val report = KnowledgeQualityAcceptancePolicy.evaluate(
            KnowledgeQualityAcceptancePolicy.Metrics(
                retrievalHitAtK = 0.70,
                retrievalMrr = 0.30,
                coreEventRecall = 0.40,
                coreEventPrecision = 0.12,
                microActionRate = 0.08,
                participantAccuracy = 0.40,
                keyItemRecall = 0.60,
                keyItemPrecision = 0.25,
            ),
        )

        assertEquals(KnowledgeAcceptanceStatus.FAIL, report.status)
        assertEquals(
            setOf("retrieval.mrr", "event.coreRecall"),
            report.failedMetrics.map { it.key }.toSet(),
        )
        assertTrue(report.warningMetrics.any { it.key == "retrieval.hitAtK" })
        assertTrue(report.warningMetrics.any { it.key == "event.microActionRate" })
    }
}
