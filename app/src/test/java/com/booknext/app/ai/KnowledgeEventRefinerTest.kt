package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeEventRefinerTest {
    private val source = "许茂把密信交给许秀云。颜少春来到村里。郑百如打了许秀云。"
    private val candidates = listOf(
        KnowledgeEvidenceCandidate("许茂把密信交给许秀云", "许茂把密信交给许秀云"),
        KnowledgeEvidenceCandidate("颜少春来到村里", "颜少春来到村里"),
        KnowledgeEvidenceCandidate("郑百如打了许秀云", "郑百如打了许秀云"),
    )

    @Test
    fun selectsAndMergesOnlyCandidateBackedNarrativeEvents() {
        val raw = """
            <EVENT_LIST>
              <EVENT candidate_ids="1" evidence="许茂把密信交给许秀云"
                     participants="许茂|许秀云" actor="许茂" patient="许秀云"
                     event_type="state_change" importance="high">密信由许茂转交给许秀云</EVENT>
            </EVENT_LIST>
        """.trimIndent()
        val result = KnowledgeEventRefiner.parse(raw, source, candidates)
        assertFalse(result.failed)
        assertEquals(1, result.events.size)
        assertEquals("许茂把密信交给许秀云", result.events.single().quote)
        assertEquals("state_change", result.events.single().eventType)
        assertEquals(listOf("许茂", "许秀云"), result.events.single().participants)
    }

    @Test
    fun rejectsEvidenceThatWasNotInTheCandidateSet() {
        val raw = """
            <EVENT_LIST>
              <EVENT evidence="许茂偷偷烧掉密信" participants="许茂">许茂烧掉密信</EVENT>
            </EVENT_LIST>
        """.trimIndent()
        val result = KnowledgeEventRefiner.parse(raw, source, candidates)
        assertTrue(result.failed)
        assertEquals(KnowledgeCallFailure.PARSE_ERROR, result.failureType)
    }

    @Test
    fun allowsTransitionChaptersToConfirmZeroEvents() {
        val result = KnowledgeEventRefiner.parse("<NO_EVENTS/>", source, candidates)
        assertFalse(result.failed)
        assertTrue(result.confirmedEmpty)
        assertTrue(result.events.isEmpty())
    }
}
