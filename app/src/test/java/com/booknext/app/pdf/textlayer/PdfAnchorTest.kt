package com.booknext.app.pdf.textlayer

import com.booknext.app.ui.reader.Excerpts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfAnchorTest {

    /** 造一页文字层：只关心文字（位置用不到时随便给） */
    private fun layer(page: Int, text: String): PageText {
        val glyphs = text.indices.filter { !text[it].isWhitespace() }.map { i -> Glyph(i, i + 1, 0.01f * (i % 80), 0.02f * (i / 80), 0.01f * (i % 80) + 0.01f, 0.02f * (i / 80) + 0.015f) }
        return PageText(page, text, glyphs)
    }

    // ── 位置信息的格式 ──

    @Test fun originalLocatorRoundTrip() {
        val json = PdfAnchor.originalLocator(12, 30, 36, "重要的话", "前面的字", "后面的字", "第三章")
        assertTrue(PdfAnchor.isOriginal(json))
        val m = PdfAnchor.parse(json, "", emptyList())!!
        assertEquals(12, m.page)
        assertEquals(30, m.start)
        assertEquals(36, m.end)
        assertEquals("重要的话", m.highlight)
        assertEquals("前面的字", m.before)
        assertEquals("后面的字", m.after)
        assertTrue(m.original)
        // 笔记面板按页分组、复制出处都能认出页码和章节
        assertEquals(12, Excerpts.pageOf(json))
        assertEquals("第三章", Excerpts.chapterOf(json))
    }

    @Test fun parseReflowLocatorWithPage() {
        val json = """{"href":"OEBPS/ch3.xhtml","type":"application/xhtml+xml","locations":{"cssSelector":"#b7_2"},""" +
            """"text":{"before":"甲乙","highlight":"丙丁","after":"戊己"},"bnPage":7}"""
        assertFalse(PdfAnchor.isOriginal(json))
        val m = PdfAnchor.parse(json, "", emptyList())!!
        assertEquals(7, m.page)
        assertEquals("丙丁", m.highlight)
        assertFalse(m.original)
        assertNull(m.start)
    }

    @Test fun parseLegacyReflowLocatorUsesSectionStarts() {
        // 老版本的电子书划线：没有 bnPage、也没有段落编号，只能按所在的节推页码
        val json = """{"href":"OEBPS/ch2.xhtml","type":"application/xhtml+xml","text":{"highlight":"旧划线"}}"""
        val m = PdfAnchor.parse(json, "", listOf(0, 5, 9))!!
        assertEquals(6, m.page)
        assertEquals("旧划线", m.highlight)
    }

    @Test fun parseFallsBackToSelectedTextAndRejectsOthers() {
        val json = """{"href":"pdf:4","type":"application/xhtml+xml","text":{}}"""
        assertEquals("存下来的原文", PdfAnchor.parse(json, "存下来的原文", emptyList())!!.highlight)
        assertEquals(4, PdfAnchor.parse(json, "x", emptyList())!!.page)
        assertNull(PdfAnchor.parse(json, "", emptyList()))
        assertNull(PdfAnchor.parse("txt_line_3_0_5", "文字", emptyList()))
        assertNull(PdfAnchor.parse("{坏的", "文字", emptyList()))
        assertFalse(PdfAnchor.isOriginal("{坏的"))
    }

    // ── 文字比对 ──

    @Test fun normalizeDropsSpacesHyphensAndSuperscripts() {
        assertEquals("example", PdfAnchor.normalize("exam-\nple").s)
        assertEquals("abc", PdfAnchor.normalize(" A b\nC ").s)
        assertEquals("note12", PdfAnchor.normalize("note\u00B9\u00B2").s)
        val n = PdfAnchor.normalize("a b")
        assertEquals(2, n.map[1])
    }

    @Test fun findPicksOccurrenceByContext() {
        val t = "他说好。我说好。你也说好。"
        val r = PdfAnchor.find(t, "说好", before = "我", after = "。你")!!
        assertEquals(t.indexOf("我说好") + 1, r.first)
        assertEquals("说好", t.substring(r.first, r.last + 1))
    }

    @Test fun findIgnoresLineBreaksAndSpaces() {
        val t = "第一行的末尾\n第二行开头\nnext line"
        val r = PdfAnchor.find(t, "末尾第二行")!!
        assertEquals("末尾\n第二行", t.substring(r.first, r.last + 1))
        val e = PdfAnchor.find("an exam-\nple here", "example")!!
        assertEquals("exam-\nple", "an exam-\nple here".substring(e.first, e.last + 1))
    }

    @Test fun findToleratesSmallDifferencesInLongQuotes() {
        val page = "这是一段很长的原文，中间有一个脚注数字1然后继续往下写，一直写到结束为止。"
        // 电子书里脚注变成了上标、还多了一个空格
        val quote = "这是一段很长的原文，中间有一个脚注数字¹ 然后继续往下写，一直写到结束为止。"
        assertNotNull(PdfAnchor.find(page, quote))
        val other = "这是一段很长的原文，后面的内容完全不一样了，所以找不到对应的地方啊。"
        assertNull(PdfAnchor.find(page, other.replace("这是一段很长的原文，", "完全另外一句话开头")))
    }

    @Test fun findEdgeCases() {
        assertNull(PdfAnchor.find("", "字"))
        assertNull(PdfAnchor.find("有字", ""))
        assertNull(PdfAnchor.find("有字", "   "))
        assertNull(PdfAnchor.find("甲乙丙", "丁"))
    }

    // ── 在原版里定位 ──

    @Test fun locateOriginalUsesStoredOffsetsWhenStillValid() {
        val pt = layer(2, "开头文字\n重要的话在这里")
        val s = pt.text.indexOf("重要的话")
        val m = PdfAnchor.Mark(3, "重要的话", start = s, end = s + 4, original = true)
        assertEquals(PdfAnchor.Hit(2, s, s + 4), PdfAnchor.locateOriginal(m, 10) { if (it == 2) pt else null })
    }

    @Test fun locateOriginalSearchesWhenOffsetsAreStale() {
        val pt = layer(2, "重要的话在这里")
        val m = PdfAnchor.Mark(3, "重要的话", start = 50, end = 54, original = true)
        val h = PdfAnchor.locateOriginal(m, 10) { if (it == 2) pt else null }!!
        assertEquals(0, h.start)
        assertEquals(4, h.end)
    }

    @Test fun locateOriginalTriesNextPage() {
        // 电子书里推出来的页码差了一页
        val p5 = layer(5, "下一页才有这句话")
        val m = PdfAnchor.Mark(5, "这句话")
        val h = PdfAnchor.locateOriginal(m, 10) { when (it) { 4 -> layer(4, "上一页"); 5 -> p5; else -> null } }!!
        assertEquals(5, h.pageIndex)
    }

    @Test fun locateOriginalNotFound() {
        val m = PdfAnchor.Mark(3, "不存在的句子")
        assertNull(PdfAnchor.locateOriginal(m, 10) { layer(it, "别的内容") })
        assertNull(PdfAnchor.locateOriginal(PdfAnchor.Mark(99, "字"), 10) { layer(it, "字") })
        assertNull(PdfAnchor.locateOriginal(PdfAnchor.Mark(0, "字"), 10) { layer(it, "字") })
    }

    // ── 电子书那边 ──

    @Test fun sectionAndQuoteForReflow() {
        val m = PdfAnchor.Mark(7, "第一行\n第二行", before = "前\n文", after = "后文")
        assertEquals(1, PdfAnchor.sectionOf(m, listOf(0, 5, 9)))
        assertEquals(0, PdfAnchor.sectionOf(m, emptyList()))
        val (b, h, a) = PdfAnchor.reflowQuote(m)
        assertEquals("前文", b)
        assertEquals("第一行第二行", h)
        assertEquals("后文", a)
    }

    @Test fun xhtmlTextAndSectionCheck() {
        val x = """<?xml version="1.0"?><html><head><title>t</title><style>p{}</style></head>""" +
            """<body><h2 id="b1_1">标题</h2><p id="b1_2">甲乙&amp;丙<sup>¹</sup>丁</p></body></html>"""
        val text = PdfAnchor.xhtmlToText(x)
        assertTrue(text.contains("甲乙&丙"))
        assertFalse(text.contains("<p"))
        assertFalse(text.contains("t标题"))
        assertTrue(PdfAnchor.inSectionText(text, PdfAnchor.Mark(1, "丙1丁")))
        assertFalse(PdfAnchor.inSectionText(text, PdfAnchor.Mark(1, "不在这一节")))
    }
}
