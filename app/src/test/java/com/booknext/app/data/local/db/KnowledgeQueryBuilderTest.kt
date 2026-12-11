package com.booknext.app.data.local.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeQueryBuilderTest {
    @Test
    fun indexTextKeepsRepeatedTermsForBm25() {
        val encoded = KnowledgeQueryBuilder.pretokenizeForIndex("林风林风")
        assertEquals(2, encoded.split(" ").count { it == "林风" })
    }

    @Test
    fun chineseQuestionStopWordsAreActuallyFiltered() {
        assertNull(KnowledgeQueryBuilder.matchQuery("为什么"))
        val query = KnowledgeQueryBuilder.matchQuery("福贵为什么")
        assertEquals("\"福贵\" OR \"贵为\"", query)
    }

    @Test
    fun longQueryDoesNotDropTailTermsAtTwentyFour() {
        val source = (0 until 30).joinToString(" ") { "word$it" }
        val query = KnowledgeQueryBuilder.matchQuery(source)
        assertTrue(query.orEmpty().contains("\"word29\""))
        assertFalse(query.orEmpty().contains("word30"))
    }
}
