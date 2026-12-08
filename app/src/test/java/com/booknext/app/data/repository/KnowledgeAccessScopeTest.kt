package com.booknext.app.data.repository

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeAccessScopeTest {
    @Test
    fun guardBlocksFutureChapters() {
        val scope = KnowledgeAccessScope("book", maxVisibleChapterIndex = 99, guardEnabled = true)
        assertTrue(scope.allows(99))
        assertFalse(scope.allows(100))
    }

    @Test
    fun unguardedScopeStillKeepsBookBoundary() {
        val scope = KnowledgeAccessScope("book", maxVisibleChapterIndex = 99, guardEnabled = false)
        assertTrue(scope.allows(500))
    }

    @Test
    fun questionAnswersExcludeLowTrustByDefault() {
        val scope = KnowledgeAccessScope("book", maxVisibleChapterIndex = 30)
        assertFalse(scope.includeLowTrust)
    }
}
