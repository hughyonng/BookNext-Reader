package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

/** 章节来源的持久化快照；正文提取和阅读进度都可以据此忽略明确的前置页。 */
@Entity(
    tableName = "chapter_source_meta",
    primaryKeys = ["bookId", "stableChapterId"],
    indices = [
        Index(value = ["bookId", "chapterIndex"]),
        Index(value = ["bookId", "sourceKind"]),
    ],
)
data class ChapterSourceMetaEntity(
    val bookId: String,
    val stableChapterId: String,
    val chapterIndex: Int,
    val sourceKind: String,
    val confidence: String,
    val reason: String,
    val updatedAt: Long = System.currentTimeMillis(),
)

object ChapterSourceMetaSchema {
    const val CREATE_TABLE =
        "CREATE TABLE IF NOT EXISTS `chapter_source_meta` (" +
            "`bookId` TEXT NOT NULL, `stableChapterId` TEXT NOT NULL, `chapterIndex` INTEGER NOT NULL, " +
            "`sourceKind` TEXT NOT NULL, `confidence` TEXT NOT NULL, `reason` TEXT NOT NULL, " +
            "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`bookId`,`stableChapterId`))"

    val CREATE_INDICES = listOf(
        "CREATE INDEX IF NOT EXISTS `index_chapter_source_meta_bookId_chapterIndex` " +
            "ON `chapter_source_meta` (`bookId`, `chapterIndex`)",
        "CREATE INDEX IF NOT EXISTS `index_chapter_source_meta_bookId_sourceKind` " +
            "ON `chapter_source_meta` (`bookId`, `sourceKind`)",
    )
}

@Dao
interface ChapterSourceMetaDao {
    @Upsert
    suspend fun upsertAll(rows: List<ChapterSourceMetaEntity>)

    @Query("SELECT * FROM chapter_source_meta WHERE bookId=:bookId ORDER BY chapterIndex")
    suspend fun forBook(bookId: String): List<ChapterSourceMetaEntity>

    @Transaction
    suspend fun replaceForBook(bookId: String, rows: List<ChapterSourceMetaEntity>) {
        deleteForBook(bookId)
        if (rows.isNotEmpty()) upsertAll(rows)
    }

    @Query("DELETE FROM chapter_source_meta WHERE bookId=:bookId")
    suspend fun deleteForBook(bookId: String)
}
