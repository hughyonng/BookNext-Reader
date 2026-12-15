package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Upsert

/**
 * 已处理的高置信别名冲突记录。
 *
 * 同一个别名可以被两个不同类型实体合法共享，例如人物绰号和物品同名。P0 不要求这种同名
 * 异义被错误合并，但要求系统留下明确结论，不能让它们一直停留在“未处理冲突”状态。
 */
@Entity(
    tableName = "knowledge_alias_resolutions",
    primaryKeys = ["bookId", "normalizedAlias", "firstEntityId", "secondEntityId"],
    indices = [
        Index(value = ["bookId"]),
        Index(value = ["bookId", "normalizedAlias"]),
    ],
)
data class KnowledgeAliasResolutionEntity(
    val bookId: String,
    val normalizedAlias: String,
    val firstEntityId: String,
    val secondEntityId: String,
    /** `CONFIRMED_DISTINCT`：同名不同实体，检索时继续禁止自动扩展。 */
    val resolution: String,
    val reason: String,
    val resolver: String,
    val evidenceId: String? = null,
    val resolvedAt: Long = System.currentTimeMillis(),
)

object KnowledgeAliasResolutionValues {
    const val CONFIRMED_DISTINCT = "CONFIRMED_DISTINCT"
    const val SYSTEM_POLICY = "SYSTEM_POLICY"
    const val MANUAL = "MANUAL"
}

object KnowledgeAliasResolutionSchema {
    const val CREATE_TABLE =
        "CREATE TABLE IF NOT EXISTS `knowledge_alias_resolutions` (" +
            "`bookId` TEXT NOT NULL, `normalizedAlias` TEXT NOT NULL, " +
            "`firstEntityId` TEXT NOT NULL, `secondEntityId` TEXT NOT NULL, " +
            "`resolution` TEXT NOT NULL, `reason` TEXT NOT NULL, `resolver` TEXT NOT NULL, " +
            "`evidenceId` TEXT, `resolvedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`bookId`,`normalizedAlias`,`firstEntityId`,`secondEntityId`))"

    val CREATE_INDICES = listOf(
        "CREATE INDEX IF NOT EXISTS `index_knowledge_alias_resolutions_bookId` " +
            "ON `knowledge_alias_resolutions` (`bookId`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_alias_resolutions_bookId_normalizedAlias` " +
            "ON `knowledge_alias_resolutions` (`bookId`, `normalizedAlias`)",
    )
}

@Dao
interface KnowledgeAliasResolutionDao {
    @Upsert
    suspend fun upsertAll(rows: List<KnowledgeAliasResolutionEntity>)

    @Query(
        "SELECT * FROM knowledge_alias_resolutions WHERE bookId=:bookId " +
            "ORDER BY normalizedAlias, firstEntityId, secondEntityId",
    )
    suspend fun forBook(bookId: String): List<KnowledgeAliasResolutionEntity>

    @Query("DELETE FROM knowledge_alias_resolutions WHERE bookId=:bookId")
    suspend fun clearForBook(bookId: String)
}
