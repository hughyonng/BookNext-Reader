package com.booknext.app.ui.reader.epub

import com.booknext.app.ai.MiniJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BilingualReaderTest {
    @Test
    fun modeKeysAndLabels() {
        assertEquals(BilingualMode.ORIGINAL, BilingualMode.of("original"))
        assertEquals(BilingualMode.DUAL, BilingualMode.of("dual"))
        assertEquals(BilingualMode.ONLY_TRANSLATION, BilingualMode.of("only"))
        assertEquals(BilingualMode.ORIGINAL, BilingualMode.of(null))
        assertEquals(listOf("原文", "对照", "仅译文"), BilingualMode.entries.map { it.label })
    }

    @Test
    fun aiFirstBatchShowsAfterTwoParagraphs() {
        assertEquals(2, BilingualReader.AI_BATCH_SIZE)
    }

    @Test
    fun cancellationIsNotConvertedToTranslationFailure() = runBlocking {
        try {
            runCancellable<String> { throw CancellationException("cancelled") }
            throw AssertionError("CancellationException 应继续向外抛出")
        } catch (_: CancellationException) {
            // 期望：取消不是业务失败
        }
        val failure = runCancellable<String> { throw IllegalStateException("网络失败") }
        assertEquals("网络失败", failure.exceptionOrNull()?.message)
    }

    @Test
    fun collectScriptTargetsVisibleAndNextThirtyBlocks() {
        val js = BilingualReader.collectJs()
        assertTrue(js.contains("querySelectorAll(sel)"))
        assertTrue(js.contains("data-bn-key"))
        assertTrue(js.contains("slice(first,first+24)"))
    }

    @Test
    fun pageCollectorSeparatesCurrentAndNextScreen() {
        val js = BilingualReader.collectPagesJs()
        assertTrue(js.contains("current:current"))
        assertTrue(js.contains("next:next"))
        assertTrue(js.contains("hit(r,W,0,W*2,H)"))
        assertTrue(js.contains("hit(r,0,H,W,H*2)"))
        assertTrue(js.contains("view:anchor||page+'|0'"))
    }

    @Test
    fun applyScriptUsesAttributeAndNeverChangesOriginalText() {
        val js = BilingualReader.applyJs(BilingualMode.DUAL, mapOf("c1|2|abc" to "译文"))
        assertTrue(js.contains("data-bn-tr"))
        assertTrue(js.contains("content:attr(data-bn-tr)"))
        assertTrue(js.contains("user-select:none"))
        assertFalse(js.contains("el.textContent="))
        assertFalse(js.contains("el.innerText="))
    }

    @Test
    fun applyScriptUsesIndependentTranslationTypography() {
        val js = BilingualReader.applyJs(
            BilingualMode.DUAL,
            mapOf("c1|2|abc" to "译文"),
            fontScale = 1.0f,
            opacity = 0.8f,
            fontFamily = "serif",
            lineHeight = 1.6f,
            color = "blue",
        )
        assertTrue(js.contains("calc(1em * 1.0)"))
        assertTrue(js.contains("line-height:1.6"))
        assertTrue(js.contains("opacity:0.8"))
        assertTrue(js.contains("font-family:serif"))
        assertTrue(js.contains("color:#7890A2"))
    }

    @Test
    fun onlyTranslationModeAddsCssClass() {
        val js = BilingualReader.applyJs(BilingualMode.ONLY_TRANSLATION, emptyMap())
        assertTrue(js.contains("classList.add('bn-only')"))
        assertTrue(js.contains("html.bn-only"))
        assertTrue(js.contains("html.bn-only:not(.bn-unit-sentence) [data-bn-key]{font-size:0!important;}"))
        assertTrue(js.contains("html.bn-only:not(.bn-unit-sentence) [data-bn-key] *{display:none!important;}"))
        assertTrue("重复注入前先撤销 bn-only，再测量原文字号", js.contains("d.documentElement.classList.remove('bn-only');"))
    }

    @Test
    fun parsesEvaluateJavascriptDoubleEncodedJson() {
        val inner = """{"page":"c1.xhtml","paragraphs":[{"key":"c1|0|a","text":"Hello"},{"key":"","text":"bad"}]}"""
        val page = BilingualReader.parseCollected(MiniJson.quote(inner))
        assertNotNull(page)
        assertEquals("c1.xhtml", page!!.page)
        assertEquals(1, page.paragraphs.size)
        assertEquals("c1|0|a", page.paragraphs[0].key)
        assertEquals("Hello", page.paragraphs[0].text)
    }

    @Test
    fun parsesCurrentAndNextPageParagraphs() {
        val inner = """
            {"page":"c1.xhtml","view":"c1.xhtml#2",
             "current":[{"key":"c1|2|a","text":"Current"}],
             "next":[{"key":"c1|3|b","text":"Next"}]}
        """.trimIndent()
        val pages = BilingualReader.parseCollectedPages(MiniJson.quote(inner))
        assertEquals("c1.xhtml", pages?.page)
        assertEquals("c1.xhtml#2", pages?.view)
        assertEquals("Current", pages?.current?.single()?.text)
        assertEquals("Next", pages?.next?.single()?.text)
    }

    @Test
    fun invalidCollectResultIsIgnored() {
        assertEquals(null, BilingualReader.parseCollected(null))
        assertEquals(null, BilingualReader.parseCollected("null"))
        assertEquals(null, BilingualReader.parseCollected("\"not-json\""))
    }

    @Test
    fun prefetchPolicyLetsUserChooseMeteredNetwork() {
        assertFalse(BilingualReader.canPrefetch(BilingualPrefetch.OFF, connected = true, metered = false))
        assertTrue(BilingualReader.canPrefetch(BilingualPrefetch.WIFI, connected = true, metered = false))
        assertFalse(BilingualReader.canPrefetch(BilingualPrefetch.WIFI, connected = true, metered = true))
        assertTrue(BilingualReader.canPrefetch(BilingualPrefetch.ANY, connected = true, metered = true))
        assertFalse(BilingualReader.canPrefetch(BilingualPrefetch.ANY, connected = false, metered = false))
        assertEquals("仅 Wi-Fi", BilingualPrefetch.of("wifi").label)
        assertEquals(BilingualPrefetch.OFF, BilingualPrefetch.of("bad"))
    }

    @Test
    fun parsesNextChapterParagraphsAndSkipsNestedAndAsideText() {
        val html = """
            <html><body>
              <h1>Chapter Two</h1>
              <p>Hello &amp; welcome.</p>
              <div><p>Nested <em>inline</em> text.</p></div>
              <aside><p>Do not translate this.</p></aside>
              <ul><li>First item</li><li><p>Nested item</p></li></ul>
              <blockquote>Quote<br/>continued</blockquote>
            </body></html>
        """.trimIndent()
        val page = BilingualReader.parseChapterParagraphs("chapter2.xhtml", html)
        assertEquals(
            listOf(
                "Chapter Two",
                "Hello & welcome.",
                "Nested inline text.",
                "First item",
                "Nested item",
                "Quote continued",
            ),
            page.paragraphs.map { it.text },
        )
        assertTrue(page.paragraphs.all { it.key.startsWith("chapter2.xhtml|") && !it.key.contains("prefetch") })
        assertFalse(page.paragraphs.any { it.text.contains("Do not translate") })
    }

    @Test
    fun findsSelectedParagraphAndRejectsEmptyResult() {
        val p = BilingualReader.parseParagraph(
            MiniJson.quote("""{"key":"c1.xhtml|3|abc","text":"Hello","page":"c1.xhtml"}"""),
        )
        assertEquals("c1.xhtml|3|abc", p?.key)
        assertEquals("Hello", p?.text)
        assertNull(BilingualReader.parseParagraph("{}"))
        assertNull(BilingualReader.parseParagraph("null"))
        assertTrue(BilingualReader.findParagraphJs().contains("closest('[data-bn-key]')"))
    }

    @Test
    fun applyScriptReportsWhetherFirstVisibleParagraphStayedTheSame() {
        val js = BilingualReader.applyJs(BilingualMode.DUAL, emptyMap())
        assertTrue(js.contains("beforeKey"))
        assertTrue(js.contains("afterKey"))
        assertTrue(js.contains("same:beforeKey===afterKey"))
        assertTrue(js.contains("href:location.href"))
        assertTrue(js.contains("keyed:d.querySelectorAll('[data-bn-key]').length"))
        assertTrue(js.contains("withTr:d.querySelectorAll('[data-bn-tr]').length"))
    }

    @Test
    fun sentenceHashIsStableAndSensitiveToText() {
        // 和缓存行的 sourceHash 用同一份实现——同样的文本必须每次产出同样的哈希，不同文本必须不同。
        assertEquals(BilingualReader.sentenceHash("Hello."), BilingualReader.sentenceHash("Hello."))
        assertTrue(BilingualReader.sentenceHash("Hello.") != BilingualReader.sentenceHash("World."))
    }

    @Test
    fun sentenceCacheStaleWhenAnySourceHashDoesNotMatchCurrentText() {
        // 真机复现过的真实 bug：切句/锚点规则调整后，旧缓存按位置编号命中，但原文其实已经
        // 变了——这里必须判定为「不可信」，不能被当作缓存命中直接复用。
        val texts = listOf("First.", "Second.")
        val freshHashes = texts.map { BilingualReader.sentenceHash(it) }
        assertFalse(BilingualReader.sentenceCacheIsStale(freshHashes, texts))

        val staleHashes = listOf(BilingualReader.sentenceHash("Different first."), freshHashes[1])
        assertTrue(BilingualReader.sentenceCacheIsStale(staleHashes, texts))
        // 数量都对不上，必然视为不可信，不需要逐句比对。
        assertTrue(BilingualReader.sentenceCacheIsStale(listOf(freshHashes[0]), texts))
    }
}
