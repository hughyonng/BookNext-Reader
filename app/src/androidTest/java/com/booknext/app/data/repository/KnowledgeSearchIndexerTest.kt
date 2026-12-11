package com.booknext.app.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.booknext.app.data.local.db.KnowledgeEventEntity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KnowledgeSearchIndexerTest {
    @Test
    fun deletingOneBookRemovesOnlyItsDocuments() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val indexer = KnowledgeSearchIndexer(context)
        val firstBook = "indexer-delete-a"
        val secondBook = "indexer-delete-b"
        val firstEvent = event(firstBook, "书甲青云宗事件", "青云宗")
        val secondEvent = event(secondBook, "书乙青云宗线索", "青云宗")

        kotlinx.coroutines.runBlocking {
            indexer.deleteBook(firstBook)
            indexer.deleteBook(secondBook)
            indexer.replaceEvents(
                listOf(firstEvent, secondEvent),
                mapOf(firstEvent.eventId to 1, secondEvent.eventId to 1),
            )
        }

        val before = kotlinx.coroutines.runBlocking {
            indexer.searchIds(firstBook, 10, "青云宗", 10) to
                indexer.searchIds(secondBook, 10, "青云宗", 10)
        }
        assertTrue(before.first.contains(firstEvent.eventId))
        assertTrue(before.second.contains(secondEvent.eventId))

        kotlinx.coroutines.runBlocking { indexer.deleteBook(firstBook) }

        val after = kotlinx.coroutines.runBlocking {
            indexer.searchIds(firstBook, 10, "青云宗", 10) to
                indexer.searchIds(secondBook, 10, "青云宗", 10)
        }
        assertTrue(after.first.isEmpty())
        assertTrue(after.second.contains(secondEvent.eventId))

        kotlinx.coroutines.runBlocking { indexer.deleteBook(secondBook) }
    }

    @Test
    fun snapshotRepairDetectsSameCountWithDifferentDocumentIds() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val indexer = KnowledgeSearchIndexer(context)
        val bookId = "indexer-stale-id"
        val oldEvent = event(bookId, "青云宗旧事件", "青云宗")
        val newEvent = event(bookId, "灵鹫宫新事件", "灵鹫宫").copy(
            eventId = "$bookId-new-event",
        )
        val snapshot = KnowledgeSnapshot(
            scope = KnowledgeAccessScope(bookId, maxVisibleChapterIndex = 10),
            entities = emptyList(),
            aliases = emptyList(),
            mentions = emptyList(),
            evidence = emptyList(),
            facts = emptyList(),
            events = listOf(newEvent),
            eventParticipants = emptyList(),
            eventSources = emptyList(),
            suspectedLinks = emptyList(),
            blocks = emptyList(),
            filteredItems = 0,
        )

        kotlinx.coroutines.runBlocking {
            indexer.deleteBook(bookId)
            indexer.replaceEvents(listOf(oldEvent), mapOf(oldEvent.eventId to 0))
            indexer.ensureSnapshotIndexed(snapshot)
        }

        val results = kotlinx.coroutines.runBlocking {
            indexer.searchIds(bookId, 10, "青云宗", 10) to
                indexer.searchIds(bookId, 10, "灵鹫宫", 10)
        }
        assertTrue(results.first.isEmpty())
        assertTrue(results.second.contains(newEvent.eventId))

        kotlinx.coroutines.runBlocking { indexer.deleteBook(bookId) }
    }

    @Test
    fun snapshotRepairDetectsContentChangesWithTheSameDocumentId() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val indexer = KnowledgeSearchIndexer(context)
        val bookId = "indexer-content-change"
        val event = event(bookId, "青云宗旧标题", "青云宗")
        val corrected = event.copy(
            title = "灵鹫宫新标题",
            description = "灵鹫宫",
        )
        val snapshot = KnowledgeSnapshot(
            scope = KnowledgeAccessScope(bookId, maxVisibleChapterIndex = 10),
            entities = emptyList(),
            aliases = emptyList(),
            mentions = emptyList(),
            evidence = emptyList(),
            facts = emptyList(),
            events = listOf(corrected),
            eventParticipants = emptyList(),
            eventSources = emptyList(),
            suspectedLinks = emptyList(),
            blocks = emptyList(),
            filteredItems = 0,
        )

        kotlinx.coroutines.runBlocking {
            indexer.deleteBook(bookId)
            indexer.replaceEvents(listOf(event), mapOf(event.eventId to 0))
            indexer.ensureSnapshotIndexed(snapshot)
        }

        val results = kotlinx.coroutines.runBlocking {
            indexer.searchIds(bookId, 10, "青云宗", 10) to
                indexer.searchIds(bookId, 10, "灵鹫宫", 10)
        }
        assertTrue(results.first.isEmpty())
        assertTrue(results.second.contains(event.eventId))

        kotlinx.coroutines.runBlocking { indexer.deleteBook(bookId) }
    }

    private fun event(bookId: String, title: String, body: String): KnowledgeEventEntity =
        KnowledgeEventEntity(
            eventId = "$bookId-event",
            bookId = bookId,
            eventType = "ACTION",
            title = title,
            description = body,
            promptVersion = 1,
            schemaVersion = 1,
        )
}
