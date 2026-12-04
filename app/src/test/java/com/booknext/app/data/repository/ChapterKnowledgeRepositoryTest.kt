package com.booknext.app.data.repository

import com.booknext.app.ai.CharacterMerger
import com.booknext.app.data.local.db.ChapterLayerSummaryEntity
import com.booknext.app.data.local.db.ChapterSummaryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B5：前情提要材料组装的纯函数测试——优先用分层摘要，分层摘要没覆盖到的尾部用逐章摘要补上。
 * 两个参数都假设已经按阅读进度过滤过（调用方传 *UpTo 查出来的结果），这里只测组装逻辑本身。
 */
class ChapterKnowledgeRepositoryTest {

    @Test
    fun noLayersUsesRawChapterSummariesOnly() {
        val summaries = listOf(
            ChapterSummaryEntity("book1", 0, "第一章摘要"),
            ChapterSummaryEntity("book1", 1, "第二章摘要"),
        )
        val material = ChapterKnowledgeRepository.assembleRecapMaterial(emptyList(), summaries)
        assertEquals(listOf("第一章摘要", "第二章摘要"), material)
    }

    @Test
    fun layersCoverEverythingNoTrailingChapters() {
        val layers = listOf(ChapterLayerSummaryEntity("book1", 0, 0, 29, "第1~30章综合摘要"))
        val summaries = (0..29).map { ChapterSummaryEntity("book1", it, "第${it}章摘要") }
        val material = ChapterKnowledgeRepository.assembleRecapMaterial(layers, summaries)
        assertEquals(listOf("第1~30章综合摘要"), material)
    }

    @Test
    fun trailingChaptersNotYetLayeredAreAppendedAfterLayers() {
        val layers = listOf(ChapterLayerSummaryEntity("book1", 0, 0, 29, "第1~30章综合摘要"))
        val summaries = (0..32).map { ChapterSummaryEntity("book1", it, "第${it}章摘要") } // 31~32 还没攒够一层
        val material = ChapterKnowledgeRepository.assembleRecapMaterial(layers, summaries)
        assertEquals(listOf("第1~30章综合摘要", "第30章摘要", "第31章摘要", "第32章摘要"), material)
    }

    @Test
    fun layersOrderedByLayerIndexEvenIfInputUnordered() {
        val layers = listOf(
            ChapterLayerSummaryEntity("book1", 1, 30, 59, "第二层"),
            ChapterLayerSummaryEntity("book1", 0, 0, 29, "第一层"),
        )
        val material = ChapterKnowledgeRepository.assembleRecapMaterial(layers, emptyList())
        assertEquals(listOf("第一层", "第二层"), material)
    }

    @Test
    fun trailingChaptersOrderedByChapterIndexEvenIfInputUnordered() {
        val summaries = listOf(
            ChapterSummaryEntity("book1", 1, "第二章"),
            ChapterSummaryEntity("book1", 0, "第一章"),
        )
        val material = ChapterKnowledgeRepository.assembleRecapMaterial(emptyList(), summaries)
        assertEquals(listOf("第一章", "第二章"), material)
    }

    @Test
    fun emptyInputsReturnEmptyMaterial() {
        assertTrue(ChapterKnowledgeRepository.assembleRecapMaterial(emptyList(), emptyList()).isEmpty())
    }

    // ── combineKnownEntities（B8，人物+地点拼成防剧透用的已知实体表） ──

    private fun character(name: String, firstChapter: Int) = CharacterMerger.MergedCharacter(
        name = name, appearances = 1, firstChapter = firstChapter, lastChapter = firstChapter, notes = emptyList(),
    )

    private fun place(name: String, firstChapter: Int) = CharacterMerger.MergedName(name, firstChapter, 1)

    @Test
    fun combineKnownEntitiesIncludesBothCharactersAndPlaces() {
        val result = ChapterKnowledgeRepository.combineKnownEntities(
            listOf(character("韩立", 0)), listOf(place("七玄门", 0)),
        )
        assertEquals(setOf("韩立", "七玄门"), result.map { it.name }.toSet())
    }

    @Test
    fun combineKnownEntitiesPreservesFirstChapterFromEachSide() {
        val result = ChapterKnowledgeRepository.combineKnownEntities(
            listOf(character("南宫婉", 5)), listOf(place("乱星海", 12)),
        )
        assertEquals(5, result.first { it.name == "南宫婉" }.firstChapter)
        assertEquals(12, result.first { it.name == "乱星海" }.firstChapter)
    }

    @Test
    fun combineKnownEntitiesOnEmptyInputsReturnsEmpty() {
        assertTrue(ChapterKnowledgeRepository.combineKnownEntities(emptyList(), emptyList()).isEmpty())
    }
}
