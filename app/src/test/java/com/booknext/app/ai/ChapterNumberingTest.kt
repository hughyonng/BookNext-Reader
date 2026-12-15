package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class ChapterNumberingTest {
    @Test
    fun bareChineseTitlesResolveWithoutFrontMatterOffset() {
        val chapters = listOf(
            BookChapter(0, "封面", "", "cover"),
            BookChapter(1, "释名", "", "preface"),
            BookChapter(2, "一 青衫磊落险峰行", "", "1"),
            BookChapter(3, "二 玉壁月华明", "", "2"),
            BookChapter(12, "十一 向来痴", "", "11"),
        )

        val numbering = ChapterNumbering.resolve(chapters)

        assertEquals(ChapterNumbering.Scheme.BARE, numbering.scheme)
        assertEquals(2, numbering.index(1))
        assertEquals(12, numbering.index(11))
        assertEquals(12, BookCorpus.findChapterIndexByNumber(chapters, 11))
    }

    @Test
    fun dominantChapterSchemeBeatsStraySectionMarkers() {
        val chapters = listOf(
            BookChapter(0, "第 1 节", "", "cover"),
            BookChapter(2, "第 3 节", "", "stray-3"),
            BookChapter(4, "第一章", "", "1"),
            BookChapter(5, "第二章", "", "2"),
            BookChapter(6, "第三章", "", "3"),
            BookChapter(17, "第十二章", "", "12"),
            BookChapter(22, "第 23 节", "", "appendix"),
        )

        val numbering = ChapterNumbering.resolve(chapters)

        assertEquals(ChapterNumbering.Scheme.CHAPTER, numbering.scheme)
        assertEquals(6, numbering.index(3))
        assertEquals(17, numbering.index(12))
    }

    @Test
    fun sectionSchemeWinsWhenChapterMarkersAreOnlyOutliers() {
        val chapters = listOf(
            BookChapter(0, "第 1 节", "", "1"),
            BookChapter(1, "第 2 节", "", "2"),
            BookChapter(4, "第1章", "", "outlier-1"),
            BookChapter(5, "第6章", "", "outlier-6"),
            BookChapter(8, "第 9 节", "", "9"),
            BookChapter(10, "第 11 节", "", "11"),
        )

        val numbering = ChapterNumbering.resolve(chapters)

        assertEquals(ChapterNumbering.Scheme.SECTION, numbering.scheme)
        assertEquals(0, numbering.index(1))
        assertEquals(10, numbering.index(11))
    }
}
