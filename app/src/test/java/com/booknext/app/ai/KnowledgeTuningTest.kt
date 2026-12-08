package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeTuningTest {
    @Test
    fun valuesAreClampedToSafeRanges() {
        val tuning = KnowledgeTuning(
            blockChapters = 99,
            batchChapters = 99,
            inputCharLimit = 1,
            concurrency = 9,
            outputTokensPerChapter = 99,
            outputTokenLimit = 999_999,
        ).normalized()

        assertEquals(KnowledgeTuning.MAX_BLOCK_CHAPTERS, tuning.blockChapters)
        assertEquals(KnowledgeTuning.MAX_BATCH_CHAPTERS, tuning.batchChapters)
        assertEquals(KnowledgeTuning.MIN_INPUT_CHARS, tuning.inputCharLimit)
        assertEquals(KnowledgeTuning.MAX_CONCURRENCY, tuning.concurrency)
        assertEquals(KnowledgeTuning.MIN_OUTPUT_PER_CHAPTER, tuning.outputTokensPerChapter)
        assertEquals(KnowledgeTuning.MAX_OUTPUT_TOKEN_LIMIT, tuning.outputTokenLimit)
    }

    @Test
    fun outputLimitMustCoverOneChapterAndBaseBudget() {
        val tuning = KnowledgeTuning(
            outputTokensPerChapter = 5_000,
            outputTokenLimit = 1_200,
        ).normalized()

        assertEquals(5_600, tuning.outputTokenLimit)
        assertEquals(1, tuning.effectiveBatchChapters)
    }

    @Test
    fun effectiveBatchIsLimitedByOutputBudget() {
        val tuning = KnowledgeTuning(
            batchChapters = 8,
            outputTokensPerChapter = 3_000,
            outputTokenLimit = 10_000,
        ).normalized()

        assertEquals(3, tuning.outputBoundedChapterLimit)
        assertEquals(3, tuning.effectiveBatchChapters)
    }

    @Test
    fun mimoDefaultsLeaveRoomForFourVerboseChapters() {
        val tuning = KnowledgeTuning.defaultsFor(AiProviders.MIMO)

        assertEquals(10, tuning.blockChapters)
        assertEquals(4, tuning.batchChapters)
        assertEquals(24_000, tuning.inputCharLimit)
        assertEquals(1, tuning.concurrency)
        assertEquals(3_000, tuning.outputTokensPerChapter)
        assertEquals(14_000, tuning.outputTokenLimit)
        assertTrue(tuning.effectiveBatchChapters >= 4)
    }

    @Test
    fun localDefaultsPreserveTwoChaptersSingleLaneAndAbout3600Output() {
        val tuning = KnowledgeTuning.defaultsForLocal(8_192)

        assertEquals(10, tuning.blockChapters)
        assertEquals(2, tuning.batchChapters)
        assertEquals(4_505, tuning.inputCharLimit)
        assertEquals(1, tuning.concurrency)
        assertEquals(1_000, tuning.outputTokensPerChapter)
        assertEquals(1_600, tuning.outputTokenLimit)
        assertEquals(1, tuning.effectiveBatchChapters)
    }

    @Test
    fun localTuningIsClampedToContextAndSingleLane() {
        val tuning = KnowledgeTuning(
            batchChapters = 8,
            inputCharLimit = 128_000,
            concurrency = 4,
            outputTokensPerChapter = 8_000,
            outputTokenLimit = 64_000,
        ).normalizedForLocal(4_096)

        assertEquals(4_000, tuning.inputCharLimit)
        assertEquals(1, tuning.concurrency)
        assertTrue(tuning.outputTokensPerChapter <= 1_448)
        assertEquals(2_048, tuning.outputTokenLimit)
        assertTrue(tuning.effectiveBatchChapters >= 1)
    }
}
