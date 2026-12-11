package com.booknext.app.data.repository

import com.booknext.app.ai.KnowledgeChapterSourceKind
import org.junit.Assert.assertEquals
import org.junit.Test

class KnowledgeRankFusionTest {
    @Test
    fun overlappingResultWinsReciprocalRankFusion() {
        val shared = hit("shared")
        val ftsOnly = hit("fts")
        val denseOnly = hit("dense")
        val result = KnowledgeRankFusion.fuse(
            fts = listOf(shared, ftsOnly),
            dense = listOf(denseOnly, shared),
            limit = 3,
        )
        assertEquals("shared", result.first().passageId)
        assertEquals(3, result.size)
    }

    @Test
    fun weakDenseSignalDoesNotDisplaceStrongFtsTopHit() {
        val ftsTop = hit("fts-top")
        val denseTop = hit("dense-top")
        val result = KnowledgeRankFusion.fuse(
            fts = listOf(ftsTop),
            dense = listOf(denseTop),
            limit = 2,
        )
        assertEquals("fts-top", result.first().passageId)
    }

    private fun hit(id: String) = KnowledgePassageStoredHit(
        passageId = id,
        bookId = "book",
        stableChapterId = "chapter",
        chapterIndex = 0,
        chapterTitle = "第一章",
        sourceKind = KnowledgeChapterSourceKind.BODY,
        sourceHref = "chapter.xhtml",
        charStart = 0,
        charEnd = 10,
        score = 0.0,
    )
}
