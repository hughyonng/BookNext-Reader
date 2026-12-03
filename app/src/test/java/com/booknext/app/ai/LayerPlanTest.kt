package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** B5：分层方案的纯函数测试（怎么分层、哪些层材料凑齐了）。 */
class LayerPlanTest {

    // ── layerSizeFor：按量级决定分不分层、每层多少章 ──

    @Test fun epicAlwaysLayers() {
        assertEquals(LayerPlan.EPIC_LAYER_SIZE, LayerPlan.layerSizeFor(BookScale.EPIC, 301))
        assertEquals(LayerPlan.EPIC_LAYER_SIZE, LayerPlan.layerSizeFor(BookScale.EPIC, 5000))
    }

    @Test fun regularNeverLayers() {
        assertNull(LayerPlan.layerSizeFor(BookScale.REGULAR, 50))
        assertNull(LayerPlan.layerSizeFor(BookScale.REGULAR, 1))
    }

    @Test fun mediumLayersOnlyAboveThreshold() {
        assertNull(LayerPlan.layerSizeFor(BookScale.MEDIUM, LayerPlan.MEDIUM_LAYER_THRESHOLD))
        assertEquals(LayerPlan.MEDIUM_LAYER_SIZE, LayerPlan.layerSizeFor(BookScale.MEDIUM, LayerPlan.MEDIUM_LAYER_THRESHOLD + 1))
    }

    @Test fun mediumLayerSizeIsSmallerThanEpic() {
        assertTrue(LayerPlan.MEDIUM_LAYER_SIZE < LayerPlan.EPIC_LAYER_SIZE)
    }

    // ── chunks：按固定大小切连续区间 ──

    @Test fun chunksExactMultiple() {
        val chunks = LayerPlan.chunks(60, 30)
        assertEquals(2, chunks.size)
        assertEquals(0..29, chunks[0])
        assertEquals(30..59, chunks[1])
    }

    @Test fun chunksWithRemainderLastChunkIsSmaller() {
        val chunks = LayerPlan.chunks(65, 30)
        assertEquals(3, chunks.size)
        assertEquals(0..29, chunks[0])
        assertEquals(30..59, chunks[1])
        assertEquals(60..64, chunks[2]) // 最后一层不满 30 章
    }

    @Test fun chunksSmallerThanOneLayer() {
        val chunks = LayerPlan.chunks(10, 30)
        assertEquals(1, chunks.size)
        assertEquals(0..9, chunks[0])
    }

    @Test fun chunksOnZeroOrNegativeReturnsEmpty() {
        assertTrue(LayerPlan.chunks(0, 30).isEmpty())
        assertTrue(LayerPlan.chunks(-5, 30).isEmpty())
        assertTrue(LayerPlan.chunks(60, 0).isEmpty())
    }

    // ── layersFor：组合 layerSizeFor + chunks ──

    @Test fun layersForRegularIsEmpty() {
        assertTrue(LayerPlan.layersFor(BookScale.REGULAR, 50).isEmpty())
    }

    @Test fun layersForMediumBelowThresholdIsEmpty() {
        assertTrue(LayerPlan.layersFor(BookScale.MEDIUM, 100).isEmpty())
    }

    @Test fun layersForMediumAboveThresholdChunksBySize() {
        val layers = LayerPlan.layersFor(BookScale.MEDIUM, 200)
        assertEquals(10, layers.size) // 200 / 20
        assertEquals(0..19, layers[0])
        assertEquals(180..199, layers[9])
    }

    @Test fun layersForEpicChunksBy30() {
        val layers = LayerPlan.layersFor(BookScale.EPIC, 2443) // 凡人修仙传真实章节数附近量级
        assertEquals(82, layers.size) // ceil(2443/30)
        assertEquals(0..29, layers.first())
        assertEquals(2430..2442, layers.last())
    }

    // ── readyRanges：这一层要用到的每一章摘要都已经抽完才算凑齐材料 ──

    @Test fun readyRangeRequiresEveryChapterInRange() {
        val ranges = listOf(0..29, 30..59)
        val summarized = (0..29).toSet() + (30..58).toSet() // 第二层缺第 59 章
        val ready = LayerPlan.readyRanges(ranges, summarized)
        assertEquals(listOf(0..29), ready)
    }

    @Test fun readyRangeAllCoveredReturnsAll() {
        val ranges = listOf(0..29, 30..59)
        val summarized = (0..59).toSet()
        assertEquals(ranges, LayerPlan.readyRanges(ranges, summarized))
    }

    @Test fun readyRangeNoneCoveredReturnsEmpty() {
        val ranges = listOf(0..29)
        assertTrue(LayerPlan.readyRanges(ranges, emptySet()).isEmpty())
    }
}
