package com.booknext.app.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.booknext.app.ai.BookChapter
import com.booknext.app.data.local.db.ChapterIdentityEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KnowledgePassageStoreTest {
    @Test
    fun indexesSearchesScopesRebuildsAndDeletes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = KnowledgePassageStore(context)
        val bookId = "passage-store-test"
        val chapters = listOf(
            BookChapter(0, "第一章", "郑百如在村里调查工作组。".repeat(120), "c0.xhtml"),
            BookChapter(1, "第二章", "许茂和四姑娘讨论女儿们的婚事。".repeat(120), "c1.xhtml"),
            BookChapter(2, "第三章", "颜少春再次来到许茂家。".repeat(120), "c2.xhtml"),
        )
        val identities = chapters.map { chapter ->
            ChapterIdentityEntity(
                bookId = bookId,
                stableChapterId = "stable-${chapter.index}",
                chapterIndex = chapter.index,
                title = chapter.title,
                normalizedContentHash = "hash-${chapter.index}",
                normalizedCharCount = chapter.text.length,
                sourceHref = chapter.href,
                charStart = 0,
                charEnd = chapter.text.length.toLong(),
            )
        }
        val count = kotlinx.coroutines.runBlocking {
            store.deleteBook(bookId)
            store.indexBook(bookId, chapters, identities)
        }
        assertTrue(count > 0)
        val scoped = kotlinx.coroutines.runBlocking {
            store.search(bookId, "四姑娘 婚事", maxVisibleChapterIndex = 1, limit = 5)
        }
        assertTrue(scoped.isNotEmpty())
        assertTrue(scoped.all { it.chapterIndex <= 1 })

        val futureOnly = kotlinx.coroutines.runBlocking {
            store.search(bookId, "颜少春", maxVisibleChapterIndex = 1, limit = 5)
        }
        assertTrue(futureOnly.isEmpty())

        val rebuilt = kotlinx.coroutines.runBlocking {
            store.indexBook(bookId, chapters, identities)
        }
        assertEquals(0, rebuilt)

        val decoyBookId = "passage-store-decoy"
        val decoyChapters = listOf(
            BookChapter(10, "第十章", "四姑娘在另一本书里讨论婚事。".repeat(120), "c10.xhtml"),
        )
        val decoyIdentities = decoyChapters.map { chapter ->
            ChapterIdentityEntity(
                bookId = decoyBookId,
                stableChapterId = "decoy-stable-${chapter.index}",
                chapterIndex = chapter.index,
                title = chapter.title,
                normalizedContentHash = "decoy-hash-${chapter.index}",
                normalizedCharCount = chapter.text.length,
                sourceHref = chapter.href,
                charStart = 0,
                charEnd = chapter.text.length.toLong(),
            )
        }
        val deleted = kotlinx.coroutines.runBlocking {
            store.deleteBook(decoyBookId)
            store.indexBook(decoyBookId, decoyChapters, decoyIdentities)
            store.deleteBook(bookId)
            store.search(bookId, "四姑娘", maxVisibleChapterIndex = 10, limit = 5)
        }
        assertTrue(deleted.isEmpty())
        val decoy = kotlinx.coroutines.runBlocking {
            store.search(decoyBookId, "四姑娘", maxVisibleChapterIndex = 10, limit = 5)
        }
        assertTrue(decoy.isNotEmpty())
        kotlinx.coroutines.runBlocking { store.deleteBook(decoyBookId) }
    }
}
