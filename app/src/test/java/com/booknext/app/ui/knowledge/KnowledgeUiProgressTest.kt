package com.booknext.app.ui.knowledge

import org.junit.Assert.assertEquals
import org.junit.Test

class KnowledgeUiProgressTest {
    @Test
    fun persistedBodyTotalWinsOverRawChapterRows() {
        assertEquals(51, knowledgeBodyChapterTotal(51, 54))
        assertEquals(20, knowledgeBodyChapterTotal(20, 22))
    }

    @Test
    fun rawCountIsOnlyFallbackBeforeBodyTotalExists() {
        assertEquals(12, knowledgeBodyChapterTotal(null, 12))
        assertEquals(12, knowledgeBodyChapterTotal(0, 12))
    }
}
