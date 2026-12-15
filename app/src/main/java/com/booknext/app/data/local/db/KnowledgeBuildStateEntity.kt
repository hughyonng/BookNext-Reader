package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** 书级知识库任务状态。逐章成功/失败仍由章节表决定，这里只保存可观察的任务快照。 */
@Entity(
    tableName = "book_knowledge_state",
    primaryKeys = ["bookId"],
    indices = [Index("status"), Index("updatedAt")],
)
data class KnowledgeBuildStateEntity(
    val bookId: String,
    val status: String = KnowledgeBuildStatus.PENDING,
    val phase: String = KnowledgeBuildLevel.L1,
    val pauseReason: String? = null,
    val currentChapterIndex: Int = 0,
    val currentBlockStart: Int = 0,
    val currentBlockEnd: Int = 0,
    val doneChapters: Int = 0,
    val failedChapters: Int = 0,
    val sourceMissingChapters: Int = 0,
    val totalChapters: Int = 0,
    val l1DoneBlocks: Int = 0,
    val l1TotalBlocks: Int = 0,
    val l2DoneChapters: Int = 0,
    val l3GeneratedChapters: Int = 0,
    val continuousCoverageEnd: Int = -1,
    val activeModel: String = "",
    val lastError: String? = null,
    val startedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val completedAt: Long = 0L,
)

/** 追加式任务历史，不覆盖旧事件。 */
@Entity(
    tableName = "book_knowledge_run_events",
    indices = [Index("bookId"), Index("createdAt")],
)
data class KnowledgeRunEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val bookId: String,
    val eventType: String,
    val pauseReason: String? = null,
    val chapterIndex: Int? = null,
    val blockStart: Int? = null,
    val blockEnd: Int? = null,
    val message: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * 运行时章节序号和稳定章节身份的映射。stableChapterId 首次分配后保持不变，chapterIndex 只代表
 * 当前书文件中的位置；分章或 spine 变化时通过规范化内容哈希和序列对齐继承 stableChapterId。
 */
@Entity(
    tableName = "chapter_identity_map",
    primaryKeys = ["bookId", "stableChapterId"],
    indices = [
        Index(value = ["bookId", "chapterIndex"], unique = true),
        Index(value = ["bookId", "normalizedContentHash"]),
    ],
)
data class ChapterIdentityEntity(
    val bookId: String,
    val stableChapterId: String,
    val chapterIndex: Int,
    val title: String = "",
    val normalizedContentHash: String = "",
    val normalizedCharCount: Int = 0,
    val sourceHref: String = "",
    val charStart: Long = 0L,
    val charEnd: Long = 0L,
    val identityVersion: Int = 1,
    val updatedAt: Long = System.currentTimeMillis(),
)

object KnowledgeBuildStatus {
    const val PENDING = "pending"
    const val RUNNING = "running"
    const val PAUSED = "paused"
    const val RETRY_WAIT = "retry_wait"
    const val FAILED = "failed"
    const val COMPLETED = "completed"

    private val allowed = setOf(PENDING, RUNNING, PAUSED, RETRY_WAIT, FAILED, COMPLETED)

    fun requireValid(value: String): String {
        require(value in allowed) { "Unknown knowledge build status: $value" }
        return value
    }
}

object KnowledgeBuildLevel {
    const val L1 = "l1"
    const val L2 = "l2"
    const val L3 = "l3"
}

object KnowledgePauseReason {
    const val USER = "user"
    const val BOOK_SWITCH = "book_switch"
    const val THERMAL = "thermal"
    const val NETWORK = "network"
    const val RATE_LIMIT = "rate_limit"
    const val CONTENT_FILTER = "content_filter"
    const val APP_RESTART = "app_restart"
    const val MODEL_SWITCH = "model_switch"
    const val INTERACTIVE = "interactive"
}

object KnowledgeRunEventType {
    const val STARTED = "started"
    const val RESUMED = "resumed"
    const val PAUSED = "paused"
    const val RETRY_WAIT = "retry_wait"
    const val CHAPTER_DONE = "chapter_done"
    const val BLOCK_FAILED = "block_failed"
    const val FAILED = "failed"
    const val COMPLETED = "completed"
    const val LEGACY_BACKFILLED = "legacy_backfilled"
}

object KnowledgeBuildStateSchema {
    const val CREATE_STATE =
        "CREATE TABLE IF NOT EXISTS `book_knowledge_state` (" +
            "`bookId` TEXT NOT NULL, `status` TEXT NOT NULL, `phase` TEXT NOT NULL, `pauseReason` TEXT, " +
            "`currentChapterIndex` INTEGER NOT NULL, `currentBlockStart` INTEGER NOT NULL, `currentBlockEnd` INTEGER NOT NULL, " +
            "`doneChapters` INTEGER NOT NULL, `failedChapters` INTEGER NOT NULL, `totalChapters` INTEGER NOT NULL, " +
            "`l1DoneBlocks` INTEGER NOT NULL, `l1TotalBlocks` INTEGER NOT NULL, `l2DoneChapters` INTEGER NOT NULL, " +
            "`l3GeneratedChapters` INTEGER NOT NULL, `continuousCoverageEnd` INTEGER NOT NULL, " +
            "`activeModel` TEXT NOT NULL, `lastError` TEXT, " +
            "`startedAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `completedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`bookId`))"

