package com.booknext.app.data.repository

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyKnowledgeBackfillPolicyTest {
    @Test
    fun onlyUncoveredChaptersAreEligibleForLegacyBackfill() {
        val covered = setOf(1, 2, 5)
        assertFalse(legacyChapterAllowed(1, covered))
        assertFalse(legacyChapterAllowed(2, covered))
        assertFalse(legacyChapterAllowed(5, covered))
        assertTrue(legacyChapterAllowed(0, covered))
        assertTrue(legacyChapterAllowed(3, covered))
    }
}
