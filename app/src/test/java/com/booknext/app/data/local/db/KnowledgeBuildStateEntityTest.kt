package com.booknext.app.data.local.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeBuildStateEntityTest {
    @Test
    fun stateSchemaMarksRunningAsRecoverable() {
        val state = KnowledgeBuildStateEntity(
            bookId = "book-1",
            status = KnowledgeBuildStatus.RUNNING,
            currentChapterIndex = 42,
            totalChapters = 100,
        )
        assertEquals("running", state.status)
        assertEquals(42, state.currentChapterIndex)
        assertTrue(KnowledgeBuildStateSchema.CREATE_STATE.contains("book_knowledge_state"))
    }

    @Test
    fun identityUsesOpaqueStableIdAndUniquePosition() {
        val identity = ChapterIdentityEntity(
            bookId = "book-1",
            stableChapterId = "chapter-opaque-id",
            chapterIndex = 7,
            normalizedContentHash = "content-hash",
        )
        assertEquals("chapter-opaque-id", identity.stableChapterId)
        assertTrue(
            KnowledgeBuildStateSchema.CREATE_INDICES.any {
                it.contains("UNIQUE INDEX") && it.contains("bookId`, `chapterIndex")
            },
        )
    }

    @Test
    fun runEventsKeepSinglePrimaryKeyButAllowHistory() {
        val row = KnowledgeRunEventEntity(
            bookId = "book-1",
            eventType = KnowledgeRunEventType.PAUSED,
            pauseReason = KnowledgePauseReason.USER,
            message = "用户暂停",
        )
        assertEquals(0L, row.id)
        assertEquals("user", row.pauseReason)
        assertTrue(KnowledgeBuildStateSchema.CREATE_RUN_EVENTS.contains("AUTOINCREMENT"))
    }
}
