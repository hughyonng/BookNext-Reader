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
        assertEquals("\"福贵\"", query)
    }

    @Test
    fun questionAndMetaWordsDoNotCreateCrossBoundaryBigrams() {
        assertEquals(
            "\"白嘉\" OR \"嘉轩\" OR \"离开\"",
            KnowledgeQueryBuilder.matchQuery("白嘉轩为何离开？"),
        )
        assertEquals("\"鹿三\"", KnowledgeQueryBuilder.matchQuery("书中这段关于鹿三的内容"))
    }

    @Test
    fun longQueryDoesNotDropTailTermsAtTwentyFour() {
        val source = (0 until 30).joinToString(" ") { "word$it" }
        val query = KnowledgeQueryBuilder.matchQuery(source)
        assertTrue(query.orEmpty().contains("\"word29\""))
        assertFalse(query.orEmpty().contains("word30"))
    }
}
