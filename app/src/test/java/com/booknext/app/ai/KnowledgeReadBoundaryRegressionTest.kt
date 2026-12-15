package com.booknext.app.ai

import org.junit.Assert.*
import org.junit.Test

class KnowledgeReadBoundaryRegressionTest {
    @Test fun crossingPassageIsClippedAndCitationOffsetStaysStable() {
        val source = "a".repeat(1000)
        val passage = Passage(1, 100, "正文", 280, source.substring(280, 400), 1000)
        val visible = BookCorpus.readOnly(listOf(passage), ReadPos(100, 0.3)).single()
        assertEquals(280, visible.start)
        assertEquals(20, visible.text.length)
        assertEquals(0.28, visible.progression, 0.00001)
        assertFalse(BookCorpus.isRead(passage, ReadPos(100, 0.3)))
        assertTrue(BookCorpus.isRead(passage, ReadPos(100, 0.4)))
    }

    @Test fun retreatingPositionRemovesFutureTextAgain() {
        val passage = Passage(1, 100, "正文", 280, "a".repeat(20) + "未读秘密", 1000)
        assertFalse(BookCorpus.readOnly(listOf(passage), ReadPos(100, 0.3)).single().text.contains("秘密"))
        assertTrue(BookCorpus.readOnly(listOf(passage), ReadPos(100, 0.4)).single().text.contains("秘密"))
        assertEquals(20, BookCorpus.readOnly(listOf(passage), ReadPos(100, 0.3)).single().text.length)
    }

    @Test fun zeroPositionAndNanDoNotExposeCurrentChapter() {
        val passage = Passage(1, 3, "正文", 0, "秘密", 100)
        assertTrue(BookCorpus.readOnly(listOf(passage), ReadPos(3, 0.0)).isEmpty())
        assertTrue(BookCorpus.readOnly(listOf(passage), ReadPos(3, Double.NaN)).isEmpty())
    }
}
