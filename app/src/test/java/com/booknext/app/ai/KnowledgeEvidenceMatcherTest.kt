package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeEvidenceMatcherTest {
    @Test
    fun strictEvidenceRejectsOneCharacterQuote() {
        val source = "林风拜入青云宗。"
        assertFalse(KnowledgeEvidenceMatcher.verifyStrict(source, "林").found)
        assertTrue(KnowledgeEvidenceMatcher.verifyStrict(source, "林风拜入青云宗").found)
    }

    @Test
    fun exactEvidenceKeepsOriginalOffsets() {
        val source = "前文。林风拜入青云宗，成为外门弟子。后文。"
        val match = KnowledgeEvidenceMatcher.verifyStrict(source, "林风拜入青云宗")
        assertTrue(match.found)
        assertEquals("林风拜入青云宗", source.substring(match.start, match.end))
    }

    @Test
    fun nearVerbatimEventEvidenceIsAlignedBackToContiguousSource() {
        val source = "四姑娘听到这里，霍地站起身来，脸色煞白，撇过脸去。她随后走出小屋。"
        val match = KnowledgeEvidenceMatcher.verifyEventEvidence(
            source,
            "四姑娘霍地站起身来，脸色煞白，撇过脸去",
        )
        assertTrue(match.found)
        assertTrue(match.approximate)
        assertEquals("四姑娘听到这里，霍地站起身来，脸色煞白，撇过脸去", match.originalQuote)
    }

    @Test
    fun approximateEventEvidenceRejectsDifferentNarrativeClaim() {
        val source = "林风拜入青云宗，成为外门弟子。"
        val match = KnowledgeEvidenceMatcher.verifyEventEvidence(source, "林风成为宗门掌门")
        assertFalse(match.found)
    }

    @Test
    fun entityNameLocatorUsesNameAndSentence() {
        val source = "前文。林风拜入青云宗，成为外门弟子。后文。"
        val match = KnowledgeEvidenceMatcher.locateName(source, "林风")
        assertTrue(match.found)
        assertTrue(match.originalQuote.contains("林风"))
        assertEquals("林风", source.substring(match.start, match.start + 2))
    }

    @Test
    fun chineseBookTitleQuotesAreIgnoredByNormalization() {
        val source = "他翻开《初等化学》，开始阅读。"
        assertTrue(KnowledgeEvidenceMatcher.verifyStrict(source, "他翻开初等化学开始阅读").found)
    }
}
