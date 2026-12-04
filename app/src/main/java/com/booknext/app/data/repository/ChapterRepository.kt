package com.booknext.app.data.repository

import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.BookScale
import com.booknext.app.data.local.db.ChapterDao
import com.booknext.app.data.local.db.ChapterEntity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * B1 新增：把内存里的 [BookChapter] 列表（来自 [com.booknext.app.ai.AiCorpus.Snapshot]）落进
 * 持久化的 `chapters` 表，并提供按书查询章节数/判定量级的方法。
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
    }
}
