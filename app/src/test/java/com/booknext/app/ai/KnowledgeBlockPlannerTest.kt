package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeBlockPlannerTest {
    private fun chapters(n: Int) = (0 until n).map { BookChapter(it, "第${it + 1}章", "x".repeat(100)) }

    @Test
    fun blocksAreFixedAtTenChapters() {
        val blocks = KnowledgeBlockPlanner.blocks(chapters(21))
        assertEquals(listOf(10, 10, 1), blocks.map { it.chapters.size })
        assertEquals(10, blocks[1].startChapterIndex)
        assertEquals(19, blocks[1].endChapterIndex)
    }

    @Test
    fun customBlockSizeChangesBoundaries() {
        val blocks = KnowledgeBlockPlanner.blocks(chapters(31), blockSize = 15)
        assertEquals(listOf(15, 15, 1), blocks.map { it.chapters.size })
        assertEquals(listOf(0, 1, 2), blocks.map { it.blockIndex })
        assertEquals(15, blocks[1].startChapterIndex)
        assertEquals(29, blocks[1].endChapterIndex)
    }

    @Test
    fun missingChapterDoesNotShiftFollowingBlocks() {
        val source = chapters(21).filterNot { it.index == 3 }
        val blocks = KnowledgeBlockPlanner.blocks(source)
        assertEquals(listOf(0, 1, 2), blocks.map { it.blockIndex })
        assertEquals(10, blocks[1].startChapterIndex)
        assertEquals(19, blocks[1].endChapterIndex)
        assertEquals(20, blocks[2].startChapterIndex)
        assertEquals(20, blocks[2].endChapterIndex)
        assertEquals(9, blocks[0].chapters.size)
    }

    @Test
    fun currentBlockIsProcessedFirst() {
        val ordered = KnowledgeBlockPlanner.prioritizedBlocks(chapters(35), currentChapter = 21)
        assertEquals(2, ordered.first().blockIndex)
    }

    @Test
    fun spoilerGuardScansBackwardBeforeForward() {
        val ordered = KnowledgeBlockPlanner.prioritizedBlocks(chapters(50), currentChapter = 21, guardEnabled = true)
        assertEquals(listOf(2, 1, 0, 3, 4), ordered.map { it.blockIndex })
    }

    @Test
    fun batchesNeverCrossBlockBoundary() {
        val block = KnowledgeBlockPlanner.blocks(chapters(10)).single()
        val batches = KnowledgeBlockPlanner.batchesWithinBlock(block, maxChars = 250, maxChapters = 8)
        assertTrue(batches.all { batch -> batch.all { it.index in 0..9 } })
        assertEquals(5, batches.size)
    }
}
