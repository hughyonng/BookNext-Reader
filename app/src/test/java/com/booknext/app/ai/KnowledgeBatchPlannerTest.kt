package com.booknext.app.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeBatchPlannerTest {
    private fun chapters(count: Int, chars: Int = 100) =
        (0 until count).map { BookChapter(it, "第${it + 1}章", "x".repeat(chars)) }

    @Test
    fun tenChaptersAreBalancedAsFiveAndFive() {
        val batches = KnowledgeBatchPlanner.balancedBatches(
            chapters = chapters(10),
            maxChapters = 8,
            maxInputChars = 10_000,
        )
        assertEquals(listOf(5, 5), batches.map { it.size })
    }

    @Test
    fun largerBatchLimitBalancesInsteadOfFillingFirstBatch() {
        val batches = KnowledgeBatchPlanner.balancedBatches(
            chapters = chapters(10, chars = 3_000),
            maxChapters = 7,
            maxInputChars = 19_200,
        )
        assertEquals(listOf(5, 5), batches.map { it.size })
    }

    @Test
    fun inputBudgetSplitsBeforeChapterLimit() {
        val batches = KnowledgeBatchPlanner.balancedBatches(
            chapters = chapters(6, chars = 700),
            maxChapters = 8,
            maxInputChars = 1_500,
        )
        assertEquals(3, batches.size)
        assertTrue(batches.all { batch -> batch.sumOf { it.text.length } <= 1_500 })
    }

    @Test
    fun largerInputBudgetAllowsFourChapterBatch() {
        val generator = FakeGenerator(
            outputTokenLimit = 8_000,
            knowledgeBatchSize = 4,
            knowledgeOutputTokensPerChapter = 1_850,
            inputCharLimit = 24_000,
        )
        val batches = KnowledgeBatchPlanner.balancedBatches(
            chapters = chapters(4, chars = 4_000),
            maxChapters = KnowledgeBatchPolicy.sizeFor(generator),
            maxInputChars = KnowledgeBatchPlanner.inputCharBudget(generator),
        )
        assertEquals(1, batches.size)
        assertEquals(4, batches.single().size)
    }

    @Test
    fun tenChaptersUseThreeBatchesWhenBothLimitsAllowIt() {
        val actualChapterChars = listOf(3_260, 3_259, 3_339, 3_290, 3_290, 3_177, 3_169, 3_198, 3_187, 3_207)
        val generator = FakeGenerator(
            outputTokenLimit = 8_000,
            knowledgeBatchSize = 4,
            knowledgeOutputTokensPerChapter = 1_850,
            inputCharLimit = 24_000,
        )
        val batches = KnowledgeBatchPlanner.balancedBatches(
            chapters = actualChapterChars.mapIndexed { index, chars ->
                BookChapter(index, "第${index + 1}章", "x".repeat(chars))
            },
            maxChapters = KnowledgeBatchPolicy.sizeFor(generator),
            maxInputChars = KnowledgeBatchPlanner.inputCharBudget(generator),
        )
        assertEquals(listOf(3, 3, 4), batches.map { it.size })
        assertEquals(3, batches.size)
        assertTrue(batches.all { it.size <= 4 })
        assertTrue(batches.all { batch -> batch.sumOf { it.text.length } <= 19_200 })
    }

    @Test
    fun characterLimitCanRequireAnotherBatch() {
        val batches = KnowledgeBatchPlanner.balancedBatches(
            chapters = chapters(10, chars = 700),
            maxChapters = 4,
            maxInputChars = 2_000,
        )
        assertEquals(5, batches.size)
        assertTrue(batches.all { batch -> batch.sumOf { it.text.length } <= 2_000 })
    }

    @Test
    fun configuredInputLimitIsNotDiscountedTwice() {
        assertEquals(1_800, KnowledgeBatchPlanner.inputCharBudget(1_800))
        assertEquals(4_505, KnowledgeBatchPlanner.inputCharBudget(4_505))
    }

    @Test
    fun oneOversizedChapterGetsItsOwnBatchInsteadOfFailingWholeBlock() {
        val batches = KnowledgeBatchPlanner.balancedBatches(
            chapters = listOf(
                BookChapter(0, "短章", "x".repeat(500)),
                BookChapter(1, "长章", "x".repeat(3_000)),
                BookChapter(2, "短章", "x".repeat(500)),
            ),
            maxChapters = 3,
            maxInputChars = 2_000,
        )

        assertEquals(listOf(1, 1, 1), batches.map { it.size })
        assertTrue(batches[1].single().text.length > 2_000)
    }

    @Test
    fun dynamicOutputBudgetGrowsWithChapterCountAndRespectsCap() {
        val generator = FakeGenerator(outputTokenLimit = 3_000)
        val small = KnowledgeBatchPlanner.maxTokensFor(generator, chapters(1), includeBlockSummary = false)
        val large = KnowledgeBatchPlanner.maxTokensFor(generator, chapters(8), includeBlockSummary = true)
        assertEquals(2_100, small)
        assertEquals(3_000, large)
    }

    @Test
    fun modelOutputLimitCapsBatchSizeBeforePolicyWantsMore() {
        val generator = FakeGenerator(
            outputTokenLimit = 3_600,
            knowledgeBatchSize = 8,
            knowledgeOutputTokensPerChapter = 1_500,
        )
        assertEquals(2, KnowledgeBatchPolicy.sizeFor(generator))
        assertEquals(3_600, KnowledgeBatchPlanner.maxTokensFor(generator, chapters(2), includeBlockSummary = false))
    }

    @Test
    fun httpFailuresAreClassifiedForRetry() {
        assertEquals(
            KnowledgeCallFailure.RATE_LIMIT,
            KnowledgeRetryPolicy.classify(AiException("限流", httpCode = 429)),
        )
        assertEquals(
            KnowledgeCallFailure.AUTH,
            KnowledgeRetryPolicy.classify(AiException("Key 无效", httpCode = 401)),
        )
        assertEquals(
            KnowledgeCallFailure.SERVER_ERROR,
            KnowledgeRetryPolicy.classify(AiException("服务异常", httpCode = 503)),
        )
    }

    @Test
    fun retryPolicyDoesNotSplitTransportError() {
        assertEquals(
            KnowledgeFailureAction.RETRY_SAME_BATCH,
            KnowledgeRetryPolicy.action(KnowledgeCallFailure.TRANSPORT, attempt = 1, hasFailedChapters = true),
        )
        assertEquals(
            KnowledgeFailureAction.RETRY_SAME_BATCH,
            KnowledgeRetryPolicy.action(KnowledgeCallFailure.TRANSPORT, attempt = 2, hasFailedChapters = true),
        )
        assertEquals(
            KnowledgeFailureAction.STOP,
            KnowledgeRetryPolicy.action(KnowledgeCallFailure.TRANSPORT, attempt = 3, hasFailedChapters = true),
        )
    }

    @Test
    fun onlySystemFailuresConsumeWholeTaskBudget() {
        assertTrue(KnowledgeRetryPolicy.isSystemic(KnowledgeCallFailure.TIMEOUT))
        assertTrue(KnowledgeRetryPolicy.isSystemic(KnowledgeCallFailure.RATE_LIMIT))
        assertFalse(KnowledgeRetryPolicy.isSystemic(KnowledgeCallFailure.EVIDENCE_MISMATCH))
        assertFalse(KnowledgeRetryPolicy.isSystemic(KnowledgeCallFailure.OUTPUT_TRUNCATED))
    }

    @Test
    fun allFailedBatchRetriesThenSplits() {
        assertEquals(KnowledgeFailureAction.RETRY_SAME_BATCH, KnowledgeRetryPolicy.allFailedAction(1, 4))
        assertEquals(KnowledgeFailureAction.SPLIT_BATCH, KnowledgeRetryPolicy.allFailedAction(2, 4))
        assertEquals(KnowledgeFailureAction.LEGACY_FALLBACK, KnowledgeRetryPolicy.allFailedAction(2, 1))
    }

    private class FakeGenerator(
        override val outputTokenLimit: Int,
        override val inputCharLimit: Int = 12_000,
        override val knowledgeBatchSize: Int = 2,
        override val knowledgeOutputTokensPerChapter: Int = 1_500,
    ) : TextGenerator {
        override val label: String = "fake"
        override val cacheTag: String = "fake"
        override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> =
            flow { emit(AiChunk.Done) }
    }
}
