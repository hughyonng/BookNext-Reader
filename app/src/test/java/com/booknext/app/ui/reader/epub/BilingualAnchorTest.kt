package com.booknext.app.ui.reader.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D6～D7 重新设计（阶段二）：锚点格式是数据层改造的基石，任何改动都必须保证这里全部通过
 * 才能继续往下走——句子切分、资源改写、渲染都依赖这套格式不变。
 */
class BilingualAnchorTest {

    @Test
    fun paragraphAnchorRoundTrips() {
        val s = BilingualAnchor.paragraph("chapter3.xhtml", 12)
        assertEquals("chapter3.xhtml#12", s)
        val parsed = BilingualAnchor.parseParagraph(s)
        assertEquals("chapter3.xhtml", parsed?.resourcePath)
        assertEquals(12, parsed?.blockIndex)
    }

    @Test
    fun sentenceAnchorRoundTrips() {
        val s = BilingualAnchor.sentence("chapter3.xhtml", 12, 3)
        assertEquals("chapter3.xhtml#12.3", s)
        val parsed = BilingualAnchor.parseSentence(s)
        assertEquals("chapter3.xhtml", parsed?.resourcePath)
        assertEquals(12, parsed?.blockIndex)
        assertEquals(3, parsed?.sentenceIndex)
        assertEquals(BilingualAnchor.ParagraphAnchor("chapter3.xhtml", 12), parsed?.paragraph())
    }

    @Test
    fun sentenceOfDerivesFromParagraphAnchor() {
        val p = BilingualAnchor.paragraph("c1.xhtml", 0)
        assertEquals("c1.xhtml#0.5", BilingualAnchor.sentenceOf(p, 5))
    }

    @Test
    fun sentenceAnchorIsNotAValidParagraphAnchor() {
        // 段锚点解析器不能误吞句锚点，否则两种数据会串到一起
        assertNull(BilingualAnchor.parseParagraph("c1.xhtml#1.2"))
        assertTrue(BilingualAnchor.isValidSentence("c1.xhtml#1.2"))
        assertFalse(BilingualAnchor.isValidParagraph("c1.xhtml#1.2"))
    }

    @Test
    fun paragraphAnchorIsNotAValidSentenceAnchor() {
        assertNull(BilingualAnchor.parseSentence("c1.xhtml#1"))
        assertTrue(BilingualAnchor.isValidParagraph("c1.xhtml#1"))
        assertFalse(BilingualAnchor.isValidSentence("c1.xhtml#1"))
    }

    @Test
    fun malformedAnchorsReturnNullInsteadOfThrowing() {
        assertNull(BilingualAnchor.parseParagraph("no-hash-here"))
        assertNull(BilingualAnchor.parseParagraph("c1.xhtml#abc"))
        assertNull(BilingualAnchor.parseSentence("c1.xhtml#12"))
        assertNull(BilingualAnchor.parseSentence("c1.xhtml#12.abc"))
        assertNull(BilingualAnchor.parseParagraph(""))
    }

    @Test(expected = IllegalArgumentException::class)
    fun paragraphRejectsEmptyResourcePath() {
        BilingualAnchor.paragraph("", 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun paragraphRejectsNegativeBlockIndex() {
        BilingualAnchor.paragraph("c1.xhtml", -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun sentenceRejectsNegativeSentenceIndex() {
        BilingualAnchor.sentence("c1.xhtml", 0, -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun paragraphRejectsResourcePathContainingHash() {
        BilingualAnchor.paragraph("c1.xhtml#frag", 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun sentenceOfRejectsInvalidParagraphAnchor() {
        BilingualAnchor.sentenceOf("not-an-anchor", 0)
    }
}
