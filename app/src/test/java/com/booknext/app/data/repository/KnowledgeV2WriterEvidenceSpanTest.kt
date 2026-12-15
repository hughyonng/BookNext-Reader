package com.booknext.app.data.repository

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class KnowledgeV2WriterEvidenceSpanTest {
    @Test
    fun reversedProposedSpanIsRejectedWithoutThrowing() {
        val source = "甲".repeat(24_820)

        assertFalse(
            KnowledgeV2Writer.proposedSpanMatches(
                sourceText = source,
                proposedStart = 12_043,
                proposedEnd = 13,
                quote = "原文",
            ),
        )
    }

    @Test
    fun outOfBoundsProposedSpanIsRejectedWithoutThrowing() {
        val source = "甲".repeat(100)

        assertFalse(
            KnowledgeV2Writer.proposedSpanMatches(
                sourceText = source,
                proposedStart = 90,
                proposedEnd = 120,
                quote = source.substring(90),
            ),
        )
    }

    @Test
    fun validSpanMatchesOnlyExactQuote() {
        val source = "第一章开始，主角第一次出场。"

        assertTrue(
            KnowledgeV2Writer.proposedSpanMatches(
                sourceText = source,
                proposedStart = 3,
                proposedEnd = 11,
                quote = "开始，主角第一次",
            ),
        )
        assertFalse(
            KnowledgeV2Writer.proposedSpanMatches(
                sourceText = source,
                proposedStart = 3,
                proposedEnd = 11,
                quote = "不同内容",
            ),
        )
    }

    @Test
    fun arbitraryLongOffsetsNeverThrow() {
        val source = "甲".repeat(24_820)
        val random = Random(12_043L)
        val edges = listOf(
            Long.MIN_VALUE,
            -1L,
            0L,
            13L,
            12_043L,
            source.length.toLong(),
            Int.MAX_VALUE.toLong(),
            Long.MAX_VALUE,
            random.nextLong(),
            random.nextLong(),
        )
        edges.forEach { start ->
            edges.forEach { end ->
                KnowledgeV2Writer.proposedSpanMatches(source, start, end, "原文")
            }
        }
        repeat(2_000) {
            val start = random.nextLong()
            val end = random.nextLong()
            KnowledgeV2Writer.proposedSpanMatches(source, start, end, "原文")
        }
    }

    @Test
    fun missingSourceIsNotVerifiableEvenWithPlausibleOffsets() {
        assertFalse(KnowledgeV2Writer.proposedSpanMatches(null, 0, 2, "原文"))
        assertFalse(KnowledgeV2Writer.proposedSpanMatches("  ", 0, 2, "  "))
    }
}
