package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class ChapterSourceClassifierTest {
    private fun kind(title: String) = ChapterSourceClassifier.classify(
        BookChapter(index = 0, title = title, text = "text"),
    ).kind

    @Test
    fun classifiesKnownFrontMatterConservatively() {
        assertEquals(KnowledgeChapterSourceKind.TITLE_PAGE, kind("封面"))
        assertEquals(KnowledgeChapterSourceKind.COPYRIGHT, kind("版权页"))
        assertEquals(KnowledgeChapterSourceKind.TOC, kind("目录"))
        assertEquals(KnowledgeChapterSourceKind.FRONT_MATTER, kind("出版说明"))
        assertEquals(KnowledgeChapterSourceKind.EXTRA, kind("附录"))
        assertEquals(KnowledgeChapterSourceKind.AWARD, kind("获奖信息"))
        assertEquals(KnowledgeChapterSourceKind.ACKNOWLEDGMENT, kind("致谢"))
        assertEquals(KnowledgeChapterSourceKind.REFERENCE, kind("参考文献"))
    }

    @Test
    fun recognizesBodyChapterTitles() {
        assertEquals(KnowledgeChapterSourceKind.BODY, kind("第一章 雾茫茫"))
        assertEquals(KnowledgeChapterSourceKind.BODY, kind("Chapter 12"))
        assertEquals(KnowledgeChapterSourceKind.BODY, kind("序章"))
    }

    @Test
    fun unknownTitlesRemainIndexable() {
        assertEquals(KnowledgeChapterSourceKind.UNKNOWN, kind("无标题"))
        assertEquals(true, ChapterSourcePolicy.isKnowledgeIndexable(KnowledgeChapterSourceKind.UNKNOWN))
        assertEquals(false, ChapterSourcePolicy.isKnowledgeIndexable(KnowledgeChapterSourceKind.TOC))
        assertEquals(false, ChapterSourcePolicy.isKnowledgeIndexable(KnowledgeChapterSourceKind.SOURCE_MISSING))
    }

    @Test
    fun selectionExcludesKnownFrontMatterButKeepsBodyAndUnknown() {
        val chapters = listOf(
            BookChapter(0, "版权页", "ISBN 出版社"),
            BookChapter(1, "第一章 开始", "正文", "chapter-1.xhtml"),
            BookChapter(2, "无标题", "仍需保守保留", "unknown.xhtml"),
            BookChapter(3, "目录", "第一章…第二章…"),
        )
        val selected = ChapterSourcePolicy.select(chapters)
        assertEquals(listOf(1, 2), selected.indexableChapters.map { it.index })
        assertEquals(setOf(0, 3), selected.excludedChapterIndices)
    }

    @Test
    fun frontMatterBeforeFirstBodySectionIsNotReportedAsMissing() {
        val chapters = listOf(
            BookChapter(0, "封面", ""),
            BookChapter(1, "前折页", ""),
            BookChapter(2, "书名页", ""),
            BookChapter(3, "版权页", "ISBN 出版社"),
            BookChapter(4, "第一章 开始", "正文"),
            BookChapter(5, "二", "正文续篇"),
        )
        val selected = ChapterSourcePolicy.select(chapters)
        assertEquals(
            emptySet<Int>(),
            ChapterSourcePolicy.missingChapterIndices(
                selected.indexableChapters.map { it.index },
                selected.excludedChapterIndices,
            ),
        )
    }

    @Test
    fun internalGapBetweenIndexableSectionsIsReportedAsMissing() {
        assertEquals(
            setOf(20),
            ChapterSourcePolicy.missingChapterIndices(
                indexableChapterIndices = listOf(18, 19, 21, 22),
                excludedChapterIndices = emptySet(),
            ),
        )
    }
}
