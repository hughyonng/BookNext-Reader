package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeEventDensityPolicyTest {
    @Test
    fun scalesSoftTargetWithSectionLengthWithoutSettingAMinimumEventCount() {
        assertEquals(3, KnowledgeEventDensityPolicy.evaluate(1_500, 0).softMax)
        assertEquals(5, KnowledgeEventDensityPolicy.evaluate(3_500, 0).softMax)
        assertEquals(8, KnowledgeEventDensityPolicy.evaluate(5_600, 0).softMax)
        assertEquals(28, KnowledgeEventDensityPolicy.evaluate(20_000, 0).softMax)
        assertEquals(36, KnowledgeEventDensityPolicy.evaluate(40_000, 0).softMax)
        assertFalse(KnowledgeEventDensityPolicy.evaluate(1_500, 0).overdense)
    }

    @Test
    fun hardLimitTriggersRetryInsteadOfSilentTruncation() {
        assertFalse(KnowledgeEventDensityPolicy.evaluate(3_500, 16).overdense)
        assertTrue(KnowledgeEventDensityPolicy.evaluate(3_500, 17).overdense)
        assertFalse(KnowledgeEventDensityPolicy.evaluate(30_000, 48).overdense)
        assertTrue(KnowledgeEventDensityPolicy.evaluate(30_000, 49).overdense)
    }

    @Test
    fun longRichChapterUsesLengthScaledHardLimit() {
        assertFalse(KnowledgeEventDensityPolicy.evaluate(12_535, 37).overdense)
        assertTrue(KnowledgeEventDensityPolicy.evaluate(12_535, 42).overdense)
    }
}
