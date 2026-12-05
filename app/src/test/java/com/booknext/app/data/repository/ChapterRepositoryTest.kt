package com.booknext.app.data.repository

import com.booknext.app.ai.BookChapter
import com.booknext.app.data.local.db.ChapterEntity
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

    // ── 2026-12-05 第三轮复核修复新增：异常章节检测（疑似章节合并/切分异常） ──

    private fun entity(index: Int, charCount: Int, title: String = "第${index + 1}章") =
        ChapterEntity(bookId = "book1", chapterIndex = index, title = title, charCount = charCount)

    @Test fun findAbnormalChaptersDetectsOutlierFarAboveMedian() {
        // 真实案例：凡人修仙传 2004~2006 三章分别被合并成 55 万/78 万/11 万字（正常章节约 3000 字）
        val chapters = (0..9).map { entity(it, 3000) } + entity(10, 550_000, "卷十 终章")
        val abnormal = ChapterRepository.findAbnormalChapters(chapters)
        assertEquals(1, abnormal.size)
        assertEquals(10, abnormal[0].chapterIndex)
        assertEquals(550_000, abnormal[0].charCount)
        assertEquals(3000, abnormal[0].medianCharCount)
    }

    @Test fun findAbnormalChaptersRequiresBothAbsoluteAndRelativeThreshold() {
        // 单章 6 万字但全书章节本来就很长（中位数5万）——绝对值过线但没到中位数20倍，不该误报
        val chapters = (0..9).map { entity(it, 50_000) } + entity(10, 60_000)
        assertTrue(ChapterRepository.findAbnormalChapters(chapters).isEmpty())
    }

    @Test fun findAbnormalChaptersSkipsBooksWithTooFewChapters() {
        val chapters = listOf(entity(0, 3000), entity(1, 500_000))
        assertTrue(ChapterRepository.findAbnormalChapters(chapters).isEmpty())
    }
}
