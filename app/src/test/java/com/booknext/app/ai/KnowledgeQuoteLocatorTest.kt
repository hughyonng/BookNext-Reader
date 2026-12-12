package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeQuoteLocatorTest {
    @Test
    fun locatesUniqueQuote() {
        val result = KnowledgeQuoteLocator.locate(
            text = "第一句。第二句包含关键证据。第三句。",
            quote = "关键证据",
        )

        assertEquals(KnowledgeQuoteLocationStatus.UNIQUE, result.status)
        assertEquals(listOf(KnowledgeTextRange(9, 13)), result.occurrences)
    }

    @Test
    fun reportsRepeatedQuoteAsAmbiguous() {
        val result = KnowledgeQuoteLocator.locate(
            text = "他点了点头。过了一会，他点了点头。",
            quote = "他点了点头",
        )

        assertEquals(KnowledgeQuoteLocationStatus.AMBIGUOUS, result.status)
        assertEquals(2, result.occurrences.size)
    }

    @Test
    fun includesOverlappingOccurrences() {
        val result = KnowledgeQuoteLocator.locate(
            text = "aaaa",
            quote = "aaa",
        )

        assertEquals(KnowledgeQuoteLocationStatus.AMBIGUOUS, result.status)
        assertEquals(
            listOf(
                KnowledgeTextRange(0, 3),
                KnowledgeTextRange(1, 4),
            ),
            result.occurrences,
        )
    }

    @Test
    fun reportsMissingQuote() {
        assertEquals(
            KnowledgeQuoteLocationStatus.MISSING,
            KnowledgeQuoteLocator.locate("原文", "不存在").status,
        )
        assertEquals(
            KnowledgeQuoteLocationStatus.MISSING,
            KnowledgeQuoteLocator.locate("", "原文").status,
        )
        assertEquals(
            KnowledgeQuoteLocationStatus.MISSING,
            KnowledgeQuoteLocator.locate("原文", "").status,
        )
    }

    @Test
    fun computesOverlapAndDistance() {
        val left = KnowledgeTextRange(10, 30)
        val overlapping = KnowledgeTextRange(20, 40)
        val nearby = KnowledgeTextRange(35, 50)
        val far = KnowledgeTextRange(50, 60)

        assertEquals(10, KnowledgeQuoteLocator.overlapLength(left, overlapping))
        assertEquals(0, KnowledgeQuoteLocator.overlapLength(left, nearby))
        assertEquals(0, KnowledgeQuoteLocator.distance(left, overlapping))
        assertEquals(5, KnowledgeQuoteLocator.distance(left, nearby))
        assertEquals(20, KnowledgeQuoteLocator.distance(left, far))

        assertTrue(KnowledgeQuoteLocator.overlapLength(left, overlapping) > 0)
        assertFalse(KnowledgeQuoteLocator.distance(left, nearby) <= 3)
    }
}
