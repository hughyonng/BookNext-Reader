package com.booknext.app.data.repository

import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.KnowledgeCallFailure
import com.booknext.app.ai.KnowledgeChapterExtractionState
import com.booknext.app.ai.KnowledgeChunkExtractor
import com.booknext.app.ai.KnowledgeExtractionCompletion
import com.booknext.app.data.local.db.ChapterIdentityEntity
import com.booknext.app.data.local.db.KnowledgeExtractionAttemptDao
import com.booknext.app.data.local.db.KnowledgeExtractionAttemptEntity
import com.booknext.app.data.local.db.KnowledgeExtractionAttemptMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class KnowledgeExtractionAttemptRecorderTest {
    @Test
    fun recordsPerChapterCompletionAndFinishReason() = runBlocking {
        val dao = FakeAttemptDao()
        val recorder = KnowledgeExtractionAttemptRecorder(dao)
        val chapters = listOf(
            BookChapter(0, "第一章", "第一章原文。"),
            BookChapter(1, "第二章", "第二章原文。"),
        )
        val identities = chapters.associate { chapter ->
            chapter.index to identity(chapter)
        }
        recorder.recordResult(
            bookId = "book-1",
            chapters = chapters,
            identities = identities,
            model = "model-a",
            mode = KnowledgeExtractionAttemptMode.DIRECT,
            passIndex = 0,
            promptVersion = 1,
            schemaVersion = 1,
            startedAt = 100L,
            result = KnowledgeChunkExtractor.Result(
                draft = null,
                failed = true,
                finishReason = "length",
                failureType = KnowledgeCallFailure.OUTPUT_TRUNCATED,
                failedChapterIds = setOf(1),
                chapterStates = mapOf(
                    0 to KnowledgeChapterExtractionState(KnowledgeExtractionCompletion.COMPLETE),
                    1 to KnowledgeChapterExtractionState(KnowledgeExtractionCompletion.PARTIAL),
                ),
            ),
        )

        assertEquals(listOf("COMPLETE", "PARTIAL"), dao.rows.map { it.status })
        assertEquals(listOf("length", "length"), dao.rows.map { it.finishReason })
        assertEquals(listOf("stable-0", "stable-1"), dao.rows.map { it.stableChapterId })
        assertEquals(listOf("OUTPUT_TRUNCATED", "OUTPUT_TRUNCATED"), dao.rows.map { it.errorCode })
        assertEquals("closed_before_truncation", dao.rows.first().validationState)
        assertEquals(2, dao.truncatedCount("book-1"))
        assertEquals(1, dao.countByStatus("book-1", KnowledgeExtractionCompletion.PARTIAL.name))
    }

    private fun identity(chapter: BookChapter) = ChapterIdentityEntity(
        bookId = "book-1",
        stableChapterId = "stable-${chapter.index}",
        chapterIndex = chapter.index,
        title = chapter.title,
        normalizedContentHash = "hash-${chapter.index}",
        normalizedCharCount = chapter.text.length,
        sourceHref = chapter.href,
        charStart = 0,
        charEnd = chapter.text.length.toLong(),
    )

    private class FakeAttemptDao : KnowledgeExtractionAttemptDao {
        val rows = ArrayList<KnowledgeExtractionAttemptEntity>()

        override suspend fun insertAll(rows: List<KnowledgeExtractionAttemptEntity>): List<Long> {
            this.rows += rows
            return rows.indices.map { it.toLong() + 1 }
        }

        override suspend fun recentForBook(bookId: String, limit: Int) =
            rows.filter { it.bookId == bookId }.take(limit)

        override suspend fun forChapter(bookId: String, chapterIndex: Int) =
            rows.filter { it.bookId == bookId && it.chapterIndex == chapterIndex }

        override suspend fun truncatedCount(bookId: String) =
            rows.count { it.bookId == bookId && it.finishReason == "length" }

        override suspend fun countByStatus(bookId: String, status: String) =
            rows.count { it.bookId == bookId && it.status == status }

        override suspend fun clearForBook(bookId: String) {
            rows.removeAll { it.bookId == bookId }
        }
    }
}
