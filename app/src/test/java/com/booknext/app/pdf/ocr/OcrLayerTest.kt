package com.booknext.app.pdf.ocr

import com.booknext.app.pdf.reflow.RawPage
import com.booknext.app.pdf.textlayer.PageText
import com.booknext.app.pdf.textlayer.TextSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrLayerTest {

    private fun el(text: String, l: Int, t: Int, r: Int, b: Int) = OcrLayer.Element(text, l, t, r, b)

    @Test fun splitCharsByCodePoint() {
        assertEquals(listOf("中", "文", "a", "b"), OcrLayer.splitChars("中文ab"))
        assertEquals(listOf("A", "\uD83D\uDE00", "B"), OcrLayer.splitChars("A\uD83D\uDE00 B"))
        assertTrue(OcrLayer.splitChars("   ").isEmpty())
    }

    @Test fun fromLinesSplitsBoxesAndScalesToPage() {
        // 图片 1200×1600，页面 600×800 点：坐标缩一半
        val lines = listOf(OcrLayer.Line(listOf(el("你好", 100, 200, 300, 260), el("世界", 300, 200, 500, 260))))
        val pt = OcrLayer.fromLines(3, lines, 1200, 1600, 600f, 800f)
        assertEquals("你好世界", pt.text)
        assertEquals(TextSource.OCR, pt.source)
        assertEquals(3, pt.page)
        assertEquals(4, pt.glyphs.size)
        // 第一个字：图片 x 100～200 → 页面 50～100 点 → 归一化 50/600
        assertEquals(50f / 600f, pt.glyphs[0].x0, 1e-4f)
        assertEquals(100f / 600f, pt.glyphs[0].x1, 1e-4f)
        assertEquals(100f / 800f, pt.glyphs[0].y0, 1e-4f)
    }

    @Test fun fromLinesSpacesBetweenEnglishWords() {
        val lines = listOf(OcrLayer.Line(listOf(el("Hello", 100, 200, 350, 250), el("world", 400, 200, 650, 250))))
        val pt = OcrLayer.fromLines(0, lines, 1000, 1000, 500f, 500f)
        assertEquals("Hello world", pt.text)
    }

    @Test fun fromLinesSkipsBadBoxesAndBadSizes() {
        val lines = listOf(OcrLayer.Line(listOf(el("坏", 100, 100, 100, 150), el("好", 200, 100, 250, 150))))
        assertEquals("好", OcrLayer.fromLines(0, lines, 1000, 1000, 500f, 500f).text)
        assertTrue(OcrLayer.fromLines(0, lines, 0, 1000, 500f, 500f).isEmpty)
        assertTrue(OcrLayer.fromLines(0, emptyList(), 1000, 1000, 500f, 500f).isEmpty)
    }

    @Test fun encodeDecodeRoundTrip() {
        val lines = listOf(
            OcrLayer.Line(listOf(el("第一行", 100, 100, 400, 150))),
            OcrLayer.Line(listOf(el("第二行", 100, 200, 400, 250))),
        )
        val pt = OcrLayer.fromLines(7, lines, 1000, 1000, 500f, 500f)
        val back = OcrLayer.decode(OcrLayer.encode(pt))!!
        assertEquals(pt.text, back.text)
        assertEquals(7, back.page)
        assertEquals(TextSource.OCR, back.source)
        assertEquals(pt.glyphs.size, back.glyphs.size)
        for (i in pt.glyphs.indices) {
            assertEquals(pt.glyphs[i].start, back.glyphs[i].start)
            assertEquals(pt.glyphs[i].x0, back.glyphs[i].x0, 1e-4f)
            assertEquals(pt.glyphs[i].y1, back.glyphs[i].y1, 1e-4f)
        }
    }

    @Test fun decodeRejectsBadData() {
        assertNull(OcrLayer.decode(null))
        assertNull(OcrLayer.decode(""))
        assertNull(OcrLayer.decode("不是 JSON"))
        assertNull(OcrLayer.decode("""{"v":99,"page":1,"text":"a","g":[]}"""))
        assertNull(OcrLayer.decode("""{"v":1,"page":1,"text":"a","g":[0,1,0.1]}"""))
        // 字的位置超出文字长度
        assertNull(OcrLayer.decode("""{"v":1,"page":1,"text":"a","g":[0,5,0.1,0.1,0.2,0.2]}"""))
        // 空页也能存、也能读回来（识别过但没有字）
        val empty = OcrLayer.decode(OcrLayer.encode(PageText(2, "", emptyList(), TextSource.OCR)))!!
        assertTrue(empty.isEmpty)
    }

    @Test fun toRawPageForReflow() {
        val lines = listOf(
            OcrLayer.Line(listOf(el("扫描版的一行字", 100, 100, 800, 150))),
            OcrLayer.Line(listOf(el("第二行", 100, 200, 400, 250))),
        )
        val pt = OcrLayer.fromLines(0, lines, 1000, 1000, 500f, 500f)
        val base = RawPage(0, 500f, 500f, emptyList(), emptyList(), verticalChars = 3)
        val raw = OcrLayer.toRawPage(pt, base)
        assertEquals(2, raw.lines.size)
        assertEquals("扫描版的一行字", raw.lines[0].text)
        assertEquals(50f, raw.lines[0].x0, 0.01f)
        assertEquals(400f, raw.lines[0].x1, 0.01f)
        assertEquals(25f, raw.lines[0].size, 0.01f)
        assertEquals(0, raw.verticalChars)
        assertTrue(OcrLayer.toRawPage(null, base).lines.isEmpty())
    }
}
