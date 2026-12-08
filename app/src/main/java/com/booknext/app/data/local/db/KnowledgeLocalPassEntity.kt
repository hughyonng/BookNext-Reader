package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Upsert

/**
 * 本机模型或在线小模型的一章分三遍建立知识库。每一遍的原始结构化结果先独立持久化，
 * 三遍齐全后再合并写入正式知识表；因此暂停或进程重启不会丢掉前一遍结果。
 */
@Entity(
    tableName = "knowledge_local_passes",
    primaryKeys = ["bookId", "stableChapterId", "passIndex"],
    indices = [
        Index(value = ["bookId", "chapterIndex"]),
        Index(value = ["bookId", "contentHash"]),
    ],
)
data class KnowledgeLocalPassEntity(
    val bookId: String,
    val stableChapterId: String,
    val chapterIndex: Int,
    val passIndex: Int,
    val contentHash: String,
    val rawOutput: String,
    val model: String,
    val promptVersion: Int,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Dao
interface KnowledgeLocalPassDao {
    @Upsert
    suspend fun upsert(pass: KnowledgeLocalPassEntity)

    @Query(
        "SELECT * FROM knowledge_local_passes " +
            "WHERE bookId=:bookId AND stableChapterId=:stableChapterId AND contentHash=:contentHash " +
            "ORDER BY passIndex",
    )
    suspend fun passesFor(
        bookId: String,
        stableChapterId: String,
        contentHash: String,
    ): List<KnowledgeLocalPassEntity>

    @Query(
        "DELETE FROM knowledge_local_passes " +
            "WHERE bookId=:bookId AND stableChapterId=:stableChapterId",
    )
    suspend fun clearForChapter(bookId: String, stableChapterId: String)

    @Query("DELETE FROM knowledge_local_passes WHERE bookId=:bookId")
    suspend fun clearForBook(bookId: String)
}

object KnowledgeLocalPassSchema {
    const val CREATE_TABLE =
        "CREATE TABLE IF NOT EXISTS `knowledge_local_passes` (" +
            "`bookId` TEXT NOT NULL, `stableChapterId` TEXT NOT NULL, `chapterIndex` INTEGER NOT NULL, " +
            "`passIndex` INTEGER NOT NULL, `contentHash` TEXT NOT NULL, `rawOutput` TEXT NOT NULL, " +
            "`model` TEXT NOT NULL, `promptVersion` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`bookId`,`stableChapterId`,`passIndex`))"

    val CREATE_INDICES = listOf(
        "CREATE INDEX IF NOT EXISTS `index_knowledge_local_passes_bookId_chapterIndex` " +
            "ON `knowledge_local_passes` (`bookId`, `chapterIndex`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_local_passes_bookId_contentHash` " +
            "ON `knowledge_local_passes` (`bookId`, `contentHash`)",
    )
}
