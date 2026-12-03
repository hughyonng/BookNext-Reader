package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Upsert

/**
 * B4 新增：逐章摘要表。
 *
 * 数据来自 B2 [com.booknext.app.ai.ChapterExtractor] 对每一章做的一次结构化抽取（模型只负责
 * 「这一章讲了什么」，不要求模型自己去合并跨章节信息）。真正要给「前情提要」用的跨章节拼接/
 * 分层摘要是 B5 的事，这张表只负责把每一章的摘要落库，供 B5/B6/B7 查询。
 *
 * `bookId`+`chapterIndex` 对应 [ChapterEntity] 的同一组键（不加 Room 外键约束，原因同
 * [ChapterEntity]：删书时整本数据靠 bookId 批量清，不靠级联）。
 */
@Entity(
    tableName = "chapter_summaries",
    primaryKeys = ["bookId", "chapterIndex"],
    indices = [Index("bookId")],
)
data class ChapterSummaryEntity(
    val bookId: String,
    val chapterIndex: Int,
    val summary: String,
    /** 生成这条摘要用的模型标签（例如"本机模型 · Gemma 4 E4B"）；换模型重新抽取时能看出区别，不强制失效旧数据 */
    val model: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
)

/** 建表 DDL，供迁移脚本和单元测试共用，避免 SQL 文本两处各写一份、容易对不上（同 [ChapterSchema] 的做法）。 */
object ChapterSummarySchema {
    const val CREATE_TABLE =
        "CREATE TABLE IF NOT EXISTS `chapter_summaries` (" +
            "`bookId` TEXT NOT NULL, `chapterIndex` INTEGER NOT NULL, `summary` TEXT NOT NULL, " +
            "`model` TEXT NOT NULL DEFAULT '', `updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`bookId`,`chapterIndex`))"

    const val CREATE_INDEX =
        "CREATE INDEX IF NOT EXISTS `index_chapter_summaries_bookId` ON `chapter_summaries` (`bookId`)"
}

@Dao
interface ChapterSummaryDao {
    /** 同一章再存一次是覆盖（按 bookId+chapterIndex），不会重复堆积，也不需要先手动删 */
    @Upsert
    suspend fun upsertAll(rows: List<ChapterSummaryEntity>)

    @Query("SELECT * FROM chapter_summaries WHERE bookId=:bookId ORDER BY chapterIndex")
    suspend fun forBook(bookId: String): List<ChapterSummaryEntity>

    /** 防剧透用：只要已读到的章节（<=chapter）的摘要 */
    @Query("SELECT * FROM chapter_summaries WHERE bookId=:bookId AND chapterIndex<=:uptoChapter ORDER BY chapterIndex")
    suspend fun forBookUpTo(bookId: String, uptoChapter: Int): List<ChapterSummaryEntity>

    @Query("SELECT COUNT(*) FROM chapter_summaries WHERE bookId=:bookId")
    suspend fun countForBook(bookId: String): Int

    @Query("DELETE FROM chapter_summaries WHERE bookId=:bookId")
    suspend fun clearBook(bookId: String)
}
