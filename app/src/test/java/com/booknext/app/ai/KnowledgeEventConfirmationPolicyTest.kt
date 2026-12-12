package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeEventConfirmationPolicyTest {
    @Test
    fun noneConfirmationReleasesPartialChapter() {
        val result = KnowledgeChunkExtractor.Result(
            draft = KnowledgeChunkDraft(
                blockSummary = null,
                chapters = listOf(
                    KnowledgeChapterDraft(
                        chapterIndex = 0,
                        summary = "环境说明",
                        summaryEvidence = "",
                        events = emptyList(),
                        characters = emptyList(),
                        places = emptyList(),
                        factions = emptyList(),
                        items = emptyList(),
                    ),
                ),
                issues = listOf("章节 0 未输出 EVENT 或 NO_EVENTS"),
            ),
            failed = true,
            errorMessage = "章节 0 未输出 EVENT 或 NO_EVENTS",
            resultCategory = "parse_error",
            failureType = KnowledgeCallFailure.PARSE_ERROR,
            failedChapterIds = setOf(0),
            chapterStates = mapOf(
                0 to KnowledgeChapterExtractionState(KnowledgeExtractionCompletion.PARTIAL),
            ),
            eventStates = mapOf(0 to KnowledgeExtractionCompletion.PARTIAL),
        )
        val resolved = KnowledgeEventConfirmationPolicy.applyNoEvents(result, 0)
        assertFalse(resolved.failed)
        assertTrue(resolved.failedChapterIds.isEmpty())
        assertEquals(KnowledgeExtractionCompletion.EMPTY_CONFIRMED, resolved.eventStates[0])
        assertEquals(KnowledgeExtractionCompletion.COMPLETE, resolved.chapterStates[0]?.status)
        assertEquals(setOf(0), resolved.completeChapterIds)
    }

    @Test
    fun sentenceFallbackEventsReleasePartialChapter() {
        val result = KnowledgeChunkExtractor.Result(
            draft = KnowledgeChunkDraft(
                blockSummary = null,
                chapters = listOf(
                    KnowledgeChapterDraft(
                        chapterIndex = 0,
                        summary = "摘要",
                        summaryEvidence = "",
                        events = emptyList(),
                        characters = emptyList(),
                        places = emptyList(),
                        factions = emptyList(),
                        items = emptyList(),
                    ),
                ),
            ),
            failed = true,
            failedChapterIds = setOf(0),
            eventStates = mapOf(0 to KnowledgeExtractionCompletion.PARTIAL),
            chapterStates = mapOf(
                0 to KnowledgeChapterExtractionState(KnowledgeExtractionCompletion.PARTIAL),
            ),
        )
        val event = KnowledgeEvidenceCandidate(quote = "乙走进来。", text = "乙走进来")
        val resolved = KnowledgeEventConfirmationPolicy.applyEvents(result, 0, listOf(event))
        assertFalse(resolved.failed)
        assertEquals(KnowledgeExtractionCompletion.COMPLETE, resolved.eventStates[0])
        assertEquals("乙走进来。", resolved.draft?.chapters?.single()?.events?.single()?.quote)
    }
}
