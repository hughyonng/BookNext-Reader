package com.booknext.app.data.repository

import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.BookScale
import com.booknext.app.data.local.db.ChapterDao
import com.booknext.app.data.local.db.ChapterEntity
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/** 一章字数远超全书水平——疑似章节合并/切分异常。[chapterIndex]/[title] 定位是哪一章，
 * [charCount] 是实际字数，[medianCharCount] 是这本书全部章节的字数中位数，[ratio] 是倍数。
 *
 * 2026-12-05 第三轮复核修复：这个类必须声明在顶层（不能嵌套在 [ChapterRepository] 的
 * `companion object` 里）——companion object 里的函数/常量可以直接用 `ChapterRepository.xxx`
 * 调用（Kotlin 对伴生对象成员的语法糖），但嵌套**类型**声明不享受这个语法糖，仍然只能通过
 * `ChapterRepository.Companion.AbnormalChapter` 访问。第一版写在companion object里导致
 * 其他文件（DiagnosticsExport.kt、ReaderViewModel.kt）引用`ChapterRepository.AbnormalChapter`
 * 编译失败（Unresolved reference），这里改成顶层类型修复。 */
data class AbnormalChapter(
    val chapterIndex: Int,
    val title: String,
    val charCount: Int,
    val medianCharCount: Int,
    val ratio: Double,
)

/**
 * B1 新增：把内存里的 [BookChapter] 列表（来自 [com.booknext.app.ai.AiCorpus.Snapshot]）落进
 * 持久化的 `chapters` 表，并提供按书查询章节数/判定量级的方法。
 *
 * 2026-12-05 第三轮复核修复新增：异常章节检测（[findAbnormalChapters]）——B10 验收实测发现
 * 《凡人修仙传》读到第1999章附近时，数据库里这几个"章"分别装了55万、78万、11万字（正常章节约
 * 3000字），推断是原始 TXT 文件在这个位置之后章节切分出了问题，导致上百章被错误合并成了一个巨大的
 * "章"，这种规模的单章会让知识库抽取要拆成近百次模型调用才能处理完，在真实使用节奏下几乎不可能
 * 不被打断。这里只做"检测并记录疑似异常"，不猜测具体原因（可能是章节识别规则问题、特殊卷标题、
 * 或者原始文件本身的格式问题），也不自动重新分章——交给用户或下一步人工核实。
 */
@Singleton
class ChapterRepository @Inject constructor(
    private val chapterDao: ChapterDao,
) {
    /** 存一本书的章节列表；同一本书再存一次是覆盖（Upsert 按 bookId+chapterIndex），不会重复堆积。 */
    suspend fun saveFrom(bookId: String, chapters: List<BookChapter>) {
        if (bookId.isBlank() || chapters.isEmpty()) return
        chapterDao.upsertAll(toEntities(bookId, chapters))
    }

    suspend fun chaptersFor(bookId: String): List<ChapterEntity> = chapterDao.forBook(bookId)

    suspend fun chapterCount(bookId: String): Int = chapterDao.countForBook(bookId)

    fun observeCounts(): Flow<List<com.booknext.app.data.local.db.BookChapterCount>> =
        chapterDao.observeCounts()

    suspend fun scaleFor(bookId: String): BookScale = BookScale.of(chapterDao.countForBook(bookId))

    suspend fun clear(bookId: String) = chapterDao.clearBook(bookId)

    companion object {
        /** 纯函数抽出来方便单元测试，不用起 Room 数据库 */
        fun toEntities(bookId: String, chapters: List<BookChapter>): List<ChapterEntity> =
            chapters.map { ch ->
                ChapterEntity(
                    bookId = bookId,
                    chapterIndex = ch.index,
                    title = ch.title,
                    href = ch.href,
                    charCount = ch.text.length,
                )
            }

        /** 判定阈值：绝对字数超过 5 万字 **且** 超过全书中位数的 20 倍，两条都满足才算异常——
         * 只用"中位数的N倍"单一条件在章节本来就短（比如大量目录项、短页）的书上容易把中位数拉得很低
         * 导致误报；只用绝对字数又会在单章本来就写得很长的严肃文学上误报。书不足 3 章时统计意义不足，
         * 不检测。 */
        const val ABSOLUTE_THRESHOLD = 50_000
        const val MEDIAN_MULTIPLIER = 20

        fun findAbnormalChapters(chapters: List<ChapterEntity>): List<AbnormalChapter> {
            if (chapters.size < 3) return emptyList()
            val counts = chapters.map { it.charCount }.sorted()
            val median = counts[counts.size / 2]
            val threshold = maxOf(ABSOLUTE_THRESHOLD, median * MEDIAN_MULTIPLIER)
            return chapters.filter { it.charCount > threshold }
                .map { AbnormalChapter(it.chapterIndex, it.title, it.charCount, median, if (median > 0) it.charCount.toDouble() / median else 0.0) }
                .sortedBy { it.chapterIndex }
        }
    }
}
