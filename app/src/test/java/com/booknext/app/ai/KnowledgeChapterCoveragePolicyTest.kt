package com.booknext.app.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeChapterCoveragePolicyTest {
    @Test
    fun acceptsAnExactAnchorFromTheEndOfTheSection() {
        val source = "前面很长的内容。".repeat(80) + "许秀云终于决定离开葫芦坝。"
        assertTrue(
            KnowledgeChapterCoveragePolicy.isCoveredToEnd(
                source,
                "许秀云终于决定离开葫芦坝",
            ),
        )
    }

    @Test
    fun rejectsAnAnchorFromTheBeginningOrAChangedQuote() {
        val source = "许秀云终于决定离开葫芦坝。" + "后面还有很长内容。".repeat(80)
        assertFalse(
            KnowledgeChapterCoveragePolicy.isCoveredToEnd(
                source,
                "许秀云终于决定离开葫芦坝",
            ),
        )
        assertFalse(
            KnowledgeChapterCoveragePolicy.isCoveredToEnd(
                "许秀云终于决定离开葫芦坝。",
                "许秀云决定永远离开",
            ),
        )
    }
}
