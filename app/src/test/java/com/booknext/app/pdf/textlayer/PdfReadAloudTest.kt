package com.booknext.app.pdf.textlayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfReadAloudTest {

    private val pages = mapOf(0 to "第一页的字", 1 to "   ", 2 to "第三页", 3 to "第四页内容")
    private fun textOf(i: Int) = pages[i] ?: ""

    @Test fun planJoinsPagesAndSkipsBlank() {
        val p = PdfReadAloud.plan(0, 0, 4) { textOf(it) }!!
        assertEquals("第一页的字\n第三页\n第四页内容", p.text)
        assertEquals(listOf(0, 2, 3), p.pages)
        assertEquals(listOf(0, 6, 10), p.pageStarts)
        assertNull(p.nextPage(4))
    }

    @Test fun planFromOffsetAndLimit() {
        val p = PdfReadAloud.plan(0, 3, 4, maxChars = 2) { textOf(it) }!!
        assertEquals("的字", p.text)
        assertEquals(listOf(0), p.pages)
        assertEquals(3, p.firstOffset)
        assertEquals(1, p.nextPage(4))
    }

    @Test fun planEdgeCases() {
        assertNull(PdfReadAloud.plan(9, 0, 4) { textOf(it) })
        assertNull(PdfReadAloud.plan(-1, 0, 4) { textOf(it) })
        // 全是空页
        assertNull(PdfReadAloud.plan(0, 0, 20) { "" })
        // 偏移超出这一页：从下一页读起
        val p = PdfReadAloud.plan(0, 999, 4) { textOf(it) }!!
        assertEquals(2, p.pages.first())
    }

    @Test fun locateMapsBackToPage() {
        val p = PdfReadAloud.plan(0, 2, 4) { textOf(it) }!! // 「页的字\n第三页\n第四页内容」
        assertEquals(0 to 2, PdfReadAloud.locate(p, 0))
        assertEquals(0 to 4, PdfReadAloud.locate(p, 2))
        assertEquals(2 to 0, PdfReadAloud.locate(p, p.pageStarts[1]))
        assertEquals(3 to 1, PdfReadAloud.locate(p, p.pageStarts[2] + 1))
        assertNull(PdfReadAloud.locate(p, -1))
        assertNull(PdfReadAloud.locate(p, p.text.length + 1))
    }

    @Test fun tags() {
        assertEquals(5, PdfReadAloud.parseTag(PdfReadAloud.tag(5)))
        assertEquals(-1, PdfReadAloud.parseTag(PdfReadAloud.tag(null)))
        assertNull(PdfReadAloud.parseTag("epub|f|1|0|0"))
        assertNull(PdfReadAloud.parseTag(null))
        assertNull(PdfReadAloud.parseTag("pdf|x"))
    }

    @Test fun chapterRangesFromToc() {
        assertEquals(listOf(0..1, 2..4, 5..7), PdfReadAloud.chapterRanges(listOf(2, 5), 8))
        assertEquals(listOf(0..4, 5..7), PdfReadAloud.chapterRanges(listOf(0, 5, 5, 99), 8))
        assertEquals(listOf(0..2, 3..5, 6..6), PdfReadAloud.chapterRanges(emptyList(), 7, chunk = 3))
        assertTrue(PdfReadAloud.chapterRanges(listOf(1), 0).isEmpty())
        assertEquals(1, PdfReadAloud.chapterOf(listOf(0..1, 2..4), 3))
        assertEquals(0, PdfReadAloud.chapterOf(listOf(0..1), 9))
    }

    @Test fun scopeEstimates() {
        val p = PdfReadAloud.plan(2, 0, 10, maxChars = 1) { "一二三四五六七八九十" }!! // 只读第 3 页，10 个字
        val s = PdfReadAloud.scope(p, listOf(0..1, 2..5, 6..9), 10)
        assertNotNull(s)
        assertEquals(40, s!!.chapterChars)
        assertEquals(0, s.startInChapter)
        assertEquals(20, s.charsBeforeChapter)
        assertEquals(100, s.bookChars)
        assertNull(PdfReadAloud.scope(p, emptyList(), 0))
    }
}
