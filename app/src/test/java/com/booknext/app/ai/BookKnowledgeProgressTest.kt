package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** B6：进度文案、在线费用预估、自动开工策略——都是纯函数，不碰协程/数据库。 */
class BookKnowledgeProgressTest {

    // ── KnowledgeBuildProgressText ──

    @Test fun regularBookAlwaysSaysAlmostDoneDuringChapters() {
        val p = KnowledgeBuildProgress("b1", BookScale.REGULAR, KnowledgeBuildPhase.CHAPTERS, 30, 12)
        assertEquals("正在整理，马上完成", KnowledgeBuildProgressText.describe(p))
    }

    @Test fun epicBookShowsChapterProgressNumbers() {
        val p = KnowledgeBuildProgress("b1", BookScale.EPIC, KnowledgeBuildPhase.CHAPTERS, 2443, 707)
        assertEquals("已整理到第707章（共2443章）", KnowledgeBuildProgressText.describe(p))
    }

    @Test fun mediumBookDuringChaptersAlsoShowsProgressNumbers() {
        // 中篇归并到进度式文案这一档——理由见 KnowledgeBuildProgressText 类注释
        val p = KnowledgeBuildProgress("b1", BookScale.MEDIUM, KnowledgeBuildPhase.CHAPTERS, 200, 50)
        assertEquals("已整理到第50章（共200章）", KnowledgeBuildProgressText.describe(p))
    }

    @Test fun epicBookDuringLayersShowsLayerProgress() {
        val p = KnowledgeBuildProgress("b1", BookScale.EPIC, KnowledgeBuildPhase.LAYERS, 2443, 2443, totalLayers = 82, doneLayers = 30)
        assertEquals("正在生成分层摘要（30/82）", KnowledgeBuildProgressText.describe(p))
    }

    @Test fun regularBookDuringLayersStillSaysAlmostDone() {
        // 常规书实际上不会走到 LAYERS 阶段（永远不分层），但文案函数本身对这个组合要有定义，不报错
        val p = KnowledgeBuildProgress("b1", BookScale.REGULAR, KnowledgeBuildPhase.LAYERS, 30, 30)
        assertEquals("正在整理，马上完成", KnowledgeBuildProgressText.describe(p))
    }

    @Test fun doneShowsFinishedText() {
        val p = KnowledgeBuildProgress("b1", BookScale.EPIC, KnowledgeBuildPhase.DONE, 2443, 2443, 82, 82)
        assertEquals("已整理完成", KnowledgeBuildProgressText.describe(p))
    }

    @Test fun failedShowsErrorMessage() {
        val p = KnowledgeBuildProgress("b1", BookScale.EPIC, KnowledgeBuildPhase.FAILED, errorMessage = "余额用完了")
        assertEquals("整理失败：余额用完了", KnowledgeBuildProgressText.describe(p))
    }

    @Test fun failedWithBlankMessageFallsBackToUnknownReason() {
        val p = KnowledgeBuildProgress("b1", BookScale.EPIC, KnowledgeBuildPhase.FAILED, errorMessage = "")
        assertEquals("整理失败：未知原因", KnowledgeBuildProgressText.describe(p))
    }

    @Test fun idleShowsEmptyText() {
        val p = KnowledgeBuildProgress("b1", BookScale.REGULAR)
        assertEquals("", KnowledgeBuildProgressText.describe(p))
    }

    // ── KnowledgeBuildEstimate ──

    @Test fun pendingChaptersSubtractsAlreadySummarized() {
        assertEquals(3, KnowledgeBuildEstimate.pendingChapters(totalChapters = 5, alreadySummarized = 2))
    }

    @Test fun pendingChaptersNeverGoesNegative() {
        // 已抽取数比总章数还多的异常情况（比如换书时 bookId 复用导致脏数据）要兜底成 0，不报负数
        assertEquals(0, KnowledgeBuildEstimate.pendingChapters(totalChapters = 5, alreadySummarized = 8))
    }

    @Test fun pendingChaptersAllDoneIsZero() {
        assertEquals(0, KnowledgeBuildEstimate.pendingChapters(totalChapters = 5, alreadySummarized = 5))
    }

    // ── BookKnowledgeAutoStartPolicy ──

    @Test fun localSourceAutoStarts() {
        assertTrue(BookKnowledgeAutoStartPolicy.shouldAutoStart(AiSource.LOCAL))
    }

    @Test fun cloudSourceDoesNotAutoStart() {
        assertFalse(BookKnowledgeAutoStartPolicy.shouldAutoStart(AiSource.CLOUD))
    }
}
