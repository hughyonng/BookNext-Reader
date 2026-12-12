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
    fun fixedQuestionSetMeetsHitAt10AndMrrBaseline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = KnowledgePassageStore(context)
        val bookId = "passage-quality-test"
        val chapters = listOf(
            BookChapter(0, "第一章", "郑百如带领工作组在村里调查土地和粮食。".repeat(80), "c0.xhtml"),
            BookChapter(1, "第二章", "许茂和四姑娘争论女儿婚事，许贞拒绝包办。".repeat(80), "c1.xhtml"),
            BookChapter(2, "第三章", "颜少春来到许家，带来工作组的新通知。".repeat(80), "c2.xhtml"),
        )
        val identities = chapters.map { chapter ->
            ChapterIdentityEntity(
                bookId = bookId,
                stableChapterId = "quality-stable-${chapter.index}",
                chapterIndex = chapter.index,
                title = chapter.title,
                normalizedContentHash = "quality-hash-${chapter.index}",
                normalizedCharCount = chapter.text.length,
                sourceHref = chapter.href,
                charStart = 0,
                charEnd = chapter.text.length.toLong(),
            )
        }
        val questions = listOf(
            "工作组调查粮食" to 0,
            "四姑娘婚事包办" to 1,
            "颜少春新通知" to 2,
        )
        val ranks = kotlinx.coroutines.runBlocking {
            store.deleteBook(bookId)
            store.indexBook(bookId, chapters, identities)
            questions.map { (question, expectedChapter) ->
                val hits = store.search(bookId, question, maxVisibleChapterIndex = 10, limit = 10)
                hits.indexOfFirst { it.chapterIndex == expectedChapter } + 1
            }
        }
        assertTrue(ranks.all { it in 1..10 })
        val meanReciprocalRank = ranks.sumOf { rank -> 1.0 / rank } / ranks.size
        assertTrue(meanReciprocalRank >= 0.5)
        kotlinx.coroutines.runBlocking { store.deleteBook(bookId) }
    }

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

        val revisedChapters = chapters.toMutableList()
        revisedChapters[1] = revisedChapters[1].copy(
            text = "新词甲乙丙丁，许茂和四姑娘讨论新版本。".repeat(120),
        )
        val revisedIdentities = identities.map { identity ->
            if (identity.chapterIndex == 1) {
                identity.copy(normalizedContentHash = "hash-1-revised")
            } else {
                identity
            }
        }
        val changedCount = kotlinx.coroutines.runBlocking {
            store.indexBook(bookId, revisedChapters, revisedIdentities)
        }
        assertTrue(changedCount > 0)
        val oldWord = kotlinx.coroutines.runBlocking {
            store.search(bookId, "婚事", maxVisibleChapterIndex = 2, limit = 5)
        }
        assertTrue(oldWord.isEmpty())
        val newWord = kotlinx.coroutines.runBlocking {
            store.search(bookId, "新词", maxVisibleChapterIndex = 2, limit = 5)
        }
        assertTrue(newWord.isNotEmpty())
        assertTrue(newWord.all { it.chapterIndex == 1 })

        val shortenedChapters = revisedChapters.dropLast(1)
        val shortenedIdentities = revisedIdentities.filter { it.chapterIndex <= 1 }
        kotlinx.coroutines.runBlocking {
            store.indexBook(bookId, shortenedChapters, shortenedIdentities)
        }
        val removedChapter = kotlinx.coroutines.runBlocking {
            store.search(bookId, "颜少春", maxVisibleChapterIndex = 10, limit = 5)
        }
        assertTrue(removedChapter.isEmpty())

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
