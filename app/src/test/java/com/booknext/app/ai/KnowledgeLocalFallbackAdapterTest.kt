package com.booknext.app.ai

import com.booknext.app.data.local.db.KnowledgeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeLocalFallbackAdapterTest {
    @Test
    fun legacyExtractionBecomesCountableBasicV2Draft() {
        val source = "韩立走进山洞，看见石桌上放着一枚青色玉简。"
        val draft = KnowledgeLocalFallbackAdapter.chapterDraft(
            chapterIndex = 7,
            source = source,
            extraction = ExtractPrompts.ChapterExtraction(
                summary = "韩立在山洞中发现了石桌上的青色玉简。",
                events = listOf("韩立走进山洞"),
                characters = listOf(ExtractPrompts.NamedNote("韩立", "主角")),
                places = listOf("山洞"),
                factions = emptyList(),
                items = listOf(ExtractPrompts.NamedNote("青色玉简", "线索")),
            ),
        )

        assertNotNull(draft)
        draft!!
        assertEquals("韩立在山洞中发现了石桌上的青色玉简。", draft.summary)
        assertEquals(listOf("韩立"), draft.characters.map { it.name })
        assertEquals(listOf("山洞"), draft.places.map { it.name })
        assertEquals(listOf("青色玉简"), draft.items.map { it.name })
        assertEquals(1, draft.events.size)
        assertTrue(draft.characters.all { it.knowledgeType == KnowledgeType.LOCAL_FALLBACK.name })
        assertTrue(draft.events.all { it.knowledgeType == KnowledgeType.LOCAL_FALLBACK.name })
    }

    @Test
    fun missingNamesAndUnanchoredEventsAreDroppedWithoutFailingChapter() {
        val draft = KnowledgeLocalFallbackAdapter.chapterDraft(
            chapterIndex = 8,
            source = "韩立继续赶路。",
            extraction = ExtractPrompts.ChapterExtraction(
                summary = "韩立继续沿着山路向前赶路，没有停留。",
                events = listOf("一件原文中完全不存在的事件"),
                characters = listOf(
                    ExtractPrompts.NamedNote("韩立"),
                    ExtractPrompts.NamedNote("不存在的人"),
                ),
            ),
        )

        assertNotNull(draft)
        assertEquals(listOf("韩立"), draft!!.characters.map { it.name })
        assertTrue(draft.events.isEmpty())
    }
}
