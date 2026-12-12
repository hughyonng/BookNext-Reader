package com.booknext.app.ai

import com.booknext.app.data.local.db.EventSourceEntity
import com.booknext.app.data.local.db.KnowledgeEventEntity
import com.booknext.app.data.local.db.KnowledgeEvidenceEntity
import com.booknext.app.data.local.db.KnowledgeEvidenceOffsetBasis
import com.booknext.app.data.local.db.KnowledgeEvidenceOffsetSource
import com.booknext.app.data.repository.KnowledgeAccessScope
import com.booknext.app.data.repository.KnowledgeSearchHit
import com.booknext.app.data.repository.KnowledgeSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

class KnowledgeQaEvidenceEvaluatorTest {
    @Test
    fun evidenceFirstHitMapsToEventConditionAndUniqueLocator() {
        val chapterText = "甲把密信交给乙，这封信后来成为关键证据。"
        val quote = "甲把密信交给乙"
        val start = chapterText.indexOf(quote)
        val case = KnowledgeQaCase(
            id = "evidence-first",
            bookLabel = "测试书",
            category = KnowledgeQaCategory.MULTI_EVIDENCE,
            question = "谁把密信交给乙？",
            conditions = listOf(
                KnowledgeQaCondition(
                    id = "delivery",
                    acceptableSpans = listOf(
                        KnowledgeQaSpan(
                            chapterIndex = 0,
                            anchors = listOf(quote),
                        ),
                    ),
                ),
            ),
            split = KnowledgeQaSplit.BASELINE,
        )
        val evidence = KnowledgeEvidenceEntity(
            evidenceId = "evidence-delivery",
            bookId = "book",
            stableChapterId = "chapter-0",
            chapterIndex = 0,
            formatType = "text",
            locatorType = "chapter_quote",
            locatorData = "chapter-0",
            quoteText = quote,
            normalizedText = quote,
            charStart = start.toLong(),
            charEnd = (start + quote.length).toLong(),
            offsetBasis = KnowledgeEvidenceOffsetBasis.RAW_CHAPTER,
            offsetSource = KnowledgeEvidenceOffsetSource.PERSISTED,
        )
        val event = KnowledgeEventEntity(
            eventId = "event-delivery",
            bookId = "book",
            eventType = "TRANSFER",
            title = "交付密信",
            promptVersion = 1,
            schemaVersion = 1,
        )
        val snapshot = KnowledgeSnapshot(
            scope = KnowledgeAccessScope("book", 0),
            entities = emptyList(),
            aliases = emptyList(),
            mentions = emptyList(),
            evidence = listOf(evidence),
            facts = emptyList(),
            events = listOf(event),
            eventParticipants = emptyList(),
            eventSources = listOf(
                EventSourceEntity(
                    eventId = event.eventId,
                    bookId = "book",
                    evidenceId = evidence.evidenceId,
                    stableChapterId = evidence.stableChapterId,
                    chapterIndex = 0,
                ),
            ),
            suspectedLinks = emptyList(),
            blocks = emptyList(),
            filteredItems = 0,
        )
        val emptyPassages = KnowledgePassageSearchResult(
            hits = emptyList(),
            trace = KnowledgeRetrievalTrace(
                mode = "fts",
                elapsedMs = 0,
                ftsCandidates = 0,
                returned = 0,
                maxVisibleChapterIndex = 0,
            ),
        )
        val evidenceFirstHit = KnowledgeSearchHit(
            kind = "event",
            id = event.eventId,
            startChapter = 0,
            endChapter = 0,
            evidenceId = evidence.evidenceId,
            quote = quote,
            text = "${quote} ${event.title}",
            score = 1.0,
        )

        val result = KnowledgeQaEvidenceEvaluator.evaluate(
            KnowledgeQaEvaluationInput(
                case = case,
                chapters = listOf(BookChapter(0, "第一章", chapterText)),
                snapshot = snapshot,
                knowledgeHits = emptyList(),
                aliasPassageResult = emptyPassages,
                productionPassageResult = emptyPassages,
                subqueryResults = emptyList(),
                evidenceFirstHits = listOf(evidenceFirstHit),
            ),
        )

        assertEquals(1, result.evidenceFirstMatchedConditions)
        assertEquals(1, result.evidenceFirstRank)
        assertEquals(1, result.evidenceFirstCompleteRank)
        assertEquals(1, result.evidenceFirstUniqueRank)
        assertEquals(1, result.withEvidenceFirstMatchedConditions)
        assertEquals(1, result.withEvidenceFirstCompleteRank)
    }
}
