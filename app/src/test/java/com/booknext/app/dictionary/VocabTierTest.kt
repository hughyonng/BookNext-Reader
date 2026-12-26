package com.booknext.app.dictionary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VocabTierTest {
    @Test
    fun blankTagStringHasNoTiers() {
        assertTrue(VocabTier.fromTags("").isEmpty())
        assertTrue(VocabTier.fromTags("   ").isEmpty())
    }

    @Test
    fun singleTagMapsToSingleTier() {
        assertEquals(setOf(VocabTier.CET4), VocabTier.fromTags("cet4"))
    }

    @Test
    fun multipleTagsAllRecognized() {
        val tiers = VocabTier.fromTags("cet6 ielts tem8 toefl")
        assertEquals(setOf(VocabTier.CET6, VocabTier.IELTS, VocabTier.TEM8, VocabTier.TOEFL), tiers)
    }

    @Test
    fun unknownTagsAreIgnoredWithoutCrashing() {
        val tiers = VocabTier.fromTags("zk gk mysteryTagNotInEnum")
        assertEquals(setOf(VocabTier.ZK, VocabTier.GK), tiers)
    }

    @Test
    fun extraWhitespaceIsTolerated() {
        val tiers = VocabTier.fromTags("  cet4   gre  ")
        assertEquals(setOf(VocabTier.CET4, VocabTier.GRE), tiers)
    }
}
