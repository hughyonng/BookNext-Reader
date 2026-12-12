package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * 每一次真实模型抽取尝试的逐章审计记录。
 *
 * 它不替代 [KnowledgeLocalPassEntity]：本地/速度模式仍把三遍原始输出保存在
 * knowledge_local_passes 以支持断点续跑；本表记录在线整批、速度三遍和重试共同使用的
 * 完成度、finish_reason 与协议版本，供进度和质量报告使用。
 */
@Entity(
    tableName = "knowledge_extraction_attempts",
    indices = [
        Index(value = ["bookId", "stableChapterId"]),
        Index(value = ["bookId", "chapterIndex"]),
        Index(value = ["bookId", "status"]),
        Index(value = ["bookId", "passIndex"]),
    ],
)
data class KnowledgeExtractionAttemptEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val bookId: String,
    val stableChapterId: String,
    val chapterIndex: Int,
    val mode: String,
    val passIndex: Int,
    val status: String,
    val finishReason: String?,
    val validationState: String,
    val promptVersion: Int,
    val schemaVersion: Int,
    val model: String,
    val errorCode: String?,
    val startedAt: Long,
    val updatedAt: Long,
)

object KnowledgeExtractionAttemptMode {
    const val DIRECT = "direct"
    const val MULTI_PASS = "multi_pass"
    const val EVENT_PRESENCE = "event_presence"
    const val EVENT_FALLBACK = "event_fallback"
    const val EVENT_REFINEMENT = "event_refinement"
}

object KnowledgeExtractionAttemptSchema {
    const val CREATE_TABLE =
        "CREATE TABLE IF NOT EXISTS `knowledge_extraction_attempts` (" +
            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` TEXT NOT NULL, " +
            "`stableChapterId` TEXT NOT NULL, `chapterIndex` INTEGER NOT NULL, `mode` TEXT NOT NULL, " +
            "`passIndex` INTEGER NOT NULL, `status` TEXT NOT NULL, `finishReason` TEXT, " +
            "`validationState` TEXT NOT NULL, `promptVersion` INTEGER NOT NULL, " +
            "`schemaVersion` INTEGER NOT NULL, `model` TEXT NOT NULL, `errorCode` TEXT, " +
            "`startedAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"

    val CREATE_INDICES = listOf(
        "CREATE INDEX IF NOT EXISTS `index_knowledge_extraction_attempts_bookId_stableChapterId` " +
            "ON `knowledge_extraction_attempts` (`bookId`, `stableChapterId`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_extraction_attempts_bookId_chapterIndex` " +
            "ON `knowledge_extraction_attempts` (`bookId`, `chapterIndex`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_extraction_attempts_bookId_status` " +
            "ON `knowledge_extraction_attempts` (`bookId`, `status`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_extraction_attempts_bookId_passIndex` " +
            "ON `knowledge_extraction_attempts` (`bookId`, `passIndex`)",
    )
}

@Dao
interface KnowledgeExtractionAttemptDao {
    @Insert
    suspend fun insertAll(rows: List<KnowledgeExtractionAttemptEntity>): List<Long>

    @Query(
        "SELECT * FROM knowledge_extraction_attempts " +
            "WHERE bookId=:bookId ORDER BY id DESC LIMIT :limit",
    )
    suspend fun recentForBook(bookId: String, limit: Int = 200): List<KnowledgeExtractionAttemptEntity>

    @Query(
        "SELECT * FROM knowledge_extraction_attempts " +
            "WHERE bookId=:bookId AND chapterIndex=:chapterIndex ORDER BY id DESC",
    )
    suspend fun forChapter(bookId: String, chapterIndex: Int): List<KnowledgeExtractionAttemptEntity>

    @Query(
        "SELECT COUNT(*) FROM knowledge_extraction_attempts " +
            "WHERE bookId=:bookId AND finishReason='length'",
    )
    suspend fun truncatedCount(bookId: String): Int

    @Query(
        "SELECT COUNT(*) FROM knowledge_extraction_attempts " +
            "WHERE bookId=:bookId AND status=:status",
    )
    suspend fun countByStatus(bookId: String, status: String): Int

    @Query("DELETE FROM knowledge_extraction_attempts WHERE bookId=:bookId")
    suspend fun clearForBook(bookId: String)
}
