package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert

enum class KnowledgeEntityType { PERSON, PLACE, FACTION, ITEM }

enum class KnowledgeConfidence { HIGH, MEDIUM, LOW }

enum class KnowledgeType {
    EXPLICIT,
    INFERRED,
    UNCERTAIN,
    CONTRADICTED,
    LOCAL_FALLBACK,
    LEGACY_UNVERIFIED,
}

enum class EntityMentionStatus { PENDING, RESOLVED, SUSPECTED, FAILED, FILTERED_QUALITY }

@Entity(
    tableName = "canonical_entities",
    primaryKeys = ["entityId"],
    indices = [
        Index("bookId"),
        Index(value = ["bookId", "entityType"]),
        Index(value = ["bookId", "canonicalName"]),
    ],
)
data class CanonicalEntityEntity(
    val entityId: String,
    val bookId: String,
    val entityType: String,
    val canonicalName: String,
    val firstSeenChapterIndex: Int,
    val lastSeenChapterIndex: Int,
    val firstSeenStableChapterId: String,
    val knowledgeRevision: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "entity_aliases",
    indices = [
        Index("bookId"),
        Index(value = ["bookId", "entityId"]),
        Index(value = ["bookId", "normalizedAlias"]),
    ],
)
data class EntityAliasEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val bookId: String,
    val entityId: String,
    val aliasText: String,
    val normalizedAlias: String,
    val firstSeenChapterIndex: Int,
    val confidence: String = KnowledgeConfidence.HIGH.name,
    val evidenceId: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "chapter_entity_mentions",
    indices = [
        Index("bookId"),
        Index(value = ["bookId", "stableChapterId"]),
        Index(value = ["bookId", "normalizedAlias"]),
        Index(value = ["bookId", "entityId"]),
    ],
)
data class ChapterEntityMentionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val bookId: String,
    val stableChapterId: String,
    val chapterIndex: Int,
    val entityId: String? = null,
    val rawNameInChapter: String,
    val normalizedAlias: String,
    val roleInChapter: String = "",
    val charStart: Long = 0L,
    val charEnd: Long = 0L,
    val evidenceId: String? = null,
    val status: String = EntityMentionStatus.PENDING.name,
    val confidence: String = KnowledgeConfidence.LOW.name,
    val knowledgeRevision: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis(),
)

object KnowledgeEvidenceOffsetBasis {
    const val RAW_CHAPTER = "raw_chapter"
    const val NORMALIZED_CHAPTER = "normalized_chapter"
    const val UNKNOWN = "unknown"
}

object KnowledgeEvidenceOffsetSource {
    const val PERSISTED = "persisted"
    const val QUOTE_LOOKUP_UNIQUE = "quote_lookup_unique"
    const val QUOTE_LOOKUP_ORDERED = "quote_lookup_ordered"
    const val LEGACY_MISSING = "legacy_missing"
    const val UNRESOLVED = "unresolved"
}

@Entity(
    tableName = "entity_suspected_links",
    indices = [
        Index("bookId"),
        Index(value = ["bookId", "status"]),
        Index(value = ["bookId", "candidateEntityId"]),
    ],
)
data class EntitySuspectedLinkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val bookId: String,
    val aliasText: String,
    val normalizedAlias: String,
    val candidateEntityId: String?,
    val suggestedCanonicalEntityId: String?,
    val confidence: String = KnowledgeConfidence.MEDIUM.name,
    val evidenceId: String? = null,
    val status: String = "pending",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "knowledge_evidence",
    primaryKeys = ["evidenceId"],
    indices = [
        Index("bookId"),
        Index(value = ["bookId", "stableChapterId"]),
        Index(value = ["bookId", "chapterIndex"]),
    ],
)
data class KnowledgeEvidenceEntity(
    val evidenceId: String,
    val bookId: String,
    val stableChapterId: String,
    val chapterIndex: Int,
    val formatType: String,
    val locatorType: String,
    val locatorData: String,
    val quoteText: String,
    val normalizedText: String,
    val beforeText: String = "",
    val afterText: String = "",
    val contentHash: String = "",
    val charStart: Long = 0L,
    val charEnd: Long = 0L,
    val sourceContentHash: String = "",
    val offsetBasis: String = KnowledgeEvidenceOffsetBasis.UNKNOWN,
    val offsetSource: String = KnowledgeEvidenceOffsetSource.LEGACY_MISSING,
    val createdAt: Long = System.currentTimeMillis(),
)

