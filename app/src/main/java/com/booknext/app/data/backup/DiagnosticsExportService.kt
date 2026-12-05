package com.booknext.app.data.backup

import android.content.Context
import android.net.Uri
import com.booknext.app.ai.DiagnosticsExport
import com.booknext.app.ai.RequestLog
import com.booknext.app.data.local.db.BookDao
import com.booknext.app.data.repository.ChapterRepository
import com.booknext.app.data.repository.ChapterKnowledgeRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 2026-12-05 B10验收用新增：一键导出诊断信息，供手动验收时核对知识库调度/网关流式等本轮修复是否
 * 真的生效，不用再靠 adb/root 导出 sqlite 数据库手动查表。写法照抄现有 [BackupService] 的导出
 * 机制——同样是调用方传入用户通过系统"创建文档"选择器选好的 [Uri]，这里只管往里面写内容，
 * 不碰文件选择/权限（那部分全部是 Android 系统能力，设置页里和现有"导出备份"按钮共用同一个
 * `rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(...))`）。
 *
 * 读的数据来源：
 * - [BookDao.getAll] 拿到全部书的标题/作者，仅用于报告里的可读标签，不导出书的正文内容；
 * - [ChapterKnowledgeRepository.statusesFor] / [ChapterKnowledgeRepository.revisionFor]——
 *   每本书的章节知识库状态表和修订号，这是核对"锚点排序""持久化重试""后台有没有卡死"的核心材料；
 * - [RequestLog.recent]——纯内存里最近最多200条AI请求记录，核对"网关流式修复后首字体验"。
 * 拼好的纯文本交给纯函数 [DiagnosticsExport.buildReport] 组装，这一层只负责取数据和落盘。
 */
@Singleton
class DiagnosticsExportService @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val bookDao: BookDao,
    private val chapterKnowledge: ChapterKnowledgeRepository,
    private val chapterRepository: ChapterRepository,
) {
    data class Summary(val books: Int, val chapters: Int, val requests: Int)

    suspend fun export(uri: Uri): Summary = withContext(Dispatchers.IO) {
        val books = bookDao.getAll()
        val diags = books.map { b ->
            DiagnosticsExport.BookDiag(
                bookId = b.bookId,
                title = b.title,
                author = b.author,
                statuses = chapterKnowledge.statusesFor(b.bookId),
                revision = chapterKnowledge.revisionFor(b.bookId),
                // 2026-12-05 第三轮复核修复新增：异常章节检测顺带补一次——这样"打开诊断时"也能
                // 看到旧书的检测结果，不用非得重新打开那本书的阅读页才能触发
                abnormalChapters = ChapterRepository.findAbnormalChapters(chapterRepository.chaptersFor(b.bookId)),
            )
        }
        val requestLog = RequestLog.recent()
        val text = DiagnosticsExport.buildReport(diags, requestLog)
        ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
            ?: throw IllegalStateException("无法写入所选位置")
        Summary(books = books.size, chapters = diags.sumOf { it.statuses.size }, requests = requestLog.size)
    }
}
