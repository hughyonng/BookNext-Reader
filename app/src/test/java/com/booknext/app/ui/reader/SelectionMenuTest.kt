package com.booknext.app.ui.reader

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import com.booknext.app.data.local.db.AnnotationEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionMenuTest {
    @Test fun defaultOrderAndNewActionsAppended() {
        assertEquals(
            listOf("copy", "para", "translate", "ai", "tts", "quote", "note", "retranslate"),
            SelectionMenuPrefs.parseOrder(null).map { it.key },
        )
        assertEquals(
            listOf("复制", "选中本段", "翻译", "AI解读", "朗读", "收藏（金句卡片）", "批注（写想法）"),
            MenuAction.defaultOrder.filter { it !in MenuAction.defaultHidden }.map { it.label },
        )
        val o = SelectionMenuPrefs.parseOrder("tts,copy,bogus,copy")
        assertEquals(MenuAction.TTS, o[0])
        assertEquals(MenuAction.COPY, o[1])
        assertEquals(MenuAction.entries.size, o.size)
    }

    @Test fun styleCycles() {
        assertEquals(MarkKind.UNDERLINE, MarkKind.HIGHLIGHT.next())
        assertEquals(MarkKind.WAVY, MarkKind.UNDERLINE.next())
        assertEquals(MarkKind.HIGHLIGHT, MarkKind.WAVY.next())
        assertEquals(MarkKind.HIGHLIGHT, MarkKind.of("note"))
        assertEquals(MarkKind.WAVY, MarkKind.of("wavy"))
    }

    @Test fun colorsAndLabels() {
        assertEquals(4, HighlightStyles.COLORS.size)
        val a = AnnotationEntity("1", "b", "{}", "wavy", color = HighlightStyles.GREEN.color)
        assertEquals("green", HighlightStyles.colorOf(a).key)
        assertTrue(HighlightStyles.of(a).label.contains("波浪线"))
        val legacy = AnnotationEntity("2", "b", "x", "underline", color = 0xFFB3422E.toInt())
        assertEquals(HighlightStyles.UNDERLINE, HighlightStyles.of(legacy))
        assertEquals("AI 解读", HighlightStyles.noteLabel(a.copy(source = "ai")))
        assertEquals("想法", HighlightStyles.noteLabel(a))
    }

    @Test fun menuGoesAboveOrBelow() {
        val container = IntSize(1000, 2000)
        val menu = IntSize(600, 300)
        // 上方放得下：在选区上方
        val above = menuOffset(Rect(400f, 1000f, 600f, 1050f), menu, container, 16f, 20f, 48f)
        assertEquals(1000 - 20 - 300, above.y)
        assertEquals(200, above.x)
        // 选区在顶部：放到下方
        val below = menuOffset(Rect(400f, 100f, 600f, 150f), menu, container, 16f, 20f, 48f)
        assertEquals(170, below.y)
        // 靠右边：不出屏幕
        val right = menuOffset(Rect(950f, 1000f, 990f, 1050f), menu, container, 16f, 20f, 48f)
        assertEquals(1000 - 600 - 16, right.x)
    }
}

class TtsChunksTest {
    @Test fun splitsBySentence() {
        val t = "第一句话写得比较长一些，超过二十个字才会切开。第二句也同样写得比较长一些才能单独成段！短句。"
        val c = TtsChunks.split(t, 600)
        // 太短的句子会和后面的拼在一起；最后剩下的短句单独一段
        assertEquals(3, c.size)
        assertTrue(c[0].endsWith("。"))
        assertTrue(c[1].endsWith("！"))
        assertEquals("短句。", c[2])
        assertEquals(t, c.joinToString(""))
    }

    @Test fun longTextCut() {
        val c = TtsChunks.split("字".repeat(1500), 600)
        assertEquals(3, c.size)
        assertTrue(c.all { it.length <= 600 })
    }
}
