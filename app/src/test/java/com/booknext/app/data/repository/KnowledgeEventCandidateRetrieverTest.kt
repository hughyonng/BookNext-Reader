package com.booknext.app.data.repository

import com.booknext.app.data.local.db.CanonicalEntityEntity
import com.booknext.app.data.local.db.EventParticipantEntity
import com.booknext.app.data.local.db.EventSourceEntity
import com.booknext.app.data.local.db.KnowledgeEvidenceEntity
import com.booknext.app.data.local.db.KnowledgeEventEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeEventCandidateRetrieverTest {
    @Test
    fun typedCompoundQuestionSelectsEventEvidenceByTypeParticipantAndChapter() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》第50章中，萧峰发生了什么冲突，并谈了什么？",
            depth = 32,
            resultLimit = 8,
            chapterNumberIndex = mapOf(50 to 51),
        )
        val snapshot = snapshot()

        val requests = KnowledgeEventCandidateRetriever.branches(snapshot, plan)

        assertEquals(2, requests.size)
        val conflict = requests.single { it.branch.conditionIndex == 0 }
        val dialogue = requests.single { it.branch.conditionIndex == 1 }
        assertEquals(KnowledgeFtsBranchRole.EVENT, conflict.branch.role)
        assertEquals(51, conflict.branch.fixedChapterIndex)
        assertTrue(conflict.branch.matchExpression.contains("CONFLICT"))
        assertEquals(listOf("ev-conflict"), conflict.evidence.map { it.evidenceId })

        assertEquals(KnowledgeFtsBranchRole.EVENT, dialogue.branch.role)
        assertEquals(51, dialogue.branch.fixedChapterIndex)
        assertTrue(dialogue.branch.matchExpression.contains("DIALOGUE"))
        assertEquals(listOf("ev-dialogue"), dialogue.evidence.map { it.evidenceId })
    }

    private fun snapshot(): KnowledgeSnapshot {
        val evidence = listOf(
            evidence("ev-conflict", 51, 0, 4, "双掌骤发"),
            evidence("ev-dialogue", 51, 10, 14, "答应退兵"),
            evidence("ev-other", 51, 20, 24, "其他人冲突"),
            evidence("ev-late", 52, 0, 4, "后续章节冲突"),
        )
        val events = listOf(
            event("event-conflict", "CONFLICT", "萧峰双掌骤发"),
            event("event-dialogue", "DIALOGUE", "萧峰答应退兵"),
            event("event-other", "CONFLICT", "其他人发生冲突"),
            event("event-late", "CONFLICT", "后续章节冲突"),
        )
        return KnowledgeSnapshot(
            scope = KnowledgeAccessScope("book", maxVisibleChapterIndex = 51),
            entities = listOf(
                entity("person-qiao", "萧峰"),
                entity("person-other", "其他人"),
            ),
            aliases = emptyList(),
            mentions = emptyList(),
            evidence = evidence,
            facts = emptyList(),
            events = events,
            eventParticipants = listOf(
                EventParticipantEntity(eventId = "event-conflict", entityId = "person-qiao"),
                EventParticipantEntity(eventId = "event-dialogue", entityId = "person-qiao"),
                EventParticipantEntity(eventId = "event-other", entityId = "person-other"),
                EventParticipantEntity(eventId = "event-late", entityId = "person-qiao"),
            ),
            eventSources = listOf(
                source("event-conflict", "ev-conflict", 51, 0),
                source("event-dialogue", "ev-dialogue", 51, 0),
                source("event-other", "ev-other", 51, 0),
                source("event-late", "ev-late", 52, 0),
            ),
            suspectedLinks = emptyList(),
            blocks = emptyList(),
            filteredItems = 0,
        )
    }

    private fun entity(id: String, name: String) = CanonicalEntityEntity(
        entityId = id,
        bookId = "book",
        entityType = "PERSON",
        canonicalName = name,
        firstSeenChapterIndex = 1,
        lastSeenChapterIndex = 51,
        firstSeenStableChapterId = "chapter-1",
    )

    private fun evidence(
        id: String,
        chapter: Int,
        start: Long,
        end: Long,
        text: String,
    ) = KnowledgeEvidenceEntity(
        evidenceId = id,
        bookId = "book",
        stableChapterId = "chapter-$chapter",
        chapterIndex = chapter,
        formatType = "CHARACTER_RANGE",
        locatorType = "CHARACTER_RANGE",
        locatorData = "$start:$end",
        quoteText = text,
        normalizedText = text,
        charStart = start,
        charEnd = end,
    )

    private fun event(id: String, type: String, text: String) = KnowledgeEventEntity(
        eventId = id,
        bookId = "book",
        eventType = type,
        title = text,
        description = text,
        promptVersion = 1,
        schemaVersion = 1,
    )

    private fun source(
        eventId: String,
        evidenceId: String,
        chapter: Int,
        sequence: Int,
    ) = EventSourceEntity(
        eventId = eventId,
        bookId = "book",
        evidenceId = evidenceId,
        stableChapterId = "chapter-$chapter",
        chapterIndex = chapter,
        sequence = sequence,
    )
}
