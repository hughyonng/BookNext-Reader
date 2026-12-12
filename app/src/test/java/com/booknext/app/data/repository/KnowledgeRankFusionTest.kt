package com.booknext.app.data.repository

import com.booknext.app.ai.KnowledgeChapterSourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun conservativeFusionFreezesFtsTopFive() {
        val fts = (1..7).map { hit("fts-$it") }
        val dense = (1..5).map { hit("dense-$it") }
        val result = KnowledgeRankFusion.fuseConservative(
            fts = fts,
            dense = dense,
            limit = 10,
        )

        assertEquals(fts.take(5).map { it.passageId }, result.take(5).map { it.passageId })
        assertEquals(listOf("dense-1", "dense-2"), result.slice(5..6).map { it.passageId })
        assertEquals(result.size, result.map { it.passageId }.distinct().size)
    }

    @Test
    fun conservativeFusionWithoutDenseIsPureFtsOrder() {
        val fts = (1..10).map { hit("fts-$it") }
        val result = KnowledgeRankFusion.fuseConservative(fts, emptyList(), limit = 5)

        assertEquals(fts.take(5).map { it.passageId }, result.map { it.passageId })
    }

    @Test
    fun conservativeFusionDenseSlotsCanBeDisabledOrExpanded() {
        val fts = (1..10).map { hit("fts-$it") }
        val dense = (1..4).map { hit("dense-$it") }

        val disabled = KnowledgeRankFusion.fuseConservative(
            fts = fts,
            dense = dense,
            limit = 10,
            denseSupplementSlots = 0,
        )
        val expanded = KnowledgeRankFusion.fuseConservative(
            fts = fts,
            dense = dense,
            limit = 10,
            denseSupplementSlots = 3,
        )

        assertTrue(disabled.drop(5).none { it.passageId.startsWith("dense-") })
        assertEquals(
            listOf("dense-1", "dense-2", "dense-3"),
            expanded.slice(5..7).map { it.passageId },
        )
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
