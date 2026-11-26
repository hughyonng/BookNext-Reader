package com.booknext.app.pdf.textlayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextLayerTest {

    private val pw = 600f
    private val ph = 800f

    /** 造一行字：每个字宽 [w] 点、高 [h] 点，从 x0 开始；空格不出字，只往右挪一格 */
    private fun rawLine(text: String, y: Float, x0: Float = 50f, w: Float = 10f, h: Float = 12f): List<RawGlyph> {
        val out = ArrayList<RawGlyph>()
        var x = x0
        for (c in text) {
            if (c != ' ') out += RawGlyph(c.toString(), x, y, x + w, y + h, h)
            x += w
        }
        return out
    }

    private fun page(vararg lines: List<RawGlyph>): PageText = PageTextBuilder.build(0, lines.flatMap { it }, pw, ph)

    // ── 建文字层 ──

    @Test fun buildSplitsRowsWithNewline() {
        val pt = page(rawLine("你好世界", 100f), rawLine("第二行", 120f))
        assertEquals("你好世界\n第二行", pt.text)
        assertEquals(7, pt.glyphs.size)
        assertEquals(50f / pw, pt.glyphs[0].x0, 1e-5f)
        assertEquals(100f / ph, pt.glyphs[0].y0, 1e-5f)
        assertEquals(2, pt.lineRanges.size)
        assertEquals(1, pt.lineOf(5))
    }

    @Test fun buildAddsSpaceBetweenLatinWords() {
        val pt = page(rawLine("hello world", 100f))
        assertEquals("hello world", pt.text)
        assertEquals(10, pt.glyphs.size)
        // 补的空格没有位置：第 6 个字（w）从文字位置 6 开始
        assertEquals(6, pt.glyphs[5].start)
    }

    @Test fun buildKeepsSlightlyWobblyBaselineOnOneRow() {
        val a = rawLine("甲乙", 100f)
        val b = rawLine("丙丁", 101.5f, x0 = 70f)
        val pt = PageTextBuilder.build(0, a + b, pw, ph)
        assertEquals("甲乙丙丁", pt.text)
    }

    @Test fun buildEmptyAndInvalid() {
        assertTrue(PageTextBuilder.build(0, emptyList(), pw, ph).isEmpty)
        assertTrue(PageTextBuilder.build(0, rawLine("字", 10f), 0f, ph).isEmpty)
        // 只有空白的字不算
        assertTrue(PageTextBuilder.build(0, listOf(RawGlyph(" ", 0f, 0f, 5f, 5f)), pw, ph).isEmpty)
    }

    // ── 点中哪个字 ──

    @Test fun hitOffsetFindsGlyphUnderFinger() {
        val pt = page(rawLine("你好世界", 100f))
        // 第三个字「世」：x 70～80 点
        assertEquals(2, TextLayerOps.hitOffset(pt, 75f / pw, 106f / ph))
    }

    @Test fun hitOffsetBlankAreaIsNull() {
        val pt = page(rawLine("你好", 100f))
        assertNull(TextLayerOps.hitOffset(pt, 500f / pw, 600f / ph))
        assertNull(TextLayerOps.hitOffset(PageText.EMPTY, 0.5f, 0.5f))
    }

    @Test fun hitOffsetSnapsToNearbyGlyphOnSameLine() {
        val pt = page(rawLine("你好", 100f))
        // 紧挨着最后一个字右边 5 点（不到两个字宽）
        assertEquals(1, TextLayerOps.hitOffset(pt, 75f / pw, 106f / ph))
    }

    @Test fun nearestOffsetBetweenGlyphs() {
        val pt = page(rawLine("甲乙丙", 100f))
        // 「乙」60～70：左半边 → 它前面，右半边 → 它后面
        assertEquals(1, TextLayerOps.nearestOffset(pt, 62f / pw, 106f / ph))
        assertEquals(2, TextLayerOps.nearestOffset(pt, 68f / pw, 106f / ph))
        assertNull(TextLayerOps.nearestOffset(PageText.EMPTY, 0f, 0f))
    }

    // ── 吸附到词 / 句 / 段 ──

    @Test fun wordRangeLatin() {
        val t = "The quick brown fox"
        assertEquals(4..8, TextLayerOps.wordRange(t, 6))
        assertEquals(0..2, TextLayerOps.wordRange(t, 0))
    }

    @Test fun wordRangeKeepsHyphenatedWordAndDropsEdgePunct() {
        assertEquals("self-help", "a self-help book".let { it.substring(TextLayerOps.wordRange(it, 4).first, TextLayerOps.wordRange(it, 4).last + 1) })
        val t = "word- next"
        val r = TextLayerOps.wordRange(t, 1)
        assertEquals("word", t.substring(r.first, r.last + 1))
    }

    @Test fun wordRangeEdgeCases() {
        assertTrue(TextLayerOps.wordRange("", 0).isEmpty())
        assertEquals(3..3, TextLayerOps.wordRange("ab  cd", 3))
        // 标点只选一个字
        assertEquals(2..2, TextLayerOps.wordRange("中文。好", 2))
        // 偏移越界时夹到最后一个字
        assertEquals(0..1, TextLayerOps.wordRange("ab", 99))
    }

    @Test fun wordRangeCjkContainsOffset() {
        val t = "我们今天去公园散步"
        val r = TextLayerOps.wordRange(t, 4)
        assertTrue(4 in r)
        assertTrue(r.last - r.first + 1 in 1..40)
    }

    @Test fun sentenceRangeChinese() {
        val t = "第一句。第二句话很长！第三句"
        val r = TextLayerOps.sentenceRange(t, 6)
        assertEquals("第二句话很长！", t.substring(r.first, r.last + 1))
    }

    @Test fun sentenceRangeIgnoresLineBreakAndDecimal() {
        val t = "这是一句\n跨行的话。下一句"
        val r = TextLayerOps.sentenceRange(t, 1)
        assertEquals("这是一句\n跨行的话。", t.substring(r.first, r.last + 1))
        val e = "Price is 2.5 dollars. Next one."
        val r2 = TextLayerOps.sentenceRange(e, 2)
        assertEquals("Price is 2.5 dollars.", e.substring(r2.first, r2.last + 1))
        assertTrue(TextLayerOps.sentenceRange("", 0).isEmpty())
    }

    @Test fun sentenceRangeTakesClosingQuote() {
        val t = "他说：“走吧。”然后"
        val r = TextLayerOps.sentenceRange(t, 4)
        assertEquals("他说：“走吧。”", t.substring(r.first, r.last + 1))
    }

    @Test fun paragraphRangeByGeometry() {
        // 第一段两行：第一行写满（20 字），第二行没写满、句号结尾；第二段首行缩进两个字
        val pt = page(
            rawLine("一二三四五六七八九十一二三四五六七八九十", 100f),
            rawLine("这一段到这里结束。", 116f),
            rawLine("新的一段开始了写满写满写满写满写满写", 132f, x0 = 70f),
        )
        val r = TextLayerOps.paragraphRange(pt, 3)
        val s = pt.text.substring(r.first, r.last + 1)
        assertTrue(s.endsWith("这一段到这里结束。"))
        assertFalse(s.contains("新的一段"))
        val r2 = TextLayerOps.paragraphRange(pt, pt.text.indexOf("新"))
        assertTrue(pt.text.substring(r2.first, r2.last + 1).startsWith("新的一段"))
        assertTrue(TextLayerOps.paragraphRange(PageText.EMPTY, 0).isEmpty())
    }

    // ── 选区矩形、前后文、接行 ──

    @Test fun rectsForOnePerLine() {
        val pt = page(rawLine("甲乙丙丁", 100f), rawLine("戊己庚", 120f))
        val rs = TextLayerOps.rectsFor(pt, 2, 7) // 丙丁 \n 戊己
        assertEquals(2, rs.size)
        assertEquals(70f / pw, rs[0].x0, 1e-5f)
        assertEquals(90f / pw, rs[0].x1, 1e-5f)
        assertEquals(70f / pw, rs[1].x1, 1e-5f)
        assertTrue(TextLayerOps.rectsFor(pt, 3, 3).isEmpty())
        assertTrue(TextLayerOps.rectsFor(PageText.EMPTY, 0, 5).isEmpty())
    }

    @Test fun contextBeforeAfter() {
        val (b, a) = TextLayerOps.context("0123456789\nabcdef", 10, 12, n = 4)
        assertEquals("6789", b)
        assertEquals("bcde", a)
        val (b2, a2) = TextLayerOps.context("ab", -5, 99)
        assertEquals("", b2)
        assertEquals("", a2)
    }

    @Test fun joinLinesRules() {
        assertEquals("中文接起来", TextLayerOps.joinLines("中文接\n起来"))
        assertEquals("two words", TextLayerOps.joinLines("two\nwords"))
        assertEquals("an example here", TextLayerOps.joinLines("an exam-\nple here"))
        assertEquals("混合 text", TextLayerOps.joinLines("混合\ntext").replace("混合text", "混合 text"))
        assertEquals("不变", TextLayerOps.joinLines("不变"))
    }

    // ── 坐标换算 ──

    @Test fun toPageAndContentRect() {
        assertEquals(0.5f to 0.25f, TextLayerOps.toPage(50f, 50f, 100f, 200f))
        assertNull(TextLayerOps.toPage(500f, 50f, 100f, 200f))
        assertNull(TextLayerOps.toPage(1f, 1f, 0f, 200f))
        // 方框 100×200，页面 100×100：按宽铺满，上下各空 50
        val r = TextLayerOps.contentRect(100f, 200f, 100f, 100f, fitHeight = false)
        assertEquals(50f, r.y0, 1e-4f)
        assertEquals(150f, r.y1, 1e-4f)
        // 按高铺满：页面 50×100 放进 200×100，左右各空 75
        val h = TextLayerOps.contentRect(200f, 100f, 50f, 100f, fitHeight = true)
        assertEquals(75f, h.x0, 1e-4f)
        assertEquals(125f, h.x1, 1e-4f)
        val z = TextLayerOps.contentRect(0f, 0f, 10f, 10f, false)
        assertEquals(0f, z.width, 0f)
        val s = TextLayerOps.toScreen(NRect(0.1f, 0.2f, 0.3f, 0.4f), 100f, 200f)
        assertEquals(10f, s.x0, 1e-4f)
        assertEquals(80f, s.y1, 1e-4f)
        assertNotNull(NRect(0f, 0f, 1f, 1f).takeIf { it.contains(0.5f, 0.5f) })
    }
}
