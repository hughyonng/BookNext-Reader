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
        // 2026-12-05 调度器改成锚点优先顺序后，文案不再暗示"整理到第N章"这种连续顺序边界
        val p = KnowledgeBuildProgress("b1", BookScale.EPIC, KnowledgeBuildPhase.CHAPTERS, 2443, 707)
        assertEquals("已整理 707 章（共2443章）", KnowledgeBuildProgressText.describe(p))
    }

    @Test fun mediumBookDuringChaptersAlsoShowsProgressNumbers() {
        // 中篇归并到和超长篇同一档进度式文案——理由见 KnowledgeBuildProgressText 类注释
        val p = KnowledgeBuildProgress("b1", BookScale.MEDIUM, KnowledgeBuildPhase.CHAPTERS, 200, 50)
        assertEquals("已整理 50 章（共200章）", KnowledgeBuildProgressText.describe(p))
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

    // ── 2026-12-05 A7 复核修复新增：failedChapters 在文案里的呈现 ──

    @Test fun chaptersPhaseWithFailedChaptersAppendsNote() {
        val p = KnowledgeBuildProgress("b1", BookScale.EPIC, KnowledgeBuildPhase.CHAPTERS, 2443, 707, failedChapters = 3)
        assertEquals("已整理 707 章（共2443章），其中 3 章失败待重试", KnowledgeBuildProgressText.describe(p))
    }

    @Test fun chaptersPhaseWithoutFailedChaptersOmitsNote() {
        val p = KnowledgeBuildProgress("b1", BookScale.EPIC, KnowledgeBuildPhase.CHAPTERS, 2443, 707, failedChapters = 0)
        assertFalse(KnowledgeBuildProgressText.describe(p).contains("失败待重试"))
    }

    @Test fun regularBookIgnoresFailedChaptersInText() {
        // 常规书"马上完成"这句话是固定的，不受 failedChapters 影响（否则和原来的简单文案矛盾）
        val p = KnowledgeBuildProgress("b1", BookScale.REGULAR, KnowledgeBuildPhase.CHAPTERS, 30, 12, failedChapters = 2)
        assertEquals("正在整理，马上完成", KnowledgeBuildProgressText.describe(p))
    }

    // ── 第二轮复核修复新增：continuousCoverageEnd 在文案里的呈现 ──

    @Test fun chaptersPhaseWithContinuousCoverageAppendsRange() {
        val p = KnowledgeBuildProgress("b1", BookScale.EPIC, KnowledgeBuildPhase.CHAPTERS, 2443, 707, continuousCoverageEnd = 20)
        assertEquals("已整理 707 章（共2443章），连续覆盖到第21章", KnowledgeBuildProgressText.describe(p))
    }

    @Test fun chaptersPhaseWithNoContinuousCoverageOmitsRange() {
        val p = KnowledgeBuildProgress("b1", BookScale.EPIC, KnowledgeBuildPhase.CHAPTERS, 2443, 707, continuousCoverageEnd = -1)
        assertFalse(KnowledgeBuildProgressText.describe(p).contains("连续覆盖"))
    }

    @Test fun regularBookIgnoresContinuousCoverageInText() {
        val p = KnowledgeBuildProgress("b1", BookScale.REGULAR, KnowledgeBuildPhase.CHAPTERS, 30, 12, continuousCoverageEnd = 5)
        assertEquals("正在整理，马上完成", KnowledgeBuildProgressText.describe(p))
    }

    // ── 覆盖区间与用户可读错误 ──

    @Test fun coverageRangesMergeConsecutiveZeroBasedChapters() {
        assertEquals(
            listOf(190..192, 216..217, 227..228, 248..249),
            KnowledgeProgressFormat.ranges(setOf(190, 191, 192, 216, 217, 227, 228, 248, 249)),
        )
    }

    @Test fun coverageTextAndGapsUseOneBasedChapterNumbers() {
        val covered = setOf(190, 191, 192, 194, 195)
        assertEquals("第191–193章、第195–196章", KnowledgeProgressFormat.formatRanges(covered))
        assertEquals(listOf(193), KnowledgeProgressFormat.gapsWithinSpan(covered))
        assertEquals("第194章", KnowledgeProgressFormat.formatRanges(KnowledgeProgressFormat.gapsWithinSpan(covered)))
    }

    @Test fun friendlyErrorCollapsesRepeatedBatchMismatches() {
        val raw = "章节集合不一致：期望=[221] 实际=[]；" +
            "章节集合不一致：期望=[222] 实际=[]；" +
            "章节集合不一致：期望=[223] 实际=[]"
        assertEquals(
            "本次批次未返回可解析章节：第222–224章",
            KnowledgeProgressFormat.friendlyError(raw),
        )
    }

    @Test fun friendlyErrorConvertsInternalChapterIndex() {
        assertEquals(
            "第227章：1处证据未匹配原文",
            KnowledgeProgressFormat.friendlyError("章节 226 SUMMARY evidence 不在原文"),
        )
    }

    @Test fun friendlyErrorGroupsEvidenceFailuresByChapter() {
        val raw = listOf(
            "章节 210 SUMMARY evidence 不在原文",
            "章节 210 EVENT evidence 不在原文",
            "章节 210 梅伊 evidence 不在原文",
            "章节 218 SUMMARY evidence 不在原文",
            "章节 218 EVENT evidence 不在原文",
        ).joinToString("；")
        assertEquals(
            "第211章：3处证据未匹配原文；第219章：2处证据未匹配原文",
            KnowledgeProgressFormat.friendlyError(raw),
        )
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
        assertTrue(BookKnowledgeAutoStartPolicy.shouldAutoStart(AiSource.LOCAL, localUsesGpu = false))
    }

    @Test fun cloudSourceDoesNotAutoStart() {
        assertFalse(BookKnowledgeAutoStartPolicy.shouldAutoStart(AiSource.CLOUD, localUsesGpu = false))
    }

    @Test fun gpuBackedLocalSourceDoesNotAutoStartInBackground() {
        // GPU 模型在后台自动跑会和阅读页绘制争用显卡；必须等用户主动发起请求。
        assertFalse(BookKnowledgeAutoStartPolicy.shouldAutoStart(AiSource.LOCAL, localUsesGpu = true))
    }

    @Test fun gpuBackedPolicyDoesNotChangeCloudDecision() {
        assertFalse(BookKnowledgeAutoStartPolicy.shouldAutoStart(AiSource.CLOUD, localUsesGpu = true))
    }
}
