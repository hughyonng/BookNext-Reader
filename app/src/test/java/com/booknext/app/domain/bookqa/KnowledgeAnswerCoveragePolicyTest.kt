package com.booknext.app.domain.bookqa

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeAnswerCoveragePolicyTest {
    @Test
    fun incompleteKnowledgeAlwaysAllowsModelSupplement() {
        val decision = KnowledgeAnswerCoveragePolicy.evaluate(
            doneChapters = 17,
            totalChapters = 54,
            retrievedEvidenceCount = 3,
        )

        assertFalse(decision.knowledgeComplete)
        assertTrue(decision.allowModelSupplement)
    }

    @Test
    fun completeKnowledgeWithEvidenceStaysKnowledgeOnly() {
        val decision = KnowledgeAnswerCoveragePolicy.evaluate(
            doneChapters = 54,
            totalChapters = 54,
            retrievedEvidenceCount = 2,
        )

        assertTrue(decision.knowledgeComplete)
        assertFalse(decision.allowModelSupplement)
    }

    @Test
    fun completeKnowledgeWithoutRetrievedEvidenceAllowsModelSupplement() {
        val decision = KnowledgeAnswerCoveragePolicy.evaluate(
            doneChapters = 54,
            totalChapters = 54,
            retrievedEvidenceCount = 0,
        )

        assertTrue(decision.knowledgeComplete)
        assertTrue(decision.allowModelSupplement)
    }
}
