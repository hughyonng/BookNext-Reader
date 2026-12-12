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
    fun exactLocatorHrefUsesSavedChapterIdentity() {
        val max = BackgroundReadingScope.maxVisibleChapterIndex(
            progressJson = """{"href":"OEBPS/chapter-4.xhtml#part-2"}""",
            readingPercent = 0.1f,
            isFinished = false,
            totalChapters = 10,
            identities = identities,
            guardEnabled = true,
        )

        assertEquals(3, max)
    }

    @Test
    fun readingPercentIsConservativeFallback() {
        val max = BackgroundReadingScope.maxVisibleChapterIndex(
            progressJson = "",
            readingPercent = 0.56f,
            isFinished = false,
            totalChapters = 10,
            identities = emptyList(),
            guardEnabled = true,
        )

        assertEquals(5, max)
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

    private fun identity(index: Int, href: String) = ChapterIdentityEntity(
        bookId = "book-1",
        stableChapterId = "stable-$index",
        chapterIndex = index,
        sourceHref = href,
    )
}
