package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-12-05 A7 复核修复新增：知识库调度的锚点排序——纯计算，不接调度器本身 */
class AnchorOrderTest {

    @Test fun currentChapterIsAlwaysFirst() {
        val order = AnchorOrder.orderedIndices(20, 15)
        assertEquals(15, order.first())
    }

    @Test fun resultIsFullPermutationOfAllIndices() {
        val order = AnchorOrder.orderedIndices(20, 15)
        assertEquals(20, order.size)
        assertEquals((0 until 20).toSet(), order.toSet())
    }

    @Test fun nearestRecapWindowComesRightAfterCurrentChapter() {
        val order = AnchorOrder.orderedIndices(30, 15)
        // 当前章15之后，紧跟最近10章（14..5，从近到远）
        assertEquals(listOf(15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5), order.take(11))
    }

    @Test fun earlierChaptersComeBeforeLaterChaptersWhenBothExist() {
        val order = AnchorOrder.orderedIndices(30, 15)
        // 窗口外更早的章节（4..0）应该排在"之后的章节"（16..29）前面
        val earlyPos = order.indexOf(0)
        val laterPos = order.indexOf(29)
        assertTrue("更早的章节应该优先于更晚的章节：早=$earlyPos 晚=$laterPos", earlyPos < laterPos)
    }

    @Test fun atBookStartThereIsNoEarlierChapterOnlyForwardOrder() {
        val order = AnchorOrder.orderedIndices(10, 0)
        assertEquals((0 until 10).toList(), order) // 从开头开始，天然就是顺序遍历
    }

    @Test fun atBookEndRecentWindowCoversAllPrecedingChapters() {
        val order = AnchorOrder.orderedIndices(5, 4)
        // 只有5章，当前章是最后一章：最近窗口直接覆盖到第0章，没有"之后"的章节
        assertEquals(listOf(4, 3, 2, 1, 0), order)
    }

    @Test fun currentChapterOutOfRangeIsClamped() {
        val tooHigh = AnchorOrder.orderedIndices(10, 999)
        assertEquals(9, tooHigh.first())
        val negative = AnchorOrder.orderedIndices(10, -5)
        assertEquals(0, negative.first())
    }

    @Test fun zeroOrNegativeTotalChaptersReturnsEmpty() {
        assertTrue(AnchorOrder.orderedIndices(0, 0).isEmpty())
        assertTrue(AnchorOrder.orderedIndices(-1, 0).isEmpty())
    }

    @Test fun noDuplicateIndicesInResult() {
        val order = AnchorOrder.orderedIndices(50, 25)
        assertEquals(order.size, order.toSet().size)
    }

    @Test fun nonContiguousChapterIndicesKeepSameAnchorPriority() {
        val order = AnchorOrder.orderedIndexValues(listOf(0, 2, 5, 9), 5)
        assertEquals(5, order.first())
        assertEquals(listOf(5, 2, 0, 9), order)
    }
}
