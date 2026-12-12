package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class KnowledgeQaChapterGroupsTest {
    @Test
    fun connectsCasesSharingAnyChapterTransitively() {
        val cases = listOf(
            case("a", 1),
            case("b", 1, 2),
            case("c", 2, 3),
            case("d", 4),
        )

        val groups = KnowledgeQaChapterGroups.build(cases)

        assertEquals(2, groups.size)
        assertEquals(setOf("a", "b", "c"), groups[0].caseIds)
        assertEquals(setOf(1, 2, 3), groups[0].chapterIndices)
        assertEquals(setOf("book"), groups[0].bookLabels)
        assertEquals(setOf("d"), groups[1].caseIds)
        assertEquals(setOf(4), groups[1].chapterIndices)
    }

    @Test
    fun doesNotMergeSameChapterIndexFromDifferentBooks() {
        val cases = listOf(
            case("a", 1),
            case("b", 1, book = "other-book"),
        )

        val groups = KnowledgeQaChapterGroups.build(cases)

        assertEquals(2, groups.size)
        assertEquals(setOf("a"), groups[0].caseIds)
        assertEquals(setOf("b"), groups[1].caseIds)
    }

    private fun case(
        id: String,
        vararg chapters: Int,
        book: String = "book",
    ): KnowledgeQaCase =
        KnowledgeQaCase(
            id = id,
            bookLabel = book,
            category = KnowledgeQaCategory.MULTI_EVIDENCE,
            question = id,
            conditions = chapters.mapIndexed { index, chapter ->
                KnowledgeQaCondition(
                    id = "c$index",
                    acceptableSpans = listOf(KnowledgeQaSpan(chapter, listOf("anchor-$chapter"))),
                )
            },
            split = KnowledgeQaSplit.DEV,
        )
}