object KnowledgeEntityGraphSchema {
    val CREATE_TABLES = listOf(
        "CREATE TABLE IF NOT EXISTS `canonical_entities` (" +
            "`entityId` TEXT NOT NULL, `bookId` TEXT NOT NULL, `entityType` TEXT NOT NULL, " +
            "`canonicalName` TEXT NOT NULL, `firstSeenChapterIndex` INTEGER NOT NULL, " +
            "`lastSeenChapterIndex` INTEGER NOT NULL, `firstSeenStableChapterId` TEXT NOT NULL, " +
            "`knowledgeRevision` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`entityId`))",
        "CREATE TABLE IF NOT EXISTS `entity_aliases` (" +
            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` TEXT NOT NULL, `entityId` TEXT NOT NULL, " +
            "`aliasText` TEXT NOT NULL, `normalizedAlias` TEXT NOT NULL, `firstSeenChapterIndex` INTEGER NOT NULL, " +
            "`confidence` TEXT NOT NULL, `evidenceId` TEXT, `updatedAt` INTEGER NOT NULL)",
        "CREATE TABLE IF NOT EXISTS `chapter_entity_mentions` (" +
            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` TEXT NOT NULL, `stableChapterId` TEXT NOT NULL, " +
            "`chapterIndex` INTEGER NOT NULL, `entityId` TEXT, `rawNameInChapter` TEXT NOT NULL, " +
            "`normalizedAlias` TEXT NOT NULL, `roleInChapter` TEXT NOT NULL, `charStart` INTEGER NOT NULL, " +
            "`charEnd` INTEGER NOT NULL, `evidenceId` TEXT, `status` TEXT NOT NULL, `confidence` TEXT NOT NULL, " +
            "`knowledgeRevision` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
        "CREATE TABLE IF NOT EXISTS `entity_suspected_links` (" +
            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` TEXT NOT NULL, `aliasText` TEXT NOT NULL, " +
            "`normalizedAlias` TEXT NOT NULL, `candidateEntityId` TEXT, `suggestedCanonicalEntityId` TEXT, " +
            "`confidence` TEXT NOT NULL, `evidenceId` TEXT, `status` TEXT NOT NULL, " +
            "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
        "CREATE TABLE IF NOT EXISTS `knowledge_evidence` (" +
            "`evidenceId` TEXT NOT NULL, `bookId` TEXT NOT NULL, `stableChapterId` TEXT NOT NULL, " +
            "`chapterIndex` INTEGER NOT NULL, `formatType` TEXT NOT NULL, `locatorType` TEXT NOT NULL, " +
            "`locatorData` TEXT NOT NULL, `quoteText` TEXT NOT NULL, `normalizedText` TEXT NOT NULL, " +
            "`beforeText` TEXT NOT NULL, `afterText` TEXT NOT NULL, `contentHash` TEXT NOT NULL, " +
            "`charStart` INTEGER NOT NULL, `charEnd` INTEGER NOT NULL, " +
            "`sourceContentHash` TEXT NOT NULL, `offsetBasis` TEXT NOT NULL, `offsetSource` TEXT NOT NULL, " +
            "`createdAt` INTEGER NOT NULL, PRIMARY KEY(`evidenceId`))",
    )

    val CREATE_INDICES = listOf(
        "CREATE INDEX IF NOT EXISTS `index_canonical_entities_bookId` ON `canonical_entities` (`bookId`)",
        "CREATE INDEX IF NOT EXISTS `index_canonical_entities_bookId_entityType` ON `canonical_entities` (`bookId`, `entityType`)",
        "CREATE INDEX IF NOT EXISTS `index_canonical_entities_bookId_canonicalName` ON `canonical_entities` (`bookId`, `canonicalName`)",
        "CREATE INDEX IF NOT EXISTS `index_entity_aliases_bookId` ON `entity_aliases` (`bookId`)",
        "CREATE INDEX IF NOT EXISTS `index_entity_aliases_bookId_entityId` ON `entity_aliases` (`bookId`, `entityId`)",
        "CREATE INDEX IF NOT EXISTS `index_entity_aliases_bookId_normalizedAlias` ON `entity_aliases` (`bookId`, `normalizedAlias`)",
        "CREATE INDEX IF NOT EXISTS `index_chapter_entity_mentions_bookId` ON `chapter_entity_mentions` (`bookId`)",
        "CREATE INDEX IF NOT EXISTS `index_chapter_entity_mentions_bookId_stableChapterId` ON `chapter_entity_mentions` (`bookId`, `stableChapterId`)",
        "CREATE INDEX IF NOT EXISTS `index_chapter_entity_mentions_bookId_normalizedAlias` ON `chapter_entity_mentions` (`bookId`, `normalizedAlias`)",
        "CREATE INDEX IF NOT EXISTS `index_chapter_entity_mentions_bookId_entityId` ON `chapter_entity_mentions` (`bookId`, `entityId`)",
        "CREATE INDEX IF NOT EXISTS `index_entity_suspected_links_bookId` ON `entity_suspected_links` (`bookId`)",
        "CREATE INDEX IF NOT EXISTS `index_entity_suspected_links_bookId_status` ON `entity_suspected_links` (`bookId`, `status`)",
        "CREATE INDEX IF NOT EXISTS `index_entity_suspected_links_bookId_candidateEntityId` ON `entity_suspected_links` (`bookId`, `candidateEntityId`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_evidence_bookId` ON `knowledge_evidence` (`bookId`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_evidence_bookId_stableChapterId` ON `knowledge_evidence` (`bookId`, `stableChapterId`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_evidence_bookId_chapterIndex` ON `knowledge_evidence` (`bookId`, `chapterIndex`)",
    )
}

@Dao
interface KnowledgeEntityGraphDao {
    @Upsert
    suspend fun upsertEntity(entity: CanonicalEntityEntity)

