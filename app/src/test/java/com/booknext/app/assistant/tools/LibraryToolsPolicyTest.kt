package com.booknext.app.assistant.tools

import com.booknext.app.ai.AiSource
import com.booknext.app.ai.BookAiPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryToolsPolicyTest {
    @Test
    fun cloudBookListExcludesLocalOnlyAndDisabledBooks() {
        assertTrue(LibraryTools.isVisibleTo(BookAiPolicy.FOLLOW_GLOBAL, AiSource.CLOUD))
        assertFalse(LibraryTools.isVisibleTo(BookAiPolicy.LOCAL_ONLY, AiSource.CLOUD))
        assertFalse(LibraryTools.isVisibleTo(BookAiPolicy.OFF, AiSource.CLOUD))
    }

    @Test
    fun localModelCanSeeLocalOnlyButNotDisabled() {
        assertTrue(LibraryTools.isVisibleTo(BookAiPolicy.LOCAL_ONLY, AiSource.LOCAL))
        assertFalse(LibraryTools.isVisibleTo(BookAiPolicy.OFF, AiSource.LOCAL))
    }
}
