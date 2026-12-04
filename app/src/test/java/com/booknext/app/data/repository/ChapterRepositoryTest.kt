package com.booknext.app.data.repository

import com.booknext.app.ai.BookChapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** B1 新增：把内存章节列表映射成落库行的纯函数，不用起 Room 就能测对不对。 */
class ChapterRepositoryTest {

    @Test
    fun toEntitiesMapsFieldsAndUsesTextLengthAsCharCount() {
        val chapters = listOf(
            BookChapter(0, "第一章", "正文".repeat(10), "chapter0.xhtml"),
            BookChapter(1, "第二章", "正文".repeat(20), "chapter1.xhtml"),
        )
        val rows = ChapterRepository.toEntities("book1", chapters)
        assertEquals(2, rows.size)
        assertEquals("book1", rows[0].bookId)
        assertEquals(0, rows[0].chapterIndex)
        assertEquals("第一章", rows[0].title)
        assertEquals("chapter0.xhtml", rows[0].href)
        assertEquals(20, rows[0].charCount)
        assertEquals(40, rows[1].charCount)
    }

    @Test
    fun toEntitiesHandlesTxtChaptersWithBlankHref() {
        val rows = ChapterRepository.toEntities("book2", listOf(BookChapter(0, "开头", "一些文字")))
        assertEquals("", rows.first().href)
        assertTrue(rows.first().charCount > 0)
    }

    @Test
    fun toEntitiesOnEmptyListReturnsEmpty() {
        assertTrue(ChapterRepository.toEntities("book3", emptyList()).isEmpty())
    }
}
