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
