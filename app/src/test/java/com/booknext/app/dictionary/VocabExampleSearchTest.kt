package com.booknext.app.dictionary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VocabExampleSearchTest {
    @Test
    fun splitSentencesBreaksOnChineseAndEnglishPunctuation() {
        val s = VocabExampleSearch.splitSentences("他走了。她哭了！真的吗？Yes. No! Really?")
        assertEquals(listOf("他走了。", "她哭了！", "真的吗？", "Yes.", "No!", "Really?"), s)
    }

    @Test
    fun splitSentencesKeepsTrailingTextWithoutPunctuation() {
        val s = VocabExampleSearch.splitSentences("第一句。没写完的半句")
        assertEquals(listOf("第一句。", "没写完的半句"), s)
    }

    @Test
    fun findExamplesMatchesEnglishWordBoundaryNotSubstring() {
        val chapters = listOf(1 to "He will abandon the ship. Her abandonment was total.")
        val found = VocabExampleSearch.findExamples(chapters, "abandon")
        assertEquals(1, found.size)
        assertTrue(found[0].sentence.contains("He will abandon"))
    }

    @Test
    fun findExamplesIsCaseInsensitiveForEnglish() {
        val chapters = listOf(0 to "ABANDON ship now.")
        val found = VocabExampleSearch.findExamples(chapters, "abandon")
        assertEquals(1, found.size)
    }

    @Test
    fun findExamplesMatchesChineseSubstring() {
        val chapters = listOf(2 to "他推开了门。门外站着一个人。")
        val found = VocabExampleSearch.findExamples(chapters, "门")
        assertEquals(2, found.size)
    }

    @Test
    fun findExamplesRespectsMaxAndExcludesGivenSentence() {
        val chapters = listOf(0 to "abandon one. abandon two. abandon three.")
        val found = VocabExampleSearch.findExamples(chapters, "abandon", max = 2, excludeSentence = "abandon one.")
        assertEquals(2, found.size)
        assertTrue(found.none { it.sentence == "abandon one." })
    }

    @Test
    fun findExamplesReturnsEmptyForBlankWord() {
        assertTrue(VocabExampleSearch.findExamples(listOf(0 to "something here."), "   ").isEmpty())
    }
}