    @Upsert
    suspend fun upsertEntities(entities: List<CanonicalEntityEntity>)

    @Upsert
    suspend fun upsertAlias(alias: EntityAliasEntity)

    @Insert
    suspend fun insertMention(mention: ChapterEntityMentionEntity): Long

    @Insert
    suspend fun insertSuspectedLink(link: EntitySuspectedLinkEntity): Long

    @Query(
        "SELECT * FROM entity_suspected_links WHERE bookId=:bookId AND status='pending' " +
            "AND (evidenceId IS NULL OR evidenceId IN (" +
            "SELECT evidenceId FROM knowledge_evidence WHERE bookId=:bookId AND chapterIndex<=:maxVisibleChapter)) " +
            "ORDER BY createdAt, id",
    )
    suspend fun suspectedVisibleAt(bookId: String, maxVisibleChapter: Int): List<EntitySuspectedLinkEntity>

    @Query("SELECT DISTINCT normalizedAlias FROM entity_suspected_links WHERE bookId=:bookId AND status IN ('pending','rejected')")
    suspend fun blockedAliases(bookId: String): List<String>

    @Upsert
    suspend fun upsertEvidence(evidence: KnowledgeEvidenceEntity)

    @Upsert
    suspend fun upsertEvidenceAll(evidence: List<KnowledgeEvidenceEntity>)

    @Query(
        "SELECT * FROM canonical_entities e WHERE e.bookId=:bookId AND (" +
            "e.firstSeenChapterIndex<=:maxVisibleChapter OR " +
            "EXISTS (SELECT 1 FROM entity_aliases a WHERE a.entityId=e.entityId AND a.firstSeenChapterIndex<=:maxVisibleChapter) OR " +
            "EXISTS (SELECT 1 FROM chapter_entity_mentions m WHERE m.entityId=e.entityId AND m.chapterIndex<=:maxVisibleChapter)" +
            ") ORDER BY e.canonicalName",
    )
    suspend fun entitiesVisibleAt(bookId: String, maxVisibleChapter: Int): List<CanonicalEntityEntity>

