package com.booknext.app.ai

import com.booknext.app.data.local.db.ChapterKnowledgeStatus
import com.booknext.app.data.local.db.ChapterKnowledgeStatusEntity
import com.booknext.app.data.repository.AbnormalChapter
import com.booknext.app.data.repository.ChapterRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 2026-12-05 B10验收用新增：一键导出本次测试诊断信息——用户在真机手动做B10验收时，之前要靠
 * adb/root导出sqlite数据库才能核对知识库覆盖范围/后台调度/请求耗时是否符合预期，现在在
 * "设置→备份与恢复"页加一个按钮，把这几类信息拼成一份人能直接读、也方便事后核对的文本文件，
 * 用系统"创建文档"选择器直接存到用户选的位置（手机自带的下载目录、云盘同步目录都行），
 * 不需要root/adb（和现有"导出备份"/"笔记导出为Markdown"用的是同一套机制，见
 * [com.booknext.app.data.backup.BackupService]）。
 *
 * 导出内容（和复核这批修复时实际会用到的材料一一对应）：
 * - 每本书的知识库覆盖情况：按 promptVersion/schemaVersion 过滤后 summaryStatus/characterStatus
 *   的分布、已完成的具体章节号列表、知识库修订号——核对"锚点优先排序是否真的让知识库追上阅读进度"、
 *   "后台构建有没有卡死不动"（修订号持续变大 = 一直在干活）；
 * - 最近 AI 请求记录（[RequestLog.recent]）：每次调用的 feature/模型/首字耗时/总耗时/结果——核对
 *   "网关流式修复后首字体验有没有变化"、"有没有静默失败"。
 * 不含书的正文内容、不含任何 API Key（和现有备份功能同样的边界）。
 *
 * [buildReport] 是纯函数，不碰 Android 框架，方便单元测试；真正读数据库+写文件的那一层在
 * [com.booknext.app.data.backup.DiagnosticsExportService]。
 */
object DiagnosticsExport {

    /** 一本书的诊断材料 */
    data class BookDiag(
        val bookId: String,
        val title: String,
        val author: String,
        /** 这本书全部章节的知识库状态记录（未必覆盖到全书——没抽取过的章节不会出现在这里） */
        val statuses: List<ChapterKnowledgeStatusEntity>,
        val revision: Long,
        /** 2026-12-05 第三轮复核修复新增：检测到的异常章节（疑似章节合并/切分异常），见
         * [ChapterRepository.findAbnormalChapters]；不传就是空列表，和之前导出的报告格式兼容 */
        val abnormalChapters: List<AbnormalChapter> = emptyList(),
    )

    private val FMT = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)

    private fun isChapterDone(s: ChapterKnowledgeStatusEntity): Boolean =
        s.summaryStatus == ChapterKnowledgeStatus.DONE &&
            (s.characterStatus == ChapterKnowledgeStatus.DONE || s.characterStatus == ChapterKnowledgeStatus.EMPTY_CONFIRMED)

    private fun isChapterFailed(s: ChapterKnowledgeStatusEntity): Boolean =
        s.summaryStatus == ChapterKnowledgeStatus.FAILED || s.characterStatus == ChapterKnowledgeStatus.FAILED

    fun buildReport(books: List<BookDiag>, requestLog: List<RequestRecord>, now: Long = System.currentTimeMillis()): String {
        val sb = StringBuilder()
        sb.append("# BookNext 诊断信息导出\n\n导出时间：").append(FMT.format(Date(now))).append("\n\n")

        sb.append("## 知识库覆盖情况（按书）\n\n")
        if (books.isEmpty()) {
            sb.append("（没有任何书的知识库记录）\n\n")
        }
        for (b in books) {
            sb.append("### ").append(b.title.ifBlank { "（无标题）" })
            if (b.author.isNotBlank()) sb.append(" · ").append(b.author)
            sb.append("\n\nbookId=").append(b.bookId).append("，知识库修订号=").append(b.revision).append('\n')
            if (b.statuses.isEmpty()) {
                sb.append("（这本书还没有任何章节知识库记录）\n\n")
                continue
            }
            val byChapter = b.statuses.sortedBy { it.chapterIndex }
            val doneChapters = byChapter.filter { isChapterDone(it) }
            val failedChapters = byChapter.filter { isChapterFailed(it) }
            sb.append("共记录 ").append(byChapter.size).append(" 章，完成 ").append(doneChapters.size)
                .append(" 章，失败/待重试 ").append(failedChapters.size).append(" 章\n")
            sb.append("已完成的章节号（从1开始）：").append(
                if (doneChapters.isEmpty()) "（无）" else doneChapters.joinToString(",") { (it.chapterIndex + 1).toString() },
            ).append('\n')
            if (failedChapters.isNotEmpty()) {
                sb.append("失败/待重试的章节：").append(
                    failedChapters.joinToString("；") {
                        "第${it.chapterIndex + 1}章（尝试${it.attemptCount}次${it.lastError?.let { e -> "，最后错误：$e" }.orEmpty()}）"
                    },
                ).append('\n')
            }
            val lastUpdated = byChapter.maxOfOrNull { it.updatedAt }
            sb.append("最后更新时间：").append(lastUpdated?.let { FMT.format(Date(it)) } ?: "无").append("\n\n")
            if (b.abnormalChapters.isNotEmpty()) {
                sb.append("疑似章节合并/切分异常，具体原因待确认：\n")
                b.abnormalChapters.forEach {
                    sb.append("- 第${it.chapterIndex + 1}章「").append(it.title).append("」：")
                        .append(it.charCount).append(" 字，是全书中位数（").append(it.medianCharCount)
                        .append(" 字）的 ").append(String.format(Locale.CHINA, "%.1f", it.ratio)).append(" 倍\n")
                }
                sb.append('\n')
            }
        }

        sb.append("## 最近 AI 请求记录（最多200条，按时间从早到晚）\n\n")
        if (requestLog.isEmpty()) {
            sb.append("（没有请求记录）\n")
        }
        for (r in requestLog) {
            sb.append("- [").append(FMT.format(Date(r.startedAt))).append("] ")
                .append(r.feature).append(" 模型=").append(r.label)
                .append(" 书=").append(r.bookKey.ifBlank { "-" })
                .append(" 首字=").append(r.firstTextMs?.let { "${it}ms" } ?: "无")
                .append(" 总耗时=").append(r.durationMs?.let { "${it}ms" } ?: "进行中")
                .append(" 结果=").append(r.outcome ?: "进行中")
                .append(if (r.errorMessage != null) " 错误=${r.errorMessage}" else "")
                .append('\n')
        }
        return sb.toString()
    }
}
