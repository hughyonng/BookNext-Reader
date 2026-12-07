package com.booknext.app.ui.reader.epub

import org.junit.Assert.assertTrue
import org.junit.Test

/** 仅译文模式不能只隐藏有译文的段落；还没译到的英文原文也要隐藏，用「翻译中…」占位 */
class BilingualOnlyTranslationTest {
    @Test fun onlyTranslationHidesEveryKeyedParagraph() {
        val js = BilingualReader.applyJs(BilingualMode.ONLY_TRANSLATION, emptyMap())
        assertTrue(js.contains("html.bn-only:not(.bn-unit-sentence) [data-bn-key]{font-size:0"))
        assertTrue(js.contains("[data-bn-key]:not([data-bn-tr])::after{content:'翻译中…'"))
    }
}