    @Query(
        "SELECT * FROM entity_aliases WHERE bookId=:bookId AND firstSeenChapterIndex<=:maxVisibleChapter " +
            "ORDER BY firstSeenChapterIndex, normalizedAlias",
    )
    suspend fun aliasesVisibleAt(bookId: String, maxVisibleChapter: Int): List<EntityAliasEntity>

    @Query(
        "SELECT * FROM chapter_entity_mentions WHERE bookId=:bookId AND chapterIndex<=:maxVisibleChapter " +
            "ORDER BY chapterIndex, charStart, id",
    )
    suspend fun mentionsVisibleAt(bookId: String, maxVisibleChapter: Int): List<ChapterEntityMentionEntity>

    @Query("SELECT * FROM knowledge_evidence WHERE bookId=:bookId AND chapterIndex<=:maxVisibleChapter ORDER BY chapterIndex")
    suspend fun evidenceVisibleAt(bookId: String, maxVisibleChapter: Int): List<KnowledgeEvidenceEntity>

    @Query("SELECT * FROM canonical_entities WHERE bookId=:bookId ORDER BY canonicalName")
    suspend fun allEntities(bookId: String): List<CanonicalEntityEntity>

    @Query("SELECT * FROM entity_aliases WHERE bookId=:bookId ORDER BY normalizedAlias")
    suspend fun allAliases(bookId: String): List<EntityAliasEntity>

    @Query("SELECT * FROM entity_suspected_links WHERE bookId=:bookId ORDER BY createdAt, id")
    suspend fun allSuspectedLinks(bookId: String): List<EntitySuspectedLinkEntity>

    @Query("DELETE FROM chapter_entity_mentions WHERE bookId=:bookId")
    suspend fun clearMentions(bookId: String)

    @Query("DELETE FROM chapter_entity_mentions WHERE bookId=:bookId AND stableChapterId=:stableChapterId")
    suspend fun clearMentionsForChapter(bookId: String, stableChapterId: String)

    @Query("DELETE FROM chapter_entity_mentions WHERE bookId=:bookId AND entityId=:entityId")
    suspend fun clearMentionsForEntity(bookId: String, entityId: String)

    @Query("DELETE FROM entity_aliases WHERE bookId=:bookId")
    suspend fun clearAliases(bookId: String)

    @Query("DELETE FROM entity_suspected_links WHERE bookId=:bookId")
    suspend fun clearSuspectedLinks(bookId: String)

    @Query("DELETE FROM entity_aliases WHERE bookId=:bookId AND entityId LIKE 'legacy\\_%' ESCAPE '\\'")
    suspend fun clearLegacyAliases(bookId: String)

    @Query("DELETE FROM entity_aliases WHERE bookId=:bookId AND id IN (:ids)")
    suspend fun deleteAliasesByIds(bookId: String, ids: List<Long>)

    @Query("DELETE FROM entity_aliases WHERE bookId=:bookId AND evidenceId LIKE 'alias_%'")
    suspend fun clearExplicitBackfillAliases(bookId: String)

    @Query("DELETE FROM knowledge_evidence WHERE bookId=:bookId AND evidenceId LIKE 'alias_%'")
    suspend fun clearExplicitBackfillEvidence(bookId: String)

    @Query(
        "UPDATE entity_suspected_links SET status='confirmed', updatedAt=:now " +
            "WHERE bookId=:bookId AND normalizedAlias=:normalizedAlias AND status='pending' " +
            "AND (candidateEntityId=:entityId OR suggestedCanonicalEntityId=:entityId)",
    )
    suspend fun confirmPendingAliasLinks(
        bookId: String,
        normalizedAlias: String,
        entityId: String,
        now: Long,
    )

    @Query(
        "DELETE FROM chapter_entity_mentions WHERE bookId=:bookId AND entityId IN (" +
            "SELECT entityId FROM canonical_entities WHERE bookId=:bookId AND entityId LIKE 'legacy\\_%' ESCAPE '\\')",
    )
    suspend fun clearLegacyMentions(bookId: String)

