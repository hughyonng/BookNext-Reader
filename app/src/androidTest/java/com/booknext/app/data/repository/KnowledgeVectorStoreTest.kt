package com.booknext.app.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KnowledgeVectorStoreTest {
    @Test
    fun indexesFiltersAndDeletesBookVectors() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = KnowledgeVectorStore(context)
        val bookId = "vector-store-test"
        val rows = listOf(
            record("p0", "p0#0", 0, floatArrayOf(1f, 0f, 0f, 0f)),
            record("p0", "p0#1", 0, floatArrayOf(0.99f, 0.01f, 0f, 0f)),
            record("p1", "p1#0", 1, floatArrayOf(0.9f, 0.1f, 0f, 0f)),
            record("p2", "p2#0", 2, floatArrayOf(0f, 1f, 0f, 0f)),
        )
        kotlinx.coroutines.runBlocking {
            store.deleteBook(bookId)
            assertEquals(4, store.indexBook(bookId, rows))
            val hits = store.search(
                bookId = bookId,
                modelId = "test-model",
                dimensions = 4,
                query = floatArrayOf(1f, 0f, 0f, 0f),
                maxVisibleChapterIndex = 1,
                limit = 5,
            )
            assertTrue(hits.isNotEmpty())
            assertTrue(hits.all { it.chapterIndex <= 1 })
            assertEquals(2, hits.size)
            assertEquals(hits.map { it.passageId }.distinct().size, hits.size)
            assertEquals("p0", hits.first().passageId)
            assertTrue(store.isCurrent(bookId, "test-model", 4, setOf("p0", "p1", "p2")))
            assertFalse(store.isCurrent(bookId, "test-model", 4, setOf("p0", "p1")))
            store.deleteBook(bookId)
            assertTrue(
                store.search(
                    bookId = bookId,
                    modelId = "test-model",
                    dimensions = 4,
                    query = floatArrayOf(1f, 0f, 0f, 0f),
                    maxVisibleChapterIndex = 5,
                ).isEmpty(),
            )
        }
    }

    private fun record(passageId: String, vectorId: String, chapter: Int, vector: FloatArray) =
        KnowledgeVectorRecord(
            vectorId = vectorId,
            passageId = passageId,
            stableChapterId = "stable-$chapter",
            chapterIndex = chapter,
            modelId = "test-model",
            dimensions = vector.size,
            contentHash = "hash-$vectorId",
            charStart = 0,
            charEnd = 10,
            tokenCount = 8,
            embedding = vector,
        )
}
