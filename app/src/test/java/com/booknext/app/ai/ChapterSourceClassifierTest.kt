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
    }
}
