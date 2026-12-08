package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * B1 新增：持久化的章节表。
 *
 * 和内存里的 [com.booknext.app.ai.AiCorpus.Snapshot.chapters] 是两回事——内存那份换一本书或
 * 离开阅读页就清空，只服务当前打开的「问这本书」和章节工具；这张表落库，服务 B4~B9 要跨次启动、
 * 跨多本书查询的场景（逐章摘要/人物提取的结果要挂在具体章节上、分层摘要要知道章节边界、
 * 后台调度要知道共有多少章跑到第几章了）。
 *
 * [chapterIndex] 和全 app 其他地方的「第几章」是同一个数字（EPUB 按 Readium spine 顺序，
 * 即 [com.booknext.app.ai.Passage.chapter] / [com.booknext.app.ai.ReadPos.chapter] 用的那个序号；
 * TXT 按 [com.booknext.app.ai.BookCorpus.TXT_BLOCK] 分块的块序号）——这是 2026-12-03 核实后
 * 定的方案 A：不改变现有阅读位置/BM25 检索/双语缓存用的章节单位定义，只是把它落一张表。
 * EPUB 如果是「大章套小节、子节不是独立文件」的嵌套结构，子节会被合并进同一个 spine 文件对应的
 * 一「章」，标题只保留最先出现的那个，这是已知限制，不在本批解决（见项目对话记录）。
 */
@Entity(
    tableName = "chapters",
    primaryKeys = ["bookId", "chapterIndex"],
    indices = [Index("bookId")],
)
data class ChapterEntity(
    val bookId: String,
    val chapterIndex: Int,
    val title: String,
    /** EPUB 的 spine href；TXT 为空 */
    val href: String = "",
    /** 这一章清洗后的文字长度，供 B5/B6 估算材料量/进度用，不是精确词元数 */
    val charCount: Int = 0,
    val updatedAt: Long = System.currentTimeMillis(),
)

data class BookChapterCount(
    val bookId: String,
    val count: Int,
)

/** 这张表对应的 DDL，供迁移脚本和单元测试共用，避免 SQL 文本两处各写一份、容易对不上。 */
object ChapterSchema {
    const val CREATE_TABLE =
        "CREATE TABLE IF NOT EXISTS `chapters` (" +
            "`bookId` TEXT NOT NULL, `chapterIndex` INTEGER NOT NULL, `title` TEXT NOT NULL, " +
            "`href` TEXT NOT NULL DEFAULT '', `charCount` INTEGER NOT NULL DEFAULT 0, " +
            "`updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`bookId`,`chapterIndex`))"

    const val CREATE_INDEX =
        "CREATE INDEX IF NOT EXISTS `index_chapters_bookId` ON `chapters` (`bookId`)"
}

@Dao
interface ChapterDao {
    @Upsert
    suspend fun upsertAll(rows: List<ChapterEntity>)

    @Query("SELECT * FROM chapters WHERE bookId=:bookId ORDER BY chapterIndex")
    suspend fun forBook(bookId: String): List<ChapterEntity>

    @Query("SELECT COUNT(*) FROM chapters WHERE bookId=:bookId")
    suspend fun countForBook(bookId: String): Int

    @Query("SELECT bookId, COUNT(*) AS count FROM chapters GROUP BY bookId")
    fun observeCounts(): Flow<List<BookChapterCount>>

    @Query("DELETE FROM chapters WHERE bookId=:bookId")
    suspend fun clearBook(bookId: String)
}
