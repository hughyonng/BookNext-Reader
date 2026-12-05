package com.booknext.app.ai

import com.booknext.app.data.local.db.ChapterKnowledgeStatus
import com.booknext.app.data.local.db.ChapterKnowledgeStatusEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-12-05 B10验收用新增：[DiagnosticsExport.buildReport] 的纯函数测试——只测文本拼装逻辑
 * 本身（完成/失败章节号的统计、修订号/请求记录的呈现），不碰数据库/文件IO（那部分在
 * [com.booknext.app.data.backup.DiagnosticsExportService]，无法在JVM单元测试里直接测Room/Uri）。
 */
class DiagnosticsExportTest {

    private fun status(
        bookId: String = "book1",
        chapterIndex: Int,
        summaryStatus: String = ChapterKnowledgeStatus.DONE,
        characterStatus: String = ChapterKnowledgeStatus.DONE,
        attemptCount: Int = 1,
        lastError: String? = null,
        updatedAt: Long = 1000L + chapterIndex,
    ) = ChapterKnowledgeStatusEntity(
        bookId = bookId,
        chapterIndex = chapterIndex,
        promptVersion = 1,
        schemaVersion = 1,
        model = "gemma",
        summaryStatus = summaryStatus,
        characterStatus = characterStatus,
        attemptCount = attemptCount,
        lastError = lastError,
        updatedAt = updatedAt,
    )

    @Test
    fun noBooksReportsEmptySection() {
        val report = DiagnosticsExport.buildReport(emptyList(), emptyList())
        assertTrue(report.contains("没有任何书的知识库记录"))
    }

    @Test
    fun bookWithNoStatusesReportsEmpty() {
        val book = DiagnosticsExport.BookDiag("book1", "测试书", "测试作者", emptyList(), revision = 0)
        val report = DiagnosticsExport.buildReport(listOf(book), emptyList())
        assertTrue(report.contains("还没有任何章节知识库记录"))
    }

    @Test
    fun countsDoneAndFailedChaptersSeparately() {
        val statuses = listOf(
            status(chapterIndex = 0),
            status(chapterIndex = 1),
            status(chapterIndex = 2, summaryStatus = ChapterKnowledgeStatus.FAILED, characterStatus = ChapterKnowledgeStatus.PENDING, attemptCount = 2, lastError = "网络超时"),
        )
        val book = DiagnosticsExport.BookDiag("book1", "测试书", "测试作者", statuses, revision = 5)
        val report = DiagnosticsExport.buildReport(listOf(book), emptyList())
        assertTrue(report.contains("共记录 3 章，完成 2 章，失败/待重试 1 章"))
        assertTrue(report.contains("已完成的章节号（从1开始）：1,2"))
        assertTrue(report.contains("第3章（尝试2次，最后错误：网络超时）"))
        assertTrue(report.contains("知识库修订号=5"))
    }

    @Test
    fun emptyConfirmedCharacterStatusCountsAsDone() {
        // 人物"确认为空"（EMPTY_CONFIRMED）和摘要DONE组合起来也算这一章完成，不是失败
        val statuses = listOf(status(chapterIndex = 0, characterStatus = ChapterKnowledgeStatus.EMPTY_CONFIRMED))
        val book = DiagnosticsExport.BookDiag("book1", "测试书", "测试作者", statuses, revision = 1)
        val report = DiagnosticsExport.buildReport(listOf(book), emptyList())
        assertTrue(report.contains("完成 1 章，失败/待重试 0 章"))
    }

    @Test
    fun pendingChapterIsNeitherDoneNorFailed() {
        // 还没抽取过（PENDING）不算完成，也不算"失败"——只是还没轮到
        val statuses = listOf(status(chapterIndex = 0, summaryStatus = ChapterKnowledgeStatus.PENDING, characterStatus = ChapterKnowledgeStatus.PENDING))
        val book = DiagnosticsExport.BookDiag("book1", "测试书", "测试作者", statuses, revision = 0)
        val report = DiagnosticsExport.buildReport(listOf(book), emptyList())
        assertTrue(report.contains("完成 0 章，失败/待重试 0 章"))
    }

    @Test
    fun noRequestLogReportsEmpty() {
        val report = DiagnosticsExport.buildReport(emptyList(), emptyList())
        assertTrue(report.contains("没有请求记录"))
    }

    @Test
    fun requestRecordFormatsFirstTextAndDuration() {
        val r = RequestRecord(id = 1, feature = "问这本书", bookKey = "book1", label = "gemma", cacheTag = "tag", startedAt = 1000L)
        r.firstTextAt = 1300L
        r.finishedAt = 2000L
        r.outcome = "done"
        val report = DiagnosticsExport.buildReport(emptyList(), listOf(r))
        assertTrue(report.contains("问这本书"))
        assertTrue(report.contains("首字=300ms"))
        assertTrue(report.contains("总耗时=1000ms"))
        assertTrue(report.contains("结果=done"))
    }

    @Test
    fun requestRecordInProgressShowsNoDurationYet() {
        val r = RequestRecord(id = 1, feature = "章节工具", bookKey = "book1", label = "qwen", cacheTag = "tag", startedAt = 1000L)
        val report = DiagnosticsExport.buildReport(emptyList(), listOf(r))
        assertTrue(report.contains("首字=无"))
        assertTrue(report.contains("总耗时=进行中"))
        assertTrue(report.contains("结果=进行中"))
    }

    @Test
    fun requestRecordWithErrorMessageIncludesIt() {
        val r = RequestRecord(id = 1, feature = "翻译", bookKey = "book1", label = "deepseek", cacheTag = "tag", startedAt = 1000L)
        r.finishedAt = 1500L
        r.outcome = "failed"
        r.errorMessage = "连接中途断开"
        val report = DiagnosticsExport.buildReport(emptyList(), listOf(r))
        assertTrue(report.contains("错误=连接中途断开"))
    }

    @Test
    fun multipleBooksEachGetTheirOwnSection() {
        val bookA = DiagnosticsExport.BookDiag("a", "书A", "作者A", listOf(status(bookId = "a", chapterIndex = 0)), revision = 1)
        val bookB = DiagnosticsExport.BookDiag("b", "书B", "", listOf(status(bookId = "b", chapterIndex = 0), status(bookId = "b", chapterIndex = 1)), revision = 2)
        val report = DiagnosticsExport.buildReport(listOf(bookA, bookB), emptyList())
        assertTrue(report.contains("书A"))
        assertTrue(report.contains("书B"))
        // 没有作者时不应该画出多余的" · "
        assertFalse(report.contains("书B · "))
    }

    @Test
    fun lastUpdatedTimeIsTheMaxAcrossChapters() {
        val statuses = listOf(status(chapterIndex = 0, updatedAt = 1000L), status(chapterIndex = 1, updatedAt = 9000L))
        val book = DiagnosticsExport.BookDiag("book1", "测试书", "", statuses, revision = 1)
        val report = DiagnosticsExport.buildReport(listOf(book), emptyList())
        // 9000ms之后的格式化时间点应该出现在报告里（而不是1000ms那个更早的点）
        val expected = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date(9000L))
        assertEquals(1, report.split(expected).size - 1)
    }
}
