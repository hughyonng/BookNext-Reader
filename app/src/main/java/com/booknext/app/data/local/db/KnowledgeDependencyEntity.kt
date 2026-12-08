package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

enum class KnowledgeBlockKind { DIRECT, AGGREGATED }

enum class KnowledgeBlockStatus { PENDING, RUNNING, COMPLETED, FAILED, STALE }

@Entity(
    tableName = "knowledge_blocks",
    primaryKeys = ["blockId"],
    indices = [
        Index("bookId"),
        Index(value = ["bookId", "blockIndex"], unique = true),
        Index(value = ["bookId", "endChapter"]),
        Index(value = ["bookId", "status"]),
    ],
)
data class KnowledgeBlockEntity(
    val blockId: String,
    val bookId: String,
    val blockIndex: Int,
    val startChapter: Int,
    val endChapter: Int,
    val summary: String = "",
    val kind: String = KnowledgeBlockKind.DIRECT.name,
    val status: String = KnowledgeBlockStatus.PENDING.name,
    val promptVersion: Int,
    val schemaVersion: Int,
    val model: String = "",
    val knowledgeRevision: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * 依赖图：parent 变化后，child 标记 stale 并按需重算。parentType/childType 使用稳定枚举字符串，
 * id 使用对应记录的稳定 ID，不依赖当前章节下标。
 */
@Entity(
    tableName = "knowledge_dependencies",
    indices = [
        Index("bookId"),
        Index(value = ["bookId", "parentType", "parentId"]),
        Index(value = ["bookId", "childType", "childId"]),
        Index(value = ["bookId", "parentType", "parentId", "childType", "childId"], unique = true),
    ],
)
data class KnowledgeDependencyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val bookId: String,
    val parentType: String,
    val parentId: String,
    val childType: String,
    val childId: String,
    val sourceRevision: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
)

object KnowledgeDependencySchema {
    const val CREATE_BLOCKS =
        "CREATE TABLE IF NOT EXISTS `knowledge_blocks` (" +
            "`blockId` TEXT NOT NULL, `bookId` TEXT NOT NULL, `blockIndex` INTEGER NOT NULL, " +
            "`startChapter` INTEGER NOT NULL, `endChapter` INTEGER NOT NULL, `summary` TEXT NOT NULL, " +
            "`kind` TEXT NOT NULL, `status` TEXT NOT NULL, `promptVersion` INTEGER NOT NULL, " +
            "`schemaVersion` INTEGER NOT NULL, `model` TEXT NOT NULL, `knowledgeRevision` INTEGER NOT NULL, " +
            "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`blockId`))"

    const val CREATE_DEPENDENCIES =
        "CREATE TABLE IF NOT EXISTS `knowledge_dependencies` (" +
            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` TEXT NOT NULL, `parentType` TEXT NOT NULL, " +
            "`parentId` TEXT NOT NULL, `childType` TEXT NOT NULL, `childId` TEXT NOT NULL, " +
            "`sourceRevision` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)"

    val CREATE_INDICES = listOf(
        "CREATE INDEX IF NOT EXISTS `index_knowledge_blocks_bookId` ON `knowledge_blocks` (`bookId`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_knowledge_blocks_bookId_blockIndex` ON `knowledge_blocks` (`bookId`, `blockIndex`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_blocks_bookId_endChapter` ON `knowledge_blocks` (`bookId`, `endChapter`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_blocks_bookId_status` ON `knowledge_blocks` (`bookId`, `status`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_dependencies_bookId` ON `knowledge_dependencies` (`bookId`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_dependencies_bookId_parentType_parentId` ON `knowledge_dependencies` (`bookId`, `parentType`, `parentId`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_dependencies_bookId_childType_childId` ON `knowledge_dependencies` (`bookId`, `childType`, `childId`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_knowledge_dependencies_bookId_parentType_parentId_childType_childId` ON `knowledge_dependencies` (`bookId`, `parentType`, `parentId`, `childType`, `childId`)",
    )
}

@Dao
interface KnowledgeDependencyDao {
    @Upsert
    suspend fun upsertBlock(block: KnowledgeBlockEntity)

    @Upsert
    suspend fun upsertBlocks(blocks: List<KnowledgeBlockEntity>)

    @Query(
        "SELECT * FROM knowledge_blocks WHERE bookId=:bookId AND endChapter<=:maxVisibleChapter " +
            "AND status IN ('COMPLETED','STALE') ORDER BY blockIndex",
    )
    suspend fun blocksVisibleAt(bookId: String, maxVisibleChapter: Int): List<KnowledgeBlockEntity>

    @Query("SELECT * FROM knowledge_blocks WHERE bookId=:bookId ORDER BY blockIndex")
    suspend fun blocksFor(bookId: String): List<KnowledgeBlockEntity>

    @Query("SELECT * FROM knowledge_blocks WHERE bookId=:bookId AND status='STALE' ORDER BY blockIndex")
    suspend fun staleBlocks(bookId: String): List<KnowledgeBlockEntity>

    @Query("SELECT COUNT(*) FROM knowledge_blocks WHERE bookId=:bookId AND status='STALE'")
    fun observeStaleBlockCount(bookId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM knowledge_blocks WHERE bookId=:bookId AND status='COMPLETED'")
    fun observeCompletedBlockCount(bookId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM knowledge_blocks WHERE bookId=:bookId AND status='COMPLETED'")
    suspend fun completedBlockCount(bookId: String): Int

    @Query(
        "UPDATE knowledge_blocks SET status='STALE', updatedAt=:now " +
            "WHERE bookId=:bookId AND startChapter<=:chapterIndex AND endChapter>=:chapterIndex",
    )
    suspend fun markBlocksStaleCovering(bookId: String, chapterIndex: Int, now: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDependencies(rows: List<KnowledgeDependencyEntity>)

    @Query(
        "SELECT * FROM knowledge_dependencies WHERE bookId=:bookId AND parentType=:parentType AND parentId=:parentId",
    )
    suspend fun childrenOf(bookId: String, parentType: String, parentId: String): List<KnowledgeDependencyEntity>

    @Query("DELETE FROM knowledge_dependencies WHERE bookId=:bookId AND childType=:childType AND childId=:childId")
    suspend fun deleteDependenciesForChild(bookId: String, childType: String, childId: String)

    @Query("DELETE FROM knowledge_blocks WHERE bookId=:bookId")
    suspend fun clearBlocks(bookId: String)

    @Query("DELETE FROM knowledge_dependencies WHERE bookId=:bookId")
    suspend fun clearDependencies(bookId: String)
}