    @Query("DELETE FROM canonical_entities WHERE bookId=:bookId")
    suspend fun clearEntities(bookId: String)

    @Query("DELETE FROM canonical_entities WHERE bookId=:bookId AND entityId LIKE 'legacy\\_%' ESCAPE '\\'")
    suspend fun clearLegacyEntities(bookId: String)

    @Query("DELETE FROM knowledge_evidence WHERE bookId=:bookId")
    suspend fun clearEvidence(bookId: String)

    @Query("UPDATE entity_aliases SET entityId=:targetEntityId WHERE bookId=:bookId AND entityId=:sourceEntityId")
    suspend fun moveAliases(bookId: String, sourceEntityId: String, targetEntityId: String)

    @Query("UPDATE chapter_entity_mentions SET entityId=:targetEntityId WHERE bookId=:bookId AND entityId=:sourceEntityId")
    suspend fun moveMentions(bookId: String, sourceEntityId: String, targetEntityId: String)

    @Query(
        "UPDATE chapter_entity_mentions SET entityId=:targetEntityId " +
            "WHERE bookId=:bookId AND entityId=:sourceEntityId AND normalizedAlias=:normalizedAlias",
    )
    suspend fun moveMentionsForAlias(
        bookId: String,
        sourceEntityId: String,
        targetEntityId: String,
        normalizedAlias: String,
    )

    @Query(
        "SELECT chapterIndex FROM chapter_entity_mentions " +
            "WHERE bookId=:bookId AND entityId=:entityId ORDER BY chapterIndex",
    )
    suspend fun mentionChaptersForEntity(bookId: String, entityId: String): List<Int>

    @Query(
        "SELECT * FROM chapter_entity_mentions WHERE bookId=:bookId AND entityId=:entityId " +
            "ORDER BY chapterIndex, id",
    )
    suspend fun mentionsForEntity(bookId: String, entityId: String): List<ChapterEntityMentionEntity>

    @Query(
        "SELECT * FROM chapter_entity_mentions WHERE bookId=:bookId AND normalizedAlias=:normalizedAlias " +
            "ORDER BY chapterIndex, id",
    )
    suspend fun mentionsForAlias(bookId: String, normalizedAlias: String): List<ChapterEntityMentionEntity>

    @Query("SELECT * FROM entity_aliases WHERE bookId=:bookId AND entityId=:entityId ORDER BY firstSeenChapterIndex")
    suspend fun aliasesForEntity(bookId: String, entityId: String): List<EntityAliasEntity>

    @Query(
        "SELECT * FROM entity_aliases WHERE bookId=:bookId AND entityId=:entityId " +
            "AND normalizedAlias=:normalizedAlias LIMIT 1",
    )
    suspend fun aliasForEntity(bookId: String, entityId: String, normalizedAlias: String): EntityAliasEntity?

    @Query("UPDATE entity_aliases SET entityId=:targetEntityId WHERE id=:aliasId")
    suspend fun moveAliasById(aliasId: Long, targetEntityId: String)

    @Query(
        "UPDATE canonical_entities SET firstSeenChapterIndex=:first, lastSeenChapterIndex=:last, " +
            "firstSeenStableChapterId=:firstStable, updatedAt=:now " +
            "WHERE bookId=:bookId AND entityId=:entityId",
    )
    suspend fun updateEntityRange(
        bookId: String,
        entityId: String,
        first: Int,
        last: Int,
        firstStable: String,
        now: Long,
    )

    @Query("DELETE FROM canonical_entities WHERE bookId=:bookId AND entityId=:entityId")
    suspend fun deleteEntity(bookId: String, entityId: String)

    @Query("UPDATE canonical_entities SET canonicalName=:name, updatedAt=:now WHERE bookId=:bookId AND entityId=:entityId")
    suspend fun renameEntity(bookId: String, entityId: String, name: String, now: Long)

    @Query(
        "UPDATE entity_suspected_links SET status=:status, updatedAt=:now " +
            "WHERE bookId=:bookId AND id=:id",
    )
    suspend fun updateSuspectedLinkStatus(bookId: String, id: Long, status: String, now: Long)
}
