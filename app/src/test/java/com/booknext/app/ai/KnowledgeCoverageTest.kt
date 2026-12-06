package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-12-05 A7 复核修复新增：三个全书类工具各自的知识库覆盖判定——纯计算，不接数据库 */
class KnowledgeCoverageTest {

    // ── continuousCoverage：找从第0章开始连续覆盖到哪里 ──

    @Test fun continuousCoverageStopsAtFirstGap() {
        assertEquals(4, KnowledgeCoverage.continuousCoverage(setOf(0, 1, 2, 3, 4, 7, 8)))
    }

    @Test fun continuousCoverageIsMinusOneWhenChapterZeroMissing() {
        assertEquals(-1, KnowledgeCoverage.continuousCoverage(setOf(1, 2, 3)))
    }

    @Test fun continuousCoverageOnEmptySetIsMinusOne() {
        assertEquals(-1, KnowledgeCoverage.continuousCoverage(emptySet()))
    }

    @Test fun continuousCoverageCoversEverythingWhenNoGap() {
        assertEquals(9, KnowledgeCoverage.continuousCoverage((0..9).toSet()))
    }

    // ── PEOPLE：当前章已覆盖 + 已读范围覆盖比例够高 ──

    @Test fun peopleOkWhenFullyCoveredUpToCurrentChapter() {
        val v = KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.PEOPLE, (0..10).toSet(), currentChapter = 10)
        assertTrue(v.ok)
    }

    @Test fun peopleNotOkWhenCurrentChapterItselfNotCovered() {
        val v = KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.PEOPLE, (0..9).toSet(), currentChapter = 10)
        assertFalse(v.ok)
    }

    @Test fun peopleNotOkWhenLargeGapInReadRangeEvenIfCurrentCovered() {
        // 已读 0..10 共 11 章，只覆盖了 0,1,2,10 四章——覆盖率远低于 80%，即便当前章(10)覆盖了也不行
        val v = KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.PEOPLE, setOf(0, 1, 2, 10), currentChapter = 10)
        assertFalse(v.ok)
    }

    @Test fun peopleOkWhenCoverageRatioExactlyAtThreshold() {
        // 已读 0..9 共 10 章，覆盖 8 章（缺 2 章）——刚好 80%，达标
        val covered = (0..9).toSet() - setOf(3, 5)
        val v = KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.PEOPLE, covered, currentChapter = 9)
        assertTrue(v.ok)
    }

    // ── RECAP：最近 N 章（含当前章）必须连续覆盖 ──

    @Test fun recapOkWhenRecentWindowFullyCovered() {
        val v = KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.RECAP, (0..20).toSet(), currentChapter = 15)
        assertTrue(v.ok)
    }

    @Test fun recapNotOkWhenGapInsideRecentWindow() {
        val covered = (0..20).toSet() - setOf(12)
        val v = KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.RECAP, covered, currentChapter = 15)
        assertFalse(v.ok) // 第12章在最近10章窗口(6..15)内缺失
    }

    @Test fun recapOkWhenGapOutsideRecentWindow() {
        val covered = (0..20).toSet() - setOf(3) // 第3章缺失，但不在最近10章窗口内
        val v = KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.RECAP, covered, currentChapter = 15)
        assertTrue(v.ok)
    }

    @Test fun recapWindowClampsAtChapterZeroForEarlyChapters() {
        // 当前章是第2章，窗口本该是 -7..2，应该被夹到 0..2
        val v = KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.RECAP, setOf(0, 1, 2), currentChapter = 2)
        assertTrue(v.ok)
    }

    // ── SUMMARY：允许部分覆盖，只要有任何章节完成就行 ──

    @Test fun summaryOkWithPartialCoverageAndGivesNote() {
        val v = KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.SUMMARY, setOf(0, 1, 2, 3, 4), currentChapter = 100)
        assertTrue(v.ok)
        assertEquals("基于已整理的第1~5章", v.note)
    }

    @Test fun summaryNotOkWhenNothingCoveredAtAll() {
        val v = KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.SUMMARY, emptySet(), currentChapter = 100)
        assertFalse(v.ok)
        assertEquals("", v.note)
    }

    @Test fun summaryNotOkWhenChapterZeroMissingEvenWithLaterChaptersDone() {
        // 断点判定只认从头连续的部分——第0章没做，哪怕后面做了一大段，也不能说"基于已整理的第1~N章"
        val v = KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.SUMMARY, setOf(5, 6, 7, 8), currentChapter = 100)
        assertFalse(v.ok)
    }

    @Test fun timelineRequiresCompleteReadRangeAndExplainsPartialMaterial() {
        val partial = KnowledgeCoverage.evaluate(
            KnowledgeCoverage.Tool.TIMELINE,
            (0..5).toSet(),
            currentChapter = 10,
        )
        assertFalse(partial.ok)
        assertTrue(partial.note.contains("第1~6章"))
        assertTrue(partial.note.contains("缺少"))

        val complete = KnowledgeCoverage.evaluate(
            KnowledgeCoverage.Tool.TIMELINE,
            (0..10).toSet(),
            currentChapter = 10,
        )
        assertTrue(complete.ok)
        assertEquals("", complete.note)
    }

    @Test fun mysteryUsesCoverageRatioAndExplainsPartialMaterial() {
        val partial = KnowledgeCoverage.evaluate(
            KnowledgeCoverage.Tool.MYSTERY,
            setOf(0, 1, 2, 10),
            currentChapter = 10,
        )
        assertFalse(partial.ok)
        assertTrue(partial.note.contains("不完整"))

        val complete = KnowledgeCoverage.evaluate(
            KnowledgeCoverage.Tool.MYSTERY,
            (0..10).toSet(),
            currentChapter = 10,
        )
        assertTrue(complete.ok)
    }
}
