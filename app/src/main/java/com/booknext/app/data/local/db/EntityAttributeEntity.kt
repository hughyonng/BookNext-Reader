package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Upsert

@Entity(
    tableName = "entity_attributes",
    primaryKeys = ["bookId", "entityId", "key"],
    indices = [
        Index(value = ["bookId", "entityId"]),
        Index(value = ["bookId", "key", "value"]),
    ],
)
data class EntityAttributeEntity(
    val bookId: String,
    val entityId: String,
    val key: String,
    val value: String,
    val confidence: String = KnowledgeConfidence.MEDIUM.name,
    val evidenceId: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
)

object EntityAttributeSchema {
    const val CREATE_TABLE =
        "CREATE TABLE IF NOT EXISTS `entity_attributes` (" +
            "`bookId` TEXT NOT NULL, `entityId` TEXT NOT NULL, `key` TEXT NOT NULL, " +
            "`value` TEXT NOT NULL, `confidence` TEXT NOT NULL, `evidenceId` TEXT, " +
            "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`bookId`,`entityId`,`key`))"

    val CREATE_INDICES = listOf(
        "CREATE INDEX IF NOT EXISTS `index_entity_attributes_bookId_entityId` " +
            "ON `entity_attributes` (`bookId`, `entityId`)",
        "CREATE INDEX IF NOT EXISTS `index_entity_attributes_bookId_key_value` " +
            "ON `entity_attributes` (`bookId`, `key`, `value`)",
    )
}

object EntityAttributeKey {
    const val ITEM_NAME = "itemName"
    const val ITEM_CLASS = "itemClass"
    const val IMPORTANCE = "importance"
    const val QUALITY_STATUS = "qualityStatus"
    const val QUALITY_REASON = "qualityReason"
    const val SOURCE_CHAPTER = "sourceChapterIndex"
}

object EntityQualityStatus {
    const val ACCEPTED = "ACCEPTED"
    const val FILTERED_QUALITY = "FILTERED_QUALITY"
}

@Dao
interface EntityAttributeDao {
    @Upsert
    suspend fun upsertAll(rows: List<EntityAttributeEntity>)

    @Query("SELECT * FROM entity_attributes WHERE bookId=:bookId AND entityId=:entityId ORDER BY key")
    suspend fun forEntity(bookId: String, entityId: String): List<EntityAttributeEntity>

    @Query("SELECT * FROM entity_attributes WHERE bookId=:bookId AND key=:key AND value=:value")
    suspend fun forBookKeyValue(bookId: String, key: String, value: String): List<EntityAttributeEntity>

    @Query(
        "SELECT COUNT(*) FROM entity_attributes " +
            "WHERE bookId=:bookId AND key=:key AND value=:qualityStatus",
    )
    suspend fun countByValue(bookId: String, key: String, qualityStatus: String): Int

    @Query("DELETE FROM entity_attributes WHERE bookId=:bookId AND entityId=:entityId")
    suspend fun deleteEntity(bookId: String, entityId: String)

    @Query("DELETE FROM entity_attributes WHERE bookId=:bookId")
    suspend fun clearBook(bookId: String)
}
