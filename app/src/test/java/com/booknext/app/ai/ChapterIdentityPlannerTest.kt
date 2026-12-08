package com.booknext.app.ai

import com.booknext.app.data.local.db.ChapterIdentityEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ChapterIdentityPlannerTest {
    private val chapters = listOf(
        BookChapter(0, "第一章 开端", "正文甲"),
        BookChapter(1, "第二章 风起", "正文乙"),
        BookChapter(2, "第三章 转折", "正文丙"),
    )

    @Test
    fun stableIdsSurviveExactContentAtDifferentIndexes() {
        val first = planOnce(listOf(BookChapter(0, "章一", "甲"), BookChapter(1, "章二", "乙")), "id")
        val moved = ChapterIdentityPlanner.plan(
            bookId = "b",
            previous = first,
            chapters = listOf(BookChapter(0, "章二", "乙"), BookChapter(1, "章一", "甲")),
            newId = { "new" },
            now = 2L,
        )
        assertEquals("id-1", moved[0].stableChapterId)
        assertEquals("id-0", moved[1].stableChapterId)
    }

    @Test
    fun changedTextWithUniqueStableTitleCanInherit() {
        val old = planOnce(listOf(BookChapter(0, "第一章 开端", "旧正文内容很长")), "stable")
        val revised = ChapterIdentityPlanner.plan(
            "b",
            old,
            listOf(BookChapter(0, "第一章 开端", "旧正文内容修订")),
            newId = { "new" },
            now = 2L,
        )
        assertEquals("stable-0", revised.single().stableChapterId)
        assertEquals(2, revised.single().identityVersion)
    }

    @Test
    fun unmatchedChapterGetsFreshOpaqueId() {
        val old = planOnce(listOf(BookChapter(0, "第一章 开端", "旧正文")), "old")
        var seq = 0
        val revised = ChapterIdentityPlanner.plan(
            "b",
            old,
            listOf(BookChapter(0, "全新章节", "完全不同的内容")),
            newId = { "fresh-${seq++}" },
            now = 2L,
        )
        assertEquals("fresh-0", revised.single().stableChapterId)
        assertNotEquals(ChapterIdentityPlanner.sha256("完全不同的内容"), revised.single().stableChapterId)
    }

    @Test
    fun identityHashNormalizesSpacingAndPunctuation() {
        assertEquals(
            ChapterIdentityPlanner.normalizeForIdentity("第 一 章，开端！"),
            ChapterIdentityPlanner.normalizeForIdentity("第一章开端"),
        )
    }

    @Test
    fun titleInheritanceComparesNormalizedCharacterCounts() {
        val old = planOnce(
            listOf(BookChapter(0, "第一章 开端", "旧正文，" + "甲".repeat(20))),
            "stable",
        )
        val revised = ChapterIdentityPlanner.plan(
            "b",
            old,
            listOf(BookChapter(0, "第一章 开端", "旧正文" + "甲".repeat(20))),
            newId = { "new" },
            now = 2L,
        )
        assertEquals("stable-0", revised.single().stableChapterId)
        assertEquals(23, revised.single().normalizedCharCount)
    }

    private fun planOnce(source: List<BookChapter>, prefix: String): List<ChapterIdentityEntity> {
        var seq = 0
        return ChapterIdentityPlanner.plan(
            "b",
            emptyList(),
            source,
            newId = { "$prefix-${seq++}" },
            now = 1L,
        )
    }
}
