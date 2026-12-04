package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** B2：行格式解析——容错（装饰符、坏行）+ 2026-12-05 新增的 sawCharsLine/charsExplicitlyEmpty 识别 */
class ExtractPromptsTest {

    @Test fun parsesAllSixCategories() {
        val raw = """
            SUMMARY: 这一章讲的事
            EVENT: 事件一
            CHARS: 韩立｜主角
            PLACES: 青牛镇
            FACTIONS: 七玄门
            ITEMS: 青竹蜂云剑｜法宝
        """.trimIndent()
        val e = ExtractPrompts.parse(raw)
        assertEquals("这一章讲的事", e.summary)
        assertEquals(listOf("事件一"), e.events)
        assertEquals(listOf(ExtractPrompts.NamedNote("韩立", "主角")), e.characters)
        assertEquals(listOf("青牛镇"), e.places)
        assertEquals(listOf("七玄门"), e.factions)
        assertEquals(listOf(ExtractPrompts.NamedNote("青竹蜂云剑", "法宝")), e.items)
        assertFalse(e.isEmpty)
    }

    @Test fun ignoresDecorationAndUnrecognizedLines() {
        val raw = """
            好的，我来帮你整理：
            **SUMMARY:** 加粗装饰的摘要
            - CHARS: 韩立｜主角
            1. EVENT: 编号列表里的事件
            这是一句模型多余的寒暄
        """.trimIndent()
        val e = ExtractPrompts.parse(raw)
        assertEquals("加粗装饰的摘要", e.summary)
        assertEquals(listOf(ExtractPrompts.NamedNote("韩立", "主角")), e.characters)
        assertEquals(listOf("编号列表里的事件"), e.events)
        assertEquals(0, e.droppedLines) // 寒暄和不认识的行直接忽略，不计入坏行
    }

    @Test fun onlyColonFollowedByEmptyContentCountsAsDroppedLine() {
        val raw = "SUMMARY: \nEVENT: 事件一"
        val e = ExtractPrompts.parse(raw)
        assertEquals(1, e.droppedLines) // 认出了 SUMMARY 前缀但内容是空的，算一行坏行
        assertEquals("", e.summary)
        assertEquals(listOf("事件一"), e.events)
    }

    @Test fun emptyRawTextProducesEmptyExtraction() {
        val e = ExtractPrompts.parse("")
        assertTrue(e.isEmpty)
        assertEquals(0, e.droppedLines)
        assertFalse(e.sawCharsLine)
    }

    @Test fun charsLineWithNameAndNoteSplitsOnPipe() {
        val e = ExtractPrompts.parse("CHARS: 厉飞雨｜厉师兄，抽髓丸患者及护法弟子")
        assertEquals(1, e.characters.size)
        assertEquals("厉飞雨", e.characters[0].name)
        assertEquals("厉师兄，抽髓丸患者及护法弟子", e.characters[0].note)
    }

    @Test fun charsLineWithoutPipeTreatsWholeContentAsName() {
        val e = ExtractPrompts.parse("CHARS: 韩立")
        assertEquals(1, e.characters.size)
        assertEquals("韩立", e.characters[0].name)
        assertEquals("", e.characters[0].note)
    }

    // ── 2026-12-05 A7 复核修复新增：CHARS 行的"漏写"和"明确表示为空"要能区分 ──

    @Test fun charsLinePresentWithContentSetsSawCharsLineButNotExplicitlyEmpty() {
        val e = ExtractPrompts.parse("SUMMARY: 摘要\nCHARS: 韩立｜主角")
        assertTrue(e.sawCharsLine)
        assertFalse(e.charsExplicitlyEmpty)
        assertEquals(1, e.characters.size)
    }

    @Test fun charsLineExplicitlyNoneSetsBothFlagsAndNoCharacters() {
        val e = ExtractPrompts.parse("SUMMARY: 摘要\nCHARS: 无")
        assertTrue(e.sawCharsLine)
        assertTrue(e.charsExplicitlyEmpty)
        assertTrue(e.characters.isEmpty())
    }

    @Test fun charsLineExplicitlyNoneRecognizesSeveralWordings() {
        for (token in listOf("无", "没有", "none", "NONE", "N/A", "n/a")) {
            val e = ExtractPrompts.parse("CHARS: $token")
            assertTrue("应该识别为明确表示为空：$token", e.charsExplicitlyEmpty)
            assertTrue(e.characters.isEmpty())
        }
    }

    @Test fun missingCharsLineEntirelyDoesNotSetSawCharsLine() {
        // 模型完全没提到人物这一行（大概率是漏写了整行格式），不能当成"确认为空"
        val e = ExtractPrompts.parse("SUMMARY: 摘要\nEVENT: 事件一")
        assertFalse(e.sawCharsLine)
        assertFalse(e.charsExplicitlyEmpty)
        assertTrue(e.characters.isEmpty())
    }

    @Test fun charsLineWithEmptyContentAfterColonCountsAsDroppedNotExplicitlyEmpty() {
        // "CHARS: "后面什么都没写——这违反了提示词里"没有就不写那一行"的要求，更像格式失误，
        // 不等同于模型主动写"无"表示确认为空
        val e = ExtractPrompts.parse("CHARS: ")
        assertTrue(e.sawCharsLine)
        assertFalse(e.charsExplicitlyEmpty)
        assertEquals(1, e.droppedLines)
    }
}
