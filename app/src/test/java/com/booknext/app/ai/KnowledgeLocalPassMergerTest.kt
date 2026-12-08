package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeLocalPassMergerTest {
    @Test
    fun mergeKeepsSummaryAddsMissingEntitiesAndDeduplicatesAliasesAndEvents() {
        val first = chapter(
            summary = "林风拜入青云宗。",
            characters = listOf(named("林风", aliases = emptyList())),
        )
        val second = chapter(
            summary = "",
            characters = listOf(named("林风", aliases = listOf("小林"))),
            places = listOf(named("青云宗")),
            factions = listOf(named("青云宗")),
            items = listOf(named("青灵剑")),
        )
        val event = KnowledgeEvidenceCandidate(
            quote = "林风拜入青云宗",
            text = "林风加入青云宗",
            participants = listOf("林风"),
        )
        val third = chapter(
            summary = "",
            events = listOf(
                event,
                event.copy(
                    text = "林风成为青云宗弟子",
                    participants = listOf("林风", "张师兄"),
                ),
            ),
        )

        val merged = KnowledgeLocalPassMerger.merge(listOf(first, second, third))

        assertEquals("林风拜入青云宗。", merged.summary)
        assertEquals(listOf("小林"), merged.characters.single().aliases)
        assertEquals("青云宗", merged.places.single().name)
        assertEquals("青云宗", merged.factions.single().name)
        assertEquals("青灵剑", merged.items.single().name)
        assertEquals(1, merged.events.size)
        assertEquals(listOf("林风", "张师兄"), merged.events.single().participants)
        assertEquals("林风成为青云宗弟子", merged.events.single().text)
    }

    @Test
    fun mergeRejectsDifferentChapters() {
        val error = runCatching {
            KnowledgeLocalPassMerger.merge(
                listOf(
                    chapter(summary = "一").copy(chapterIndex = 0),
                    chapter(summary = "二").copy(chapterIndex = 1),
                ),
            )
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
    }

    private fun chapter(
        summary: String,
        events: List<KnowledgeEvidenceCandidate> = emptyList(),
        characters: List<KnowledgeNamedDraft> = emptyList(),
        places: List<KnowledgeNamedDraft> = emptyList(),
        factions: List<KnowledgeNamedDraft> = emptyList(),
        items: List<KnowledgeNamedDraft> = emptyList(),
    ) = KnowledgeChapterDraft(
        chapterIndex = 0,
        summary = summary,
        summaryEvidence = "",
        events = events,
        characters = characters,
        places = places,
        factions = factions,
        items = items,
    )

    private fun named(
        name: String,
        aliases: List<String> = emptyList(),
    ) = KnowledgeNamedDraft(
        name = name,
        note = "",
        evidence = name,
        aliases = aliases,
        charStart = 1,
        charEnd = 2,
    )
}
