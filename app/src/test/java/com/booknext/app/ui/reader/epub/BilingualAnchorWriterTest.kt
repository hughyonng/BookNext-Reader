package com.booknext.app.ui.reader.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D6～D7 重新设计（阶段四）：[BilingualAnchorWriter] 把锚点写进资源字节，是整套新架构稳定性的
 * 根基，这里的用例分两类：
 * 1. 注入本身对不对（属性插在正确位置、不破坏原文字、行内标签/实体场景按设计正确降级）；
 * 2. 【最重要】`inject` 和生产环境既有函数 [BilingualReader.parseChapterParagraphs] 对「同一份
 *    HTML 一共有几段、顺序是什么」的判定必须完全一致——两边是独立实现，不靠共享代码保证一致，
 *    所以必须靠测试守住，这组测试要是红了说明两边的计数口径已经跑偏，必须优先修。
 */
class BilingualAnchorWriterTest {

    @Test
    fun injectsAnchorIntoSimpleParagraph() {
        val html = "<p>Hello world.</p>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.paragraphAnchors)
        assertTrue(result.html.contains("<p data-bn-anchor=\"c1.xhtml#0\">"))
        assertTrue(result.html.contains("Hello world.</p>"))
    }

    @Test
    fun onlyLeafBlockGetsAnchorNotTheContainerWithBlockChildren() {
        // <li> 包含 <p>，<li> 不是叶子（有块级子节点），只有 <p> 应该拿到锚点
        val html = "<li><p>Inner.</p></li>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.paragraphAnchors)
        assertFalse(result.html.contains("<li data-bn-anchor"))
        assertTrue(result.html.contains("<p data-bn-anchor=\"c1.xhtml#1\">"))
    }

    @Test
    fun contentInsideAsideGetsNoAnchor() {
        val html = "<p>Keep.</p><aside><p>Skip.</p></aside>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.paragraphAnchors)
        assertTrue(result.html.contains("Keep."))
        assertFalse(result.html.contains("data-bn-anchor=\"c1.xhtml#1\""))
    }

    @Test
    fun selfClosingBlockTagGetsNoAnchor() {
        val html = "<p/>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(0, result.paragraphAnchors)
        assertEquals(html, result.html)
    }

    @Test
    fun unclosedTagAtEofIsForceClosedLikeParseChapterParagraphs() {
        val html = "<p>Dangling"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.paragraphAnchors)
        assertTrue(result.html.contains("<p data-bn-anchor=\"c1.xhtml#0\">Dangling"))
    }

    @Test
    fun resourcePathRejectsHash() {
        try {
            BilingualAnchorWriter.inject("c1.xhtml#frag", "<p>x</p>")
            throw AssertionError("应该抛出 IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // 期望
        }
    }

    // ── 句锚点：纯文本场景注入，行内标签/实体场景降级 ──────────────────────

    @Test
    fun pureTextMultiSentenceParagraphGetsSentenceSpans() {
        val html = "<p>Hello. World.</p>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.sentenceEligibleParagraphs)
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.0\">Hello.</span>"))
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.1\">World.</span>"))
        // 句之间的空白必须原样保留，不能被吞掉或改变
        assertTrue(result.html.contains("</span> <span"))
    }

    @Test
    fun singleSentenceParagraphDoesNotGetSentenceSpans() {
        // 只有一句时，句模式和段模式没有区别，不需要额外包裹
        val html = "<p>Only one sentence here.</p>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(0, result.sentenceEligibleParagraphs)
        assertFalse(result.html.contains("<span data-bn-anchor"))
    }

    @Test
    fun paragraphWithInlineTagFallsBackToParagraphAnchorOnly() {
        // 含 <em> 的段落：段锚点仍然写入，但句级 span 不注入（范围限制，见文件顶部说明）
        val html = "<p>Hello. <em>World</em>.</p>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.paragraphAnchors)
        assertEquals(0, result.sentenceEligibleParagraphs)
        assertTrue(result.html.contains("<p data-bn-anchor=\"c1.xhtml#0\">Hello. <em>World</em>.</p>"))
        assertFalse(result.html.contains("<span data-bn-anchor"))
    }

    @Test
    fun paragraphWithEntityFallsBackToParagraphAnchorOnly() {
        val html = "<p>Tom &amp; Jerry. A cartoon.</p>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.paragraphAnchors)
        assertEquals(0, result.sentenceEligibleParagraphs)
        assertFalse(result.html.contains("<span data-bn-anchor"))
        // 原文字节必须原样保留，包括没有解码的实体
        assertTrue(result.html.contains("Tom &amp; Jerry. A cartoon."))
    }

    @Test
    fun attributeValuesAreEscaped() {
        // resourcePath 本身不允许有特殊字符按业务规则不会出现，这里只验证转义函数在极端输入下不产第二个引号破坏属性结构
        val html = "<p>Text.</p>"
        val result = BilingualAnchorWriter.inject("c1\"with-quote.xhtml", html)
        assertTrue(result.html.contains("&quot;"))
    }

    // ── 一致性：和生产环境既有的 parseChapterParagraphs 对齐 ──────────────────────

    @Test
    fun matchesParseChapterParagraphsCountForNestedAndAsideContent() {
        val html = """
            <h1>Chapter Two</h1>
            <p>Hello &amp; welcome.</p>
            <div><p>Nested <em>inline</em> text.</p></div>
            <aside><p>Do not translate this.</p></aside>
            <ul><li>First item</li><li><p>Nested item</p></li></ul>
            <blockquote>Quote<br/>continued</blockquote>
        """.trimIndent()

        val extracted = BilingualReader.parseChapterParagraphs("c1.xhtml", html)
        val injected = BilingualAnchorWriter.inject("c1.xhtml", html)

        assertEquals(
            "parseChapterParagraphs 提取出几段，inject 就该写几个锚点——两边口径必须一致",
            extracted.paragraphs.size,
            injected.paragraphAnchors,
        )
    }

    @Test
    fun matchesParseChapterParagraphsCountForSimpleMultiParagraphChapter() {
        val html = "<p>First.</p><p>Second.</p><p>Third.</p>"
        val extracted = BilingualReader.parseChapterParagraphs("c1.xhtml", html)
        val injected = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(extracted.paragraphs.size, injected.paragraphAnchors)
        assertEquals(3, injected.paragraphAnchors)
    }

    @Test
    fun matchesParseChapterParagraphsCountWhenUnclosedTagAtEof() {
        val html = "<p>First.</p><p>Dangling second"
        val extracted = BilingualReader.parseChapterParagraphs("c1.xhtml", html)
        val injected = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(extracted.paragraphs.size, injected.paragraphAnchors)
    }
}
