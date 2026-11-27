package com.booknext.app.ui.reader.epub

import com.booknext.app.ai.MiniJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 第 4 轮 C0：双语小样的纯逻辑（假译文、开关状态、脚本拼装、日志格式） */
class BilingualProbeTest {

    @Test
    fun fakeTranslationHasMarksIndexAndLength() {
        val t = BilingualProbe.fakeTranslation(0, "  Hello   world  ")!!
        assertTrue(t.startsWith(BilingualProbe.MARK + BilingualProbe.ASCII_MARK))
        assertTrue(t.contains("第 1 段"))
        // 多余空白合并后是 "Hello world"，11 个字
        assertTrue(t.contains("原文 11 字"))
        assertEquals("第 200 段", Regex("第 \\d+ 段").find(BilingualProbe.fakeTranslation(199, "x")!!)?.value)
    }

    @Test
    fun fakeTranslationDoesNotRepeatOriginal() {
        // 真实译文不会重复原文：假译文里不能带原文片段，否则正文里会多出一处一模一样的文字
        val original = "天下大势，分久必合，合久必分。"
        val t = BilingualProbe.fakeTranslation(3, original)!!
        assertFalse(t.contains("天下大势"))
    }

    @Test
    fun blankParagraphGetsNoTranslation() {
        assertNull(BilingualProbe.fakeTranslation(0, ""))
        assertNull(BilingualProbe.fakeTranslation(0, " \n\t\u00A0 "))
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeIndexIsRejected() {
        BilingualProbe.fakeTranslation(-1, "abc")
    }

    @Test
    fun collapsedLengthTreatsNbspAsSpace() {
        assertEquals(3, BilingualProbe.collapsedLength("a\u00A0\u00A0b"))
        assertEquals(0, BilingualProbe.collapsedLength(""))
    }

    @Test
    fun containsTranslationFindsEitherMark() {
        assertTrue(BilingualProbe.containsTranslation("……〔译〕……"))
        assertTrue(BilingualProbe.containsTranslation("xx BNTR yy"))
        assertFalse(BilingualProbe.containsTranslation("普通原文"))
        assertFalse(BilingualProbe.containsTranslation(null))
    }

    @Test
    fun modeKeysRoundTrip() {
        for (m in BilingualProbe.Mode.entries) assertEquals(m, BilingualProbe.Mode.of(m.key))
        assertEquals(BilingualProbe.Mode.OFF, BilingualProbe.Mode.of("没有这个"))
        assertEquals(BilingualProbe.Mode.OFF, BilingualProbe.Mode.of(null))
    }

    @Test
    fun stateKeyIgnoresOnlyTranslationWhenOff() {
        assertEquals("off|0", BilingualProbe.State(BilingualProbe.Mode.OFF, onlyTranslation = true).key)
        assertEquals("attr|1", BilingualProbe.State(BilingualProbe.Mode.ATTR, onlyTranslation = true).key)
        assertEquals("node|0", BilingualProbe.State(BilingualProbe.Mode.NODE).key)
    }

    @Test
    fun applyJsCarriesModeKeySelectorAndMarks() {
        val js = BilingualProbe.applyJs(BilingualProbe.State(BilingualProbe.Mode.NODE, onlyTranslation = true))
        assertTrue(js.contains("\"node\",true,\"node|1\""))
        assertTrue(js.contains(MiniJson.quote(BilingualProbe.BLOCK_SELECTOR)))
        assertTrue(js.contains(MiniJson.quote(BilingualProbe.MARK)))
        assertTrue(js.contains(MiniJson.quote(BilingualProbe.ASCII_MARK)))
        // 网页脚本里的假译文格式要和 Kotlin 这边一样
        assertTrue(js.contains("' 第 '+(n+1)+' 段 · 原文 '+len+' 字 · 双语对照测试用假译文'"))
        assertTrue(js.contains("function bnTxt("))
    }

    @Test
    fun applyJsOffNeverTurnsOnOnlyTranslation() {
        val js = BilingualProbe.applyJs(BilingualProbe.State(BilingualProbe.Mode.OFF, onlyTranslation = true))
        assertTrue(js.contains("\"off\",false,\"off|0\""))
    }

    @Test
    fun applyJsHasBalancedBrackets() {
        for (m in BilingualProbe.Mode.entries) for (only in listOf(false, true)) {
            assertBalanced(BilingualProbe.applyJs(BilingualProbe.State(m, only)))
        }
        assertBalanced(BilingualProbe.MARKS_DIAG_JS)
        assertBalanced(BilingualProbe.BN_TXT_FN)
        assertBalanced(BilingualProbe.BN_SKIP_FN)
    }

    @Test
    fun cssShowsAttributeAfterParagraphAndHidesOriginalOnlyInOnlyMode() {
        val css = BilingualProbe.CSS
        assertTrue(css.contains("[data-bn-tr]::after{content:attr(data-bn-tr);display:block"))
        assertTrue(css.contains("user-select:none"))
        assertTrue(css.contains("html.bn-only [data-bn-src]{display:none"))
    }

    @Test
    fun describeSkipsUnchangedPagesAndReportsErrors() {
        assertNull(BilingualProbe.describe(mapOf("skip" to 1L)))
        assertEquals("双语小样：出错 boom", BilingualProbe.describe(mapOf("err" to "boom")))
        assertEquals("双语小样：脚本没返回结果", BilingualProbe.describe(null))
    }

    @Test
    fun describeWritesFieldsTheTestScriptReads() {
        val line = BilingualProbe.describe(mapOf(
            "mode" to "attr", "only" to false, "n" to 220L, "removed" to 0L, "ms" to 37L, "page" to "ch1.xhtml",
            "moved" to "paged", "same" to true, "before" to "Chapter One", "after" to "Chapter One",
            "cross" to mapOf("sel" to false, "range" to false, "clean" to false, "body" to false),
        ))!!
        assertTrue(line.startsWith("双语小样：模式=attr 仅译文=false 段落=220 "))
        assertTrue(line.contains("用时=37ms"))
        assertTrue(line.contains("同段=true"))
        assertTrue(line.contains("选区含译文=false 范围含译文=false 去译文后含=false 正文textContent含=false"))
    }

    @Test
    fun describeMarksListsEachHighlight() {
        val line = BilingualProbe.describeMarks("重画后", mapOf(
            "n" to 1L, "boxes" to 2L, "page" to "ch1.xhtml", "key" to "node|0",
            "items" to listOf(mapOf("id" to "a1", "t" to "开篇第一句话", "d" to 0.0, "vis" to true)),
        ))
        assertEquals("划线核对（重画后）：双语=node|0 条数=1 框=2 网页=ch1.xhtml a1「开篇第一句话」偏差=0 屏幕内=true", line)
        assertEquals("划线核对（打开时）：出错 x", BilingualProbe.describeMarks("打开时", mapOf("err" to "x")))
        assertEquals("划线核对（打开时）：脚本没返回结果", BilingualProbe.describeMarks("打开时", null))
    }

    /** 粗查括号配对（跳过引号里的内容），防止拼脚本时少一个括号整段 JS 失效 */
    private fun assertBalanced(js: String) {
        val stack = ArrayDeque<Char>()
        var quote: Char? = null
        var i = 0
        var inRegexClass = false
        while (i < js.length) {
            val c = js[i]
            if (quote != null) {
                if (c == '\\') { i += 2; continue }
                if (c == quote) quote = null
            } else if (c == '\'' || c == '"') {
                quote = c
            } else if (c == '/' && i + 1 < js.length && js[i + 1] == '[') {
                // 正则里的 [ ... ] 不算括号
                inRegexClass = true
            } else if (inRegexClass) {
                if (c == ']') inRegexClass = false
            } else when (c) {
                '(', '[', '{' -> stack.addLast(c)
                ')' -> assertEquals('(', stack.removeLast())
                ']' -> assertEquals('[', stack.removeLast())
                '}' -> assertEquals('{', stack.removeLast())
            }
            i++
        }
        assertTrue("括号没配对：$stack", stack.isEmpty())
    }
}
