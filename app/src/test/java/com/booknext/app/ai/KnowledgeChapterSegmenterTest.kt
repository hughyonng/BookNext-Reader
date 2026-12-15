package com.booknext.app.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeChapterSegmenterTest {
    @Test
    fun splitsLongChapterAtSentenceBoundariesWithoutChangingBytes() {
        val text = (1..500).joinToString("") { "第${it}段有完整句子。" }
        val chapter = BookChapter(3, "长章", text)
        val plan = KnowledgeChapterSegmenter.plan(chapter, FakeGenerator(perChapterTokens = 1_000))
        assertTrue(plan.requiresSplit)
        assertTrue(plan.segments.size > 1)
        assertEquals(text, plan.segments.joinToString("") { it.text })
        assertTrue(plan.segments.dropLast(1).all { it.text.endsWith("。") })
    }

    @Test
    fun mergesEventsAndEntitiesBackToOriginalChapter() {
        val chapter = BookChapter(8, "长章", "甲。")
        val plan = KnowledgeChapterSegmentPlan(
            original = chapter,
            segments = listOf(chapter.copy(index = 0), chapter.copy(index = 1)),
        )
        val first = KnowledgeChapterDraft(
            chapterIndex = 0,
            summary = "前半章",
            summaryEvidence = "",
            events = listOf(KnowledgeEvidenceCandidate("同一事件", participants = listOf("甲"))),
            characters = listOf(KnowledgeNamedDraft("甲", "主角", "甲")),
            places = emptyList(),
            factions = emptyList(),
            items = listOf(KnowledgeNamedDraft("信物", "关键线索", "信物")),
        )
        val second = KnowledgeChapterDraft(
            chapterIndex = 1,
            summary = "后半章",
            summaryEvidence = "",
            events = listOf(KnowledgeEvidenceCandidate("同一事件", participants = listOf("乙"))),
            characters = listOf(KnowledgeNamedDraft("甲", aliases = listOf("阿甲"), note = "", evidence = "阿甲")),
            places = emptyList(),
            factions = emptyList(),
            items = emptyList(),
        )
        val merged = KnowledgeChapterSegmentMerger.merge(plan, listOf(first, second))
        assertEquals(8, merged?.chapterIndex)
        assertEquals("前半章；后半章", merged?.summary)
        assertEquals(listOf("甲", "乙"), merged?.events?.single()?.participants)
        assertEquals(listOf("甲"), merged?.characters?.map { it.name })
        assertTrue(merged?.characters?.single()?.aliases?.contains("阿甲") == true)
        assertNull(KnowledgeChapterSegmentMerger.merge(plan, emptyList()))
    }

    @Test
    fun rebasesEntityOffsetsToOriginalChapterCoordinates() {
        val original = BookChapter(7, "长章", "甲。乙。")
        val plan = KnowledgeChapterSegmentPlan(
            original = original,
            segments = listOf(original.copy(index = 0, text = "甲。"), original.copy(index = 1, text = "乙。")),
            segmentStarts = listOf(0, 2),
        )
        val rebased = plan.rebaseDraft(
            KnowledgeChapterDraft(
                chapterIndex = 1,
                summary = "乙",
                summaryEvidence = "",
                events = emptyList(),
                characters = listOf(
                    KnowledgeNamedDraft("乙", "", "乙", charStart = 0, charEnd = 1),
                ),
                places = emptyList(),
                factions = emptyList(),
                items = emptyList(),
            ),
            segmentIndex = 1,
        )
        assertEquals(2L, rebased.characters.single().charStart)
        assertEquals(3L, rebased.characters.single().charEnd)
    }

    @Test
    fun sharedAliasWithoutIdentityEvidenceKeepsPeopleSeparate() {
        val plan = KnowledgeChapterSegmentPlan(BookChapter(0, "章", "甲"), listOf(BookChapter(0, "章", "甲")))
        val first = KnowledgeChapterDraft(
            chapterIndex = 0,
            summary = "",
            summaryEvidence = "",
            events = emptyList(),
            characters = listOf(
                KnowledgeNamedDraft("小阳", "", "小阳", aliases = listOf("阳哥")),
            ),
            places = emptyList(),
            factions = emptyList(),
            items = emptyList(),
        )
        val second = first.copy(
            characters = listOf(
                KnowledgeNamedDraft("洛小阳", "", "洛小阳", aliases = listOf("小阳")),
            ),
        )
        val merged = KnowledgeChapterSegmentMerger.merge(plan, listOf(first, second))
        assertEquals(2, merged?.characters?.size)
        assertEquals((first.characters + second.characters).map { it.name }.toSet(), merged?.characters?.map { it.name }?.toSet())
    }

    private class FakeGenerator(private val perChapterTokens: Int) : TextGenerator {
        override val label = "fake"
        override val cacheTag = "fake"
        override val knowledgeOutputTokensPerChapter: Int = perChapterTokens
        override val inputCharLimit: Int = 12_000
        override fun stream(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiChunk> = flow { emit(AiChunk.Done) }
    }
}
