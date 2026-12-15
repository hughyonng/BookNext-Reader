package com.booknext.app.domain.bookqa

import com.booknext.app.data.local.db.ChapterIdentityEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class BackgroundReadingScopeTest {
    private val identities = listOf(
        identity(0, "chapter-1.xhtml"),
        identity(3, "OEBPS/chapter-4.xhtml"),
    )

    @Test
    fun hrefWithoutChapterOffsetUsesPreviousConfirmedBoundary() {
        val max = BackgroundReadingScope.maxVisibleChapterIndex(
            progressJson = """{"href":"OEBPS/chapter-4.xhtml#part-2"}""",
            readingPercent = 0.1f,
            isFinished = false,
            totalChapters = 10,
            identities = identities,
            guardEnabled = true,
        )

        assertEquals(0, max)
    }

    @Test
    fun percentageWithoutIdentityCannotAuthorizeUnreadChapters() {
        val max = BackgroundReadingScope.maxVisibleChapterIndex(
            progressJson = "",
            readingPercent = 0.56f,
            isFinished = false,
            totalChapters = 10,
            identities = emptyList(),
            guardEnabled = true,
        )

        assertEquals(-1, max)
    }

    @Test
    fun noProgressReturnsMinusOneWhenGuardEnabled() {
        val max = BackgroundReadingScope.maxVisibleChapterIndex(
            progressJson = "",
            readingPercent = 0f,
            isFinished = false,
            totalChapters = 10,
            identities = emptyList(),
            guardEnabled = true,
        )

        assertEquals(-1, max)
    }

    @Test
    fun guardOffOrFinishedAllowsWholeBook() {
        assertEquals(
            9,
            BackgroundReadingScope.maxVisibleChapterIndex("", 0f, false, 10, emptyList(), false),
        )
        assertEquals(
            9,
            BackgroundReadingScope.maxVisibleChapterIndex("", 0f, true, 10, emptyList(), true),
        )
    }

    @Test
    fun sparseIndicesUseRealLastIndexAndPartialChapterPosition() {
        assertEquals(3, BackgroundReadingScope.maxVisibleChapterIndex("", 0f, false, 2, identities, false))
        val pos = BackgroundReadingScope.position(
            """{"href":"OEBPS/chapter-4.xhtml","locations":{"progression":0.3}}""", identities)
        assertEquals(3, pos?.chapter)
        assertEquals(0.3, pos!!.progression, 0.00001)
    }

    @Test
    fun repeatedHrefNeverAuthorizesAmbiguousChapter() {
        val repeated = listOf(identity(0, "first"), identity(3, "same"), identity(8, "same"))
        assertEquals(0, BackgroundReadingScope.position(
            """{"href":"same","locations":{"progression":1}}""", repeated)?.chapter)
    }

    private fun identity(index: Int, href: String) = ChapterIdentityEntity(
        bookId = "book-1",
        stableChapterId = "stable-$index",
        chapterIndex = index,
        sourceHref = href,
    )
}
