package com.booknext.app.pdf.reflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReflowLayoutTest {

    /** 造一行：左边界 72，右边界 [x1]，基线在 [y]，字号 [size] */
    private fun line(t: String, y: Float, x0: Float = 72f, x1: Float = 523f, size: Float = 10f, bold: Boolean = false, mono: Boolean = false) =
        RLine(x0, y - size * 0.8f, x1, y, size, listOf(RSpan(t, bold = bold, mono = mono)))

    private fun page(i: Int, vararg ls: RLine, images: List<RRect> = emptyList()) =
        RawPage(i, 595f, 842f, ls.toList(), images)

    private fun bodyLines(n: Int, startY: Float, text: String = "正文内容"): Array<RLine> =
        Array(n) { k -> line(text.repeat(10), startY + k * 14f) }

    @Test fun cjkLinesJoinWithoutSpace() {
        val p = page(0,
            line("这是第一行，写到了右边界没有结束", 100f),
            line("这是第二行，段落在这里结束。", 114f, x1 = 300f),
            line("新的一段开始了", 128f, x0 = 92f, x1 = 300f),
        )
        val m = ReflowLayout.metrics(listOf(p))
        val b = ReflowLayout.blocks(listOf(p), m)
        assertEquals(2, b.size)
        assertEquals("这是第一行，写到了右边界没有结束这是第二行，段落在这里结束。", b[0].text)
        assertEquals("新的一段开始了", b[1].text)
    }

    @Test fun latinJoinAddsSpaceAndFixesHyphen() {
        val p = page(0,
            line("The quick brown fox jumps over the lazy dog and keeps run-", 100f),
            line("ning through the forest until it reaches", 114f),
            line("the river.", 128f, x1 = 200f),
        )
        val b = ReflowLayout.blocks(listOf(p), ReflowLayout.metrics(listOf(p)))
        assertEquals(1, b.size)
        assertEquals("The quick brown fox jumps over the lazy dog and keeps running through the forest until it reaches the river.", b[0].text)
    }

    @Test fun pageNumbersAndRepeatedHeadersRemoved() {
        val pages = (0 until 4).map { i ->
            page(i,
                line("机器学习导论  第 ${i + 3} 章", 40f, x1 = 300f),
                *bodyLines(5, 120f),
                line("${i + 10}", 820f, x0 = 290f, x1 = 300f),
            )
        }
        val s = ReflowLayout.stripRunning(pages)
        s.forEach { p ->
            assertEquals(5, p.lines.size)
            assertTrue(p.lines.none { it.text.contains("导论") })
        }
        assertTrue(ReflowLayout.isPageNumber("- 12 -"))
        assertTrue(ReflowLayout.isPageNumber("第 3 页"))
        assertTrue(ReflowLayout.isPageNumber("xii"))
        assertFalse(ReflowLayout.isPageNumber("第三章 方法"))
    }

    @Test fun headingBySizeAndCoverTitleIgnored() {
        val p0 = page(0, line("书名很大", 300f, size = 30f, x1 = 300f))
        val p1 = page(1, line("第一章 开始", 80f, size = 16f, x1 = 200f), *bodyLines(6, 120f))
        val p2 = page(2, line("第二章 继续", 80f, size = 16f, x1 = 200f), *bodyLines(6, 120f))
        val pages = listOf(p0, p1, p2)
        val m = ReflowLayout.metrics(pages)
        assertEquals(10f, m.bodySize)
        assertEquals(listOf(16f), m.headingSizes)
        val b = ReflowLayout.blocks(pages, m)
        val hs = b.filter { it.kind == BlockKind.H }
        assertEquals(listOf("第一章 开始", "第二章 继续"), hs.map { it.text })
        val ch = ReflowLayout.chapters(b, emptyList(), "测试")
        assertEquals(listOf("测试", "第一章 开始", "第二章 继续"), ch.map { it.title })
    }

    @Test fun crossPageParagraphContinues() {
        val p0 = page(0, *bodyLines(3, 100f), line("这一段写到页尾还没有说完，下一页接着写", 800f))
        val p1 = page(1, line("这里是下一页的开头，说完了。", 80f, x1 = 300f), *bodyLines(2, 100f))
        val b = ReflowLayout.blocks(listOf(p0, p1), ReflowLayout.metrics(listOf(p0, p1)))
        val joined = b.first { it.text.startsWith("这一段写到页尾") }
        assertEquals("这一段写到页尾还没有说完，下一页接着写这里是下一页的开头，说完了。", joined.text)
        assertEquals(0, joined.page)
    }

    @Test fun indentedLineStartsNewParagraph() {
        val p = page(0,
            line("第一段的第一行写满了右边界并且继续", 100f),
            line("　　第二段首行缩进了两个字的位置开始", 114f, x0 = 92f),
            line("第二段的第二行。", 128f, x1 = 200f),
        )
        val b = ReflowLayout.blocks(listOf(p), ReflowLayout.metrics(listOf(p)))
        assertEquals(2, b.size)
    }

    @Test fun listCaptionCodeAndFigure() {
        val p = page(0,
            line("• 第一项", 100f, x1 = 200f),
            line("1. 第二项", 114f, x1 = 200f),
            line("val x = 1", 140f, x1 = 200f, mono = true),
            line("val y = 2", 154f, x0 = 84f, x1 = 200f, mono = true),
            line("图 3 示意图", 400f, x0 = 250f, x1 = 350f),
            images = listOf(RRect(100f, 200f, 500f, 380f)),
        )
        val b = ReflowLayout.blocks(listOf(p), ReflowLayout.metrics(listOf(p)))
        assertEquals(listOf(BlockKind.LI, BlockKind.LI, BlockKind.PRE, BlockKind.FIGURE, BlockKind.CAPTION), b.map { it.kind })
        assertEquals("• 第一项", b[0].text)
        assertTrue(b[2].text.contains("\n"))
    }

    @Test fun tocPageSkipped() {
        val toc = page(1, *Array(8) { k -> line("第${k + 1}章 标题…………………… ${k * 10 + 1}", 100f + k * 20f) })
        assertTrue(ReflowLayout.isTocPage(toc))
        val b = ReflowLayout.blocks(listOf(toc), ReflowLayout.metrics(listOf(toc)))
        assertTrue(b.isEmpty())
    }

    @Test fun twoColumnsReadLeftThenRight() {
        val ls = ArrayList<RLine>()
        ls += line("论文标题横跨两栏", 60f, x0 = 150f, x1 = 450f)
        for (k in 0 until 6) ls += line("左栏第${k}行内容写满", 100f + k * 14f, x0 = 50f, x1 = 290f)
        for (k in 0 until 6) ls += line("右栏第${k}行内容写满", 100f + k * 14f, x0 = 305f, x1 = 545f)
        val ordered = ReflowLayout.order(page(0), ls)
        assertEquals("论文标题横跨两栏", ordered[0].line.text)
        assertEquals(1, ordered[1].col)
        assertTrue(ordered.subList(1, 7).all { it.col == 1 })
        assertTrue(ordered.subList(7, 13).all { it.col == 2 })
    }

    @Test fun outlineChaptersAndSections() {
        val blocks = (0 until 30).map { i -> Block(BlockKind.P, i, 0.1f, listOf(RSpan("字".repeat(800)))) }
        val ch = ReflowLayout.chapters(blocks, listOf(OutlineItem("甲", 0, 0), OutlineItem("乙", 15, 0)), "书")
        assertEquals(listOf("甲", "乙"), ch.map { it.title })
        val secs = ReflowLayout.sections(ch, 3000)
        assertTrue(secs.size > 2)
        assertTrue(secs.first().inToc)
        assertFalse(secs[1].inToc)
        val starts = secs.map { it.startPage }
        assertEquals(0, ReflowLayout.sectionForPage(starts, 0))
        assertEquals(starts.indexOf(15), ReflowLayout.sectionForPage(starts, 15))
        assertEquals(starts.size - 1, ReflowLayout.sectionForPage(starts, 99))
    }

    @Test fun classifyRules() {
        fun textPage(i: Int, chars: Int) = RawPage(i, 595f, 842f, listOf(line("字".repeat(chars), 100f)))
        val text = (0 until 6).map { textPage(it, 400) }
        assertEquals(PdfKind.TEXT, ReflowClassify.classify(text).kind)
        val scan = (0 until 6).map { RawPage(it, 595f, 842f, emptyList(), listOf(RRect(0f, 0f, 595f, 842f))) }
        assertEquals(PdfKind.SCAN, ReflowClassify.classify(scan).kind)
        val sparse = (0 until 6).map { textPage(it, 60) }
        assertEquals(PdfKind.SPARSE, ReflowClassify.classify(sparse).kind)
        val bad = (0 until 6).map { RawPage(it, 595f, 842f, listOf(line("\uFFFD".repeat(100) + "字".repeat(300), 100f))) }
        assertEquals(PdfKind.GARBLED, ReflowClassify.classify(bad).kind)
        assertEquals(listOf(1, 2, 3), ReflowClassify.samplePages(4))
        assertEquals(6, ReflowClassify.samplePages(300).size)
    }

    @Test fun raggedRightLinesJoin() {
        // 右边不对齐的西文排版：行宽参差，没有句末标点的行要接上，句号结尾的短行才断段
        val p = page(0,
            line("reading is a quiet conversation between the writer and the", 100f, x1 = 523f),
            line("reader where every line carries a small piece of meaning and our", 114f, x1 = 470f),
            line("place in it builds slowly into a larger picture of the world.", 128f, x1 = 430f),
            line("A new paragraph starts here after a full stop and keeps going", 142f, x1 = 500f),
            line("until it ends.", 156f, x1 = 160f),
        )
        val b = ReflowLayout.blocks(listOf(p), ReflowLayout.metrics(listOf(p)))
        assertEquals(2, b.size)
        assertTrue(b[0].text.contains("meaning and our place in it"))
        assertTrue(b[1].text.startsWith("A new paragraph"))
    }

    @Test fun htmlEscapesAndIds() {
        val sec = RSection("t", true, 0, listOf(
            Block(BlockKind.H, 0, 0f, listOf(RSpan("A<B")), level = 1),
            Block(BlockKind.P, 0, 0.2f, listOf(RSpan("粗", bold = true), RSpan("细"))),
        ))
        val h = ReflowLayout.html(sec) { null }
        assertTrue(h.contains("<h2 id=\"b1_1\">A&lt;B</h2>"))
        assertTrue(h.contains("<p id=\"b1_2\"><b>粗</b>细</p>"))
    }

    @Test fun latinSpaceAfterPunctuation() {
        assertTrue(ReflowLayout.needSpace('.', 'H', 1f, 10f))      // lost.However
        assertTrue(ReflowLayout.needSpace(',', 'w', 0f, 10f))      // fold,with
        assertTrue(ReflowLayout.needSpace('d', 'w', 1.6f, 10f))    // 压窄的词间距
        assertFalse(ReflowLayout.needSpace('2', '1', 0f, 10f))     // 2.1 里的小数不拆
        assertFalse(ReflowLayout.needSpace('.', '1', 1f, 10f))
        assertFalse(ReflowLayout.needSpace('a', 'b', 0.5f, 10f))   // 词内字距
        assertFalse(ReflowLayout.needSpace('U', '.', 0f, 10f))
        assertFalse(ReflowLayout.needSpace('中', '文', 5f, 10f))
    }

    @Test fun footnoteDigitsBecomeSuperscript() {
        assertTrue(ReflowLayout.isSuperscriptDigit("6", 6f, 100f, 10f, 100f))   // 小字号
        assertTrue(ReflowLayout.isSuperscriptDigit("7", 10f, 96f, 10f, 100f))   // 基线抬高
        assertFalse(ReflowLayout.isSuperscriptDigit("1994", 10f, 100f, 10f, 100f))
        assertFalse(ReflowLayout.isSuperscriptDigit("a", 6f, 100f, 10f, 100f))
        assertEquals("\u2076\u2077", ReflowLayout.toSuperscript("67"))
    }

    @Test fun guessLanguage() {
        assertEquals("en", ReflowLayout.guessLang("The fact is, Japan does not have enough examples. ".repeat(20)))
        assertEquals("zh-CN", ReflowLayout.guessLang("吾疑之。不知胶裘二物之妙也。".repeat(20)))
    }
}
