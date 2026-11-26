package com.booknext.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** 长按菜单设置：拖动排序 */
class ReorderTest {
    @Test fun moveDownAndUp() {
        val l = listOf("a", "b", "c", "d")
        assertEquals(listOf("b", "c", "a", "d"), Reorder.move(l, 0, 2))
        assertEquals(listOf("d", "a", "b", "c"), Reorder.move(l, 3, 0))
    }

    @Test fun moveOutOfRangeReturnsSameList() {
        val l = listOf("a", "b")
        assertSame(l, Reorder.move(l, 0, 0))
        assertSame(l, Reorder.move(l, -1, 1))
        assertSame(l, Reorder.move(l, 0, 5))
        val empty = emptyList<String>()
        assertSame(empty, Reorder.move(empty, 0, 0))
    }

    @Test fun targetIndexRoundsByRowHeight() {
        // 每行 100 像素：拖 40 不换行，拖 60 换到下一行，往上拖 160 换到上两行
        assertEquals(2, Reorder.targetIndex(2, 40f, 100f, 7))
        assertEquals(3, Reorder.targetIndex(2, 60f, 100f, 7))
        assertEquals(0, Reorder.targetIndex(2, -160f, 100f, 7))
        // 夹在范围内
        assertEquals(6, Reorder.targetIndex(5, 900f, 100f, 7))
        assertEquals(0, Reorder.targetIndex(1, -900f, 100f, 7))
        // 还没量出行高、或者数字不对：不动
        assertEquals(3, Reorder.targetIndex(3, 500f, 0f, 7))
        assertEquals(3, Reorder.targetIndex(3, Float.NaN, 100f, 7))
        assertEquals(0, Reorder.targetIndex(3, 10f, 100f, 0))
    }
}