    const val CREATE_RUN_EVENTS =
        "CREATE TABLE IF NOT EXISTS `book_knowledge_run_events` (" +
            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` TEXT NOT NULL, `eventType` TEXT NOT NULL, " +
            "`pauseReason` TEXT, `chapterIndex` INTEGER, `blockStart` INTEGER, `blockEnd` INTEGER, " +
            "`message` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)"

    const val CREATE_IDENTITY =
        "CREATE TABLE IF NOT EXISTS `chapter_identity_map` (" +
            "`bookId` TEXT NOT NULL, `stableChapterId` TEXT NOT NULL, `chapterIndex` INTEGER NOT NULL, " +
            "`title` TEXT NOT NULL, `normalizedContentHash` TEXT NOT NULL, `normalizedCharCount` INTEGER NOT NULL, " +
            "`sourceHref` TEXT NOT NULL, " +
            "`charStart` INTEGER NOT NULL, `charEnd` INTEGER NOT NULL, `identityVersion` INTEGER NOT NULL, " +
            "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`bookId`,`stableChapterId`))"

    val CREATE_INDICES = listOf(
        "CREATE INDEX IF NOT EXISTS `index_book_knowledge_state_status` ON `book_knowledge_state` (`status`)",
        "CREATE INDEX IF NOT EXISTS `index_book_knowledge_state_updatedAt` ON `book_knowledge_state` (`updatedAt`)",
        "CREATE INDEX IF NOT EXISTS `index_book_knowledge_run_events_bookId` ON `book_knowledge_run_events` (`bookId`)",
        "CREATE INDEX IF NOT EXISTS `index_book_knowledge_run_events_createdAt` ON `book_knowledge_run_events` (`createdAt`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_chapter_identity_map_bookId_chapterIndex` ON `chapter_identity_map` (`bookId`, `chapterIndex`)",
        "CREATE INDEX IF NOT EXISTS `index_chapter_identity_map_bookId_normalizedContentHash` ON `chapter_identity_map` (`bookId`, `normalizedContentHash`)",
    )
}

@Dao
interface KnowledgeBuildStateDao {
    @Upsert
    suspend fun upsertState(state: KnowledgeBuildStateEntity)

    @Query("SELECT * FROM book_knowledge_state WHERE bookId=:bookId LIMIT 1")
    suspend fun stateFor(bookId: String): KnowledgeBuildStateEntity?

    @Query("SELECT * FROM book_knowledge_state WHERE bookId=:bookId LIMIT 1")
    fun observeState(bookId: String): Flow<KnowledgeBuildStateEntity?>

    @Query("SELECT * FROM book_knowledge_state ORDER BY updatedAt DESC")
    fun observeAllStates(): Flow<List<KnowledgeBuildStateEntity>>

    @Query("SELECT * FROM book_knowledge_state ORDER BY updatedAt DESC")
    suspend fun allStates(): List<KnowledgeBuildStateEntity>

    @Query("SELECT * FROM book_knowledge_state WHERE status IN ('running','retry_wait') ORDER BY updatedAt DESC")
    suspend fun activeStates(): List<KnowledgeBuildStateEntity>

    @Query("DELETE FROM book_knowledge_state WHERE bookId=:bookId")
    suspend fun clearState(bookId: String)

    @Insert
    suspend fun insertEvent(event: KnowledgeRunEventEntity): Long

    @Query("SELECT * FROM book_knowledge_run_events WHERE bookId=:bookId ORDER BY createdAt DESC, id DESC LIMIT :limit")
    suspend fun recentEvents(bookId: String, limit: Int = 100): List<KnowledgeRunEventEntity>

    @Query("SELECT * FROM book_knowledge_run_events WHERE bookId=:bookId ORDER BY createdAt DESC, id DESC LIMIT :limit")
    fun observeRecentEvents(bookId: String, limit: Int = 20): Flow<List<KnowledgeRunEventEntity>>

    @Query("SELECT COUNT(*) FROM book_knowledge_run_events WHERE bookId=:bookId AND eventType=:eventType")
    suspend fun eventCount(bookId: String, eventType: String): Int

    @Query("DELETE FROM book_knowledge_run_events WHERE bookId=:bookId")
    suspend fun clearEvents(bookId: String)

    @Upsert
    suspend fun upsertIdentity(row: ChapterIdentityEntity)

    @Upsert
    suspend fun upsertIdentities(rows: List<ChapterIdentityEntity>)

    /**
     * 章节重排后，旧映射暂时仍占着 stableChapterId 和 chapterIndex 两个唯一键。
     * 统一在事务内替换，避免逐行 upsert 时触发唯一键冲突。
     */
    @Transaction
    suspend fun replaceIdentities(bookId: String, rows: List<ChapterIdentityEntity>) {
        clearIdentities(bookId)
        upsertIdentities(rows)
    }

    @Query("SELECT * FROM chapter_identity_map WHERE bookId=:bookId ORDER BY chapterIndex")
    suspend fun identitiesFor(bookId: String): List<ChapterIdentityEntity>

    @Query("SELECT * FROM chapter_identity_map WHERE bookId=:bookId AND chapterIndex=:chapterIndex LIMIT 1")
    suspend fun identityAt(bookId: String, chapterIndex: Int): ChapterIdentityEntity?

    @Query("SELECT * FROM chapter_identity_map WHERE bookId=:bookId AND stableChapterId=:stableChapterId LIMIT 1")
    suspend fun identityById(bookId: String, stableChapterId: String): ChapterIdentityEntity?

    @Query("DELETE FROM chapter_identity_map WHERE bookId=:bookId")
    suspend fun clearIdentities(bookId: String)
}
