package com.booknext.app.ui.reader.epub

import com.booknext.app.ai.MiniJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D6～D7 重新设计（阶段四）：句级采集/应用脚本的内容校验，和 [BilingualReaderTest] 对段级
 * collectJs/applyJs 的测法保持同一种风格（断言脚本字符串里含有关键片段/属性名，不是跑真实
 * WebView——这个项目没有为 JS 层搭 WebView 测试环境，和既有的段级测试策略一致）。
 */
class BilingualSentenceReaderTest {

    @Test
    fun unitModeKeysAndLabels() {
        assertEquals(BilingualUnitMode.PARAGRAPH, BilingualUnitMode.of("paragraph"))
        assertEquals(BilingualUnitMode.SENTENCE, BilingualUnitMode.of("sentence"))
        assertEquals(BilingualUnitMode.PARAGRAPH, BilingualUnitMode.of(null))
        assertEquals(BilingualUnitMode.PARAGRAPH, BilingualUnitMode.of("garbage"))
    }

    @Test
    fun collectScriptOnlyReadsSentenceAnchorsNotParagraphAnchors() {
        val js = BilingualSentenceReader.collectJs()
        assertTrue(js.contains("data-bn-anchor"))
        assertTrue(js.contains("isSentence"))
        // 必须用句锚点格式（#N.M）过滤，不能跟段锚点（#N）混用
        assertTrue(js.contains("\\d+\\.\\d+\$"))
        assertTrue(js.contains("paras[pAnchor]"))
    }

    @Test
    fun collectScriptNeverTouchesParagraphLevelAttribute() {
        // 句级采集绝不读/写段级用的 data-bn-key / data-bn-tr，两条通道必须完全独立
        val js = BilingualSentenceReader.collectJs()
        assertFalse(js.contains("data-bn-key"))
        assertFalse(js.contains("data-bn-tr"))
    }

    @Test
    fun applyScriptUsesIndependentAttributeAndStyleTagFromParagraphMode() {
        val js = BilingualSentenceReader.applyJs(BilingualMode.DUAL, mapOf("c1.xhtml#2.0" to "译文"))
        assertTrue(js.contains("data-bn-str"))
        assertTrue(js.contains("bn-c2-style"))
        // 绝不使用段级的属性名和样式 id，否则两条通道会互相顶替
        assertFalse(js.contains("data-bn-tr"))
        assertFalse(js.contains("bn-c1-style"))
        assertFalse(js.contains("el.textContent="))
        assertFalse(js.contains("el.innerText="))
    }

    @Test
    fun applyScriptSentenceCssIsInlineNotBlock() {
        // 句级译文应该跟在句子后面（inline），不是另起一行（block）——这是和段级排版的关键区别
        val js = BilingualSentenceReader.applyJs(BilingualMode.DUAL, emptyMap())
        assertTrue(js.contains("display:inline"))
        assertFalse(js.contains("display:block"))
    }

    @Test
    fun onlyTranslationModeHidesAnchorsWithoutSentenceTranslation() {
        val js = BilingualSentenceReader.applyJs(BilingualMode.ONLY_TRANSLATION, emptyMap())
        assertTrue(js.contains("classList.add('bn-only')"))
        assertTrue(js.contains("html.bn-only [data-bn-anchor]:not([data-bn-str])"))
    }

    @Test
    fun parsesCollectedSentencePageGroupedByParagraph() {
        val inner = """
            {"page":"c1.xhtml","paragraphs":[
              {"key":"c1.xhtml#0","text":"Hello. World.","sentences":[
                {"key":"c1.xhtml#0.0","text":"Hello."},
                {"key":"c1.xhtml#0.1","text":"World."}
              ]},
              {"key":"c1.xhtml#1","text":"bad","sentences":[]}
            ]}
        """.trimIndent()
        val page = BilingualSentenceReader.parseCollected(MiniJson.quote(inner))
        assertEquals("c1.xhtml", page!!.page)
        // 第二段 sentences 为空，必须被过滤掉（没有句子的「段」在句模式下没有意义）
        assertEquals(1, page.paragraphs.size)
        val p = page.paragraphs[0]
        assertEquals("c1.xhtml#0", p.key)
        assertEquals(2, p.sentences.size)
        assertEquals("c1.xhtml#0.0", p.sentences[0].key)
        assertEquals("Hello.", p.sentences[0].text)
        assertEquals("World.", p.sentences[1].text)
    }

    @Test
    fun parsesNullOrBlankAsNull() {
        assertNull(BilingualSentenceReader.parseCollected(null))
        assertNull(BilingualSentenceReader.parseCollected(""))
        assertNull(BilingualSentenceReader.parseCollected("null"))
    }

    @Test
    fun countAppliedJsCountsSentenceAttributeOnly() {
        val js = BilingualSentenceReader.countAppliedJs()
        assertTrue(js.contains("data-bn-str"))
        assertFalse(js.contains("data-bn-tr"))
    }

    // ── 下一页预翻：collectPagesJs / parseCollectedPages ──────────────────────

    @Test
    fun collectPagesScriptBucketsCurrentAndNextBySentenceAnchorOnly() {
        // 和段级的 collectPagesJs 结构照抄（current/next 两桶 + 横竖屏判断），但按句锚点
        // 分类、再按父段锚点分组——不应该出现段级专用的 data-bn-key 临时写回逻辑。
        val js = BilingualSentenceReader.collectPagesJs()
        assertTrue(js.contains("data-bn-anchor"))
        assertTrue(js.contains("isSentence"))
        assertTrue(js.contains("isParagraphAnchor"))
        assertTrue(js.contains("curParas"))
        assertTrue(js.contains("nextParas"))
        assertFalse(js.contains("data-bn-key"))
        assertTrue(js.contains("horizontal"))
    }

    @Test
    fun parsesCollectedPagesIntoCurrentAndNextGroupedByParagraph() {
        val inner = """
            {"page":"c1.xhtml","view":"c1.xhtml#0",
             "current":[
               {"key":"c1.xhtml#0","text":"Hello. World.","sentences":[
                 {"key":"c1.xhtml#0.0","text":"Hello."},
                 {"key":"c1.xhtml#0.1","text":"World."}
               ]}
             ],
             "next":[
               {"key":"c1.xhtml#1","text":"Next sentence.","sentences":[
                 {"key":"c1.xhtml#1.0","text":"Next sentence."}
               ]},
               {"key":"c1.xhtml#2","text":"empty","sentences":[]}
             ]}
        """.trimIndent()
        val pages = BilingualSentenceReader.parseCollectedPages(MiniJson.quote(inner))
        assertEquals("c1.xhtml", pages!!.page)
        assertEquals("c1.xhtml#0", pages.view)
        assertEquals(1, pages.current.size)
        assertEquals(2, pages.current[0].sentences.size)
        // next 里没有句子的段必须被过滤掉，和 parseCollected 对单页的过滤规则一致
        assertEquals(1, pages.next.size)
        assertEquals("c1.xhtml#1", pages.next[0].key)
    }

    @Test
    fun parsesCollectedPagesNullOrBlankAsNull() {
        assertNull(BilingualSentenceReader.parseCollectedPages(null))
        assertNull(BilingualSentenceReader.parseCollectedPages(""))
        assertNull(BilingualSentenceReader.parseCollectedPages("null"))
    }
}
