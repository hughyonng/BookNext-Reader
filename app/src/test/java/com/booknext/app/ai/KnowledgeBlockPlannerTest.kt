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
    fun currentBlockIsProcessedFirst() {
        val ordered = KnowledgeBlockPlanner.prioritizedBlocks(chapters(35), currentChapter = 21)
        assertEquals(2, ordered.first().blockIndex)
    }

    @Test
    fun batchesNeverCrossBlockBoundary() {
        val block = KnowledgeBlockPlanner.blocks(chapters(10)).single()
        val batches = KnowledgeBlockPlanner.batchesWithinBlock(block, maxChars = 250, maxChapters = 8)
        assertTrue(batches.all { batch -> batch.all { it.index in 0..9 } })
        assertEquals(5, batches.size)
    }
}
