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
        // 单句段落现在也会被包进句级 span（见 singleSentenceParagraphStillGetsOneSentenceSpan），
        // 所以原文不会直接接在 <p> 后面，中间会先出现 </span>，这里只验证原文字节本身被保留。
        assertTrue(result.html.contains("Hello world."))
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
        // 和上面同理：单句段落会被句级 span 包住，<p> 后面先是 <span> 再是原文，不是原文直接紧跟 <p>
        assertTrue(result.html.contains("<p data-bn-anchor=\"c1.xhtml#0\">"))
        assertTrue(result.html.contains("Dangling"))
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
    fun singleSentenceParagraphStillGetsOneSentenceSpan() {
        // 只有一句（没有句末标点，比如标题、引文落款）时，整段原文当作唯一一句生成句锚点，
        // 不再像之前那样完全放弃——否则句模式下这类段落会连锚点都没有、完全看不见。
        val html = "<p>Only one sentence here.</p>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.sentenceEligibleParagraphs)
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.0\">Only one sentence here.</span>"))
    }

    @Test
    fun paragraphWithInlineTagThatStaysInsideOneSentenceStillGetsSentenceSpans() {
        // <em>hi</em> 整个落在第二句中间（前后都还有本句自己的文字作为间隔，不贴着句子
        // 边界），是明确安全的场景——句级 span 应该照常注入，<em> 标签本身原样保留在对应
        // 的 <span> 里面，不被拆散。（这里特意不用 "Hello. <em>World</em>." 这种标签紧贴在
        // 句首的例子——那种写法 <em> 的开始标签会落在两句之间的空白里，和下一句的 <span>
        // 交叉闭合，现在改为能正确处理了——这种"标签开在间隔区"的场景见下面
        // inlineTagOpeningInGapBeforeNextSentenceIsFloatedIntoThatSentence 用例。）
        val html = "<p>Hello there. She said <em>hi</em> warmly.</p>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.paragraphAnchors)
        assertEquals(1, result.sentenceEligibleParagraphs)
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.0\">Hello there.</span>"))
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.1\">She said <em>hi</em> warmly.</span>"))
    }

    @Test
    fun inlineTagOpeningInGapBeforeNextSentenceIsFloatedIntoThatSentence() {
        // <em> 的开始标签在原始字节上紧贴在上一句结尾之后（统装文档格式——句间有一个空格），
        // 闭合标签却在下一句中间。这个 <em> 的全部文本内容（"World"）其实全部属于第二句，
        // 但它的开标签字节不在任何句子自己的原始范围内（在间隔区）——现在会把它“浮入”到第二句
        // 的 <span> 开头（补一个合成的 <em>），间隔区里原来的 <em> 字节被挖掉，不重复。
        val html = "<p>Hello. <em>World</em>.</p>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.paragraphAnchors)
        assertEquals(1, result.sentenceEligibleParagraphs)
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.0\">Hello.</span>"))
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.1\"><em>World</em>.</span>"))
        // 间隔区里应该只剩一个空格，<em> 被挖掉浮入了第二句的 span
        assertTrue(result.html.contains("</span> <span"))
        assertFalse(result.html.contains("</span> <em><span"))
    }

    @Test
    fun paragraphWithEntityStillGetsSentenceSpans() {
        // HTML 实体不解码，按原始写法保留在分出来的句子里，不再是放弃句注入的理由
        val html = "<p>Tom &amp; Jerry. A cartoon.</p>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.paragraphAnchors)
        assertEquals(1, result.sentenceEligibleParagraphs)
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.0\">Tom &amp; Jerry.</span>"))
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.1\">A cartoon.</span>"))
        // 原文字节必须原样保留，包括没有解码的实体——两句分别被 span 包住、中间夹着
        // </span> <span>，所以不会连续出现，这里分别验证两句自己的原始字节没有被解码/篡改
        assertTrue(result.html.contains("Tom &amp; Jerry."))
        assertTrue(result.html.contains("A cartoon."))
    }

    @Test
    fun inlineTagThatStraddlesSentenceBoundaryIsSplitIntoPerSentenceFragments() {
        // <em> 从第一句中间开始，直到第二句中间才闭合——按句按单个整体 <span> 包会把 <em>
        // 切成两半。现在改为把这个标签按句拆成两段各自完整的同名标签：第一句结尾补
        // 一个闭合 </em>（原始开标签留在原处），第二句开头补一个重开 <em>（原始闭标签留在原处）。
        // 两段各自完整、互不交叉闭合，是合法 XHTML。
        val html = "<p>He said <em>hello. Then left</em> quickly.</p>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.paragraphAnchors)
        assertEquals(1, result.sentenceEligibleParagraphs)
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.0\">He said <em>hello.</em></span>"))
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.1\"><em>Then left</em> quickly.</span>"))
    }

    @Test
    fun inlineTagSpanningThreeSentencesGetsMiddleFragmentFullySynthesized() {
        // <em> 从第一句中间开始，穿过整个第二句，在第三句中间闭合——中间第二句两头都没有
        // 原始开/闭标签，两头都要补：开头补重开，结尾补闭合。
        val html = "<p>First sentence. <em>Second sentence. Third</em> sentence end.</p>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.sentenceEligibleParagraphs)
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.0\">First sentence.</span>"))
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.1\"><em>Second sentence.</em></span>"))
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.2\"><em>Third</em> sentence end.</span>"))
    }

    @Test
    fun nestedInlineTagsBothCrossingSameBoundaryReopenOuterFirstAndCloseInnerFirst() {
        // <b> 包着 <i>，两个标签都跨在第一句和第二句之间——第一句结尾要先关 <i>（内层）
        // 再关 <b>（外层）；第二句开头要先开 <b>（外层）再开 <i>（内层）——和正常标签
        // 嵌套顺序完全一致，谁先闭、谁先开都不会交叉。
        val html = "<p>Alpha start. <b>Alpha <i>end. Beta start</i> continues</b> beta end.</p>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.sentenceEligibleParagraphs)
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.0\">Alpha start.</span>"))
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.1\"><b>Alpha <i>end.</i></b></span>"))
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.2\"><b><i>Beta start</i> continues</b> beta end.</span>"))
    }

    @Test
    fun eofUnclosedCrossingTagFallsBackToParagraphAnchorOnly() {
        // <em> 从第一句中间开始，一直到整个段落的末尾都没有找到真正的闭合标签（源 HTML 本身就没
        // 写完整）——这种情况下不去猜该在哪里补闭合，整段放弃句注入，段锚点仍然生效。
        val html = "<p>Fir<em>st. Second never closes</p>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.paragraphAnchors)
        assertEquals(0, result.sentenceEligibleParagraphs)
        assertFalse(result.html.contains("<span data-bn-anchor"))
    }

    @Test
    fun multipleIndependentCrossingTagsAreEachResolvedOnTheirOwn() {
        // 两个彼此不嵌套、各自跨自己那个边界的标签，互不影响，各自按自己的规则拆开
        val html = "<p>One <em>two. Three</em> four. <strong>Five. Six</strong> seven.</p>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.sentenceEligibleParagraphs)
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.0\">One <em>two.</em></span>"))
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.1\"><em>Three</em> four.</span>"))
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.2\"><strong>Five.</strong></span>"))
        assertTrue(result.html.contains("<span data-bn-anchor=\"c1.xhtml#0.3\"><strong>Six</strong> seven.</span>"))
    }

    @Test
    fun inlineTagWrappingMultipleWholeSentencesStillGetsSentenceSpans() {
        // <em> 把两句话整个包起来（没有跨在中间），span 可以安全地嵌套在 <em> 内部
        val html = "<p><em>Hello. World.</em></p>"
        val result = BilingualAnchorWriter.inject("c1.xhtml", html)
        assertEquals(1, result.sentenceEligibleParagraphs)
        assertTrue(result.html.contains("<em><span data-bn-anchor=\"c1.xhtml#0.0\">Hello.</span> <span data-bn-anchor=\"c1.xhtml#0.1\">World.</span></em>"))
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
