package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "chapter_facts",
    primaryKeys = ["factId"],
    indices = [
        Index("bookId"),
        Index(value = ["bookId", "stableChapterId"]),
        Index(value = ["bookId", "factType"]),
        Index(value = ["bookId", "subjectEntityId"]),
    ],
)
data class KnowledgeFactEntity(
    val factId: String,
    val bookId: String,
    val stableChapterId: String,
    val chapterIndex: Int,
    val factType: String,
    val subjectEntityId: String? = null,
    val predicate: String,
    val objectEntityId: String? = null,
    val objectText: String = "",
    val state: String = "",
    val knowledgeType: String = KnowledgeType.EXPLICIT.name,
    val confidence: String = KnowledgeConfidence.HIGH.name,
    val evidenceId: String? = null,
    val promptVersion: Int,
    val schemaVersion: Int,
    val knowledgeRevision: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "knowledge_events",
    primaryKeys = ["eventId"],
    indices = [
        Index("bookId"),
        Index(value = ["bookId", "eventType"]),
        Index(value = ["bookId", "knowledgeRevision"]),
    ],
)
data class KnowledgeEventEntity(
    val eventId: String,
    val bookId: String,
    val eventType: String,
    val title: String,
    val description: String = "",
    val cause: String = "",
    val result: String = "",
    val storyTime: String = "",
    val knowledgeType: String = KnowledgeType.EXPLICIT.name,
    val confidence: String = KnowledgeConfidence.HIGH.name,
    val promptVersion: Int,
    val schemaVersion: Int,
    val knowledgeRevision: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "event_participants",
    indices = [
        Index("eventId"),
        Index(value = ["eventId", "entityId"], unique = true),
    ],
)
data class EventParticipantEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val eventId: String,
    val entityId: String,
    val role: String = "",
    val evidenceId: String? = null,
    val confidence: String = KnowledgeConfidence.HIGH.name,
    val resolutionMethod: String = "legacy",
)

@Entity(
    tableName = "event_sources",
    indices = [
        Index("eventId"),
        Index(value = ["eventId", "sequence"], unique = true),
        Index(value = ["bookId", "chapterIndex"]),
    ],
)
data class EventSourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val eventId: String,
    val bookId: String,
    val evidenceId: String,
    val stableChapterId: String,
    val chapterIndex: Int,
    val sequence: Int = 0,
)

@Entity(
    tableName = "event_links",
    indices = [
        Index("bookId"),
        Index("fromEventId"),
        Index("toEventId"),
    ],
)
data class EventLinkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val bookId: String,
    val fromEventId: String,
    val toEventId: String,
    val linkType: String,
    val evidenceId: String? = null,
    val confidence: String = KnowledgeConfidence.HIGH.name,
    val updatedAt: Long = System.currentTimeMillis(),
)

object KnowledgeEventGraphSchema {
    val CREATE_TABLES = listOf(
        "CREATE TABLE IF NOT EXISTS `chapter_facts` (" +
            "`factId` TEXT NOT NULL, `bookId` TEXT NOT NULL, `stableChapterId` TEXT NOT NULL, " +
            "`chapterIndex` INTEGER NOT NULL, `factType` TEXT NOT NULL, `subjectEntityId` TEXT, " +
            "`predicate` TEXT NOT NULL, `objectEntityId` TEXT, `objectText` TEXT NOT NULL, " +
            "`state` TEXT NOT NULL, `knowledgeType` TEXT NOT NULL, `confidence` TEXT NOT NULL, " +
            "`evidenceId` TEXT, `promptVersion` INTEGER NOT NULL, `schemaVersion` INTEGER NOT NULL, " +
            "`knowledgeRevision` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`factId`))",
        "CREATE TABLE IF NOT EXISTS `knowledge_events` (" +
            "`eventId` TEXT NOT NULL, `bookId` TEXT NOT NULL, `eventType` TEXT NOT NULL, `title` TEXT NOT NULL, " +
            "`description` TEXT NOT NULL, `cause` TEXT NOT NULL, `result` TEXT NOT NULL, `storyTime` TEXT NOT NULL, " +
            "`knowledgeType` TEXT NOT NULL, `confidence` TEXT NOT NULL, `promptVersion` INTEGER NOT NULL, " +
            "`schemaVersion` INTEGER NOT NULL, `knowledgeRevision` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`eventId`))",
        "CREATE TABLE IF NOT EXISTS `event_participants` (" +
            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `eventId` TEXT NOT NULL, `entityId` TEXT NOT NULL, " +
            "`role` TEXT NOT NULL, `evidenceId` TEXT, `confidence` TEXT NOT NULL DEFAULT 'HIGH', " +
            "`resolutionMethod` TEXT NOT NULL DEFAULT 'legacy')",
        "CREATE TABLE IF NOT EXISTS `event_sources` (" +
            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `eventId` TEXT NOT NULL, `bookId` TEXT NOT NULL, " +
            "`evidenceId` TEXT NOT NULL, `stableChapterId` TEXT NOT NULL, `chapterIndex` INTEGER NOT NULL, `sequence` INTEGER NOT NULL)",
        "CREATE TABLE IF NOT EXISTS `event_links` (" +
            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` TEXT NOT NULL, `fromEventId` TEXT NOT NULL, " +
            "`toEventId` TEXT NOT NULL, `linkType` TEXT NOT NULL, `evidenceId` TEXT, `confidence` TEXT NOT NULL, " +
            "`updatedAt` INTEGER NOT NULL)",
    )

    val CREATE_INDICES = listOf(
        "CREATE INDEX IF NOT EXISTS `index_chapter_facts_bookId` ON `chapter_facts` (`bookId`)",
        "CREATE INDEX IF NOT EXISTS `index_chapter_facts_bookId_stableChapterId` ON `chapter_facts` (`bookId`, `stableChapterId`)",
        "CREATE INDEX IF NOT EXISTS `index_chapter_facts_bookId_factType` ON `chapter_facts` (`bookId`, `factType`)",
        "CREATE INDEX IF NOT EXISTS `index_chapter_facts_bookId_subjectEntityId` ON `chapter_facts` (`bookId`, `subjectEntityId`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_events_bookId` ON `knowledge_events` (`bookId`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_events_bookId_eventType` ON `knowledge_events` (`bookId`, `eventType`)",
        "CREATE INDEX IF NOT EXISTS `index_knowledge_events_bookId_knowledgeRevision` ON `knowledge_events` (`bookId`, `knowledgeRevision`)",
        "CREATE INDEX IF NOT EXISTS `index_event_participants_eventId` ON `event_participants` (`eventId`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_event_participants_eventId_entityId` ON `event_participants` (`eventId`, `entityId`)",
        "CREATE INDEX IF NOT EXISTS `index_event_sources_eventId` ON `event_sources` (`eventId`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_event_sources_eventId_sequence` ON `event_sources` (`eventId`, `sequence`)",
        "CREATE INDEX IF NOT EXISTS `index_event_sources_bookId_chapterIndex` ON `event_sources` (`bookId`, `chapterIndex`)",
        "CREATE INDEX IF NOT EXISTS `index_event_links_bookId` ON `event_links` (`bookId`)",
        "CREATE INDEX IF NOT EXISTS `index_event_links_fromEventId` ON `event_links` (`fromEventId`)",
        "CREATE INDEX IF NOT EXISTS `index_event_links_toEventId` ON `event_links` (`toEventId`)",
    )
}

private const val CURRENT_SUMMARY =
    "EXISTS (SELECT 1 FROM chapter_identity_map i WHERE i.bookId=chapter_facts.bookId " +
        "AND i.chapterIndex=chapter_facts.chapterIndex AND i.stableChapterId=chapter_facts.stableChapterId " +
        "AND (chapter_facts.state NOT LIKE 'source:%' OR chapter_facts.state='source:'||i.normalizedContentHash))"

private const val VERIFIED_CHAPTER = CURRENT_SUMMARY +
    " AND trim(objectText) NOT LIKE '本章原文缺失%' AND EXISTS (" +
    "SELECT 1 FROM chapter_knowledge_status z WHERE z.bookId=chapter_facts.bookId " +
    "AND z.chapterIndex=chapter_facts.chapterIndex AND z.summaryStatus='done' " +
    "AND COALESCE(z.lastError,'')='' AND (z.eventStatus='empty_confirmed' OR " +
    "(z.eventStatus='done' AND EXISTS (SELECT 1 FROM event_sources es JOIN knowledge_events e " +
    "ON e.eventId=es.eventId AND e.bookId=es.bookId JOIN knowledge_evidence k ON k.evidenceId=es.evidenceId " +
    "AND k.bookId=es.bookId AND k.stableChapterId=es.stableChapterId AND k.chapterIndex=es.chapterIndex " +
    "WHERE es.bookId=z.bookId AND es.chapterIndex=z.chapterIndex AND es.stableChapterId=chapter_facts.stableChapterId " +
    "AND k.charStart>=0 AND k.charEnd>k.charStart))))"

@Dao
interface KnowledgeEventGraphDao {
    @Query("""
        SELECT
        (SELECT COUNT(*) FROM event_participants p JOIN knowledge_events e ON p.eventId=e.eventId
          LEFT JOIN canonical_entities c ON c.entityId=p.entityId AND c.bookId=e.bookId
          WHERE e.bookId=:bookId AND c.entityId IS NULL) +
        (SELECT COUNT(*) FROM knowledge_evidence k WHERE k.bookId=:bookId AND
          (k.charStart<0 OR k.charEnd<=k.charStart OR trim(k.quoteText)='')) +
        (SELECT COUNT(*) FROM event_sources s LEFT JOIN knowledge_evidence k ON k.evidenceId=s.evidenceId
          AND k.bookId=s.bookId AND k.stableChapterId=s.stableChapterId AND k.chapterIndex=s.chapterIndex
          LEFT JOIN knowledge_events e ON e.eventId=s.eventId AND e.bookId=s.bookId
          WHERE s.bookId=:bookId AND (k.evidenceId IS NULL OR e.eventId IS NULL)) +
        (SELECT COUNT(*) FROM chapter_facts f WHERE f.bookId=:bookId AND (
          (f.subjectEntityId IS NOT NULL AND NOT EXISTS (SELECT 1 FROM canonical_entities c WHERE c.bookId=f.bookId AND c.entityId=f.subjectEntityId))
          OR (f.objectEntityId IS NOT NULL AND NOT EXISTS (SELECT 1 FROM canonical_entities c WHERE c.bookId=f.bookId AND c.entityId=f.objectEntityId))))
    """)
    suspend fun integrityIssues(bookId: String): Int

    @Query(
        "SELECT COUNT(DISTINCT a.normalizedAlias) FROM entity_aliases a " +
            "JOIN entity_aliases b ON b.bookId=a.bookId AND b.normalizedAlias=a.normalizedAlias " +
            "AND a.entityId<b.entityId " +
            "WHERE a.bookId=:bookId AND a.confidence='HIGH' AND b.confidence='HIGH' " +
            "AND NOT EXISTS (SELECT 1 FROM knowledge_alias_resolutions r " +
            "WHERE r.bookId=a.bookId AND r.normalizedAlias=a.normalizedAlias " +
            "AND r.firstEntityId=a.entityId AND r.secondEntityId=b.entityId " +
            "AND r.resolution='CONFIRMED_DISTINCT')",
    )
    suspend fun ambiguousAliases(bookId: String): Int

    @Upsert
    suspend fun upsertFact(fact: KnowledgeFactEntity)

    @Upsert
    suspend fun upsertFacts(facts: List<KnowledgeFactEntity>)

    @Upsert
    suspend fun upsertEvent(event: KnowledgeEventEntity)

    @Insert
    suspend fun insertParticipants(rows: List<EventParticipantEntity>)

    @Insert
    suspend fun insertSources(rows: List<EventSourceEntity>)

    @Insert
    suspend fun insertLinks(rows: List<EventLinkEntity>)

    @Query("SELECT * FROM chapter_facts WHERE bookId=:bookId AND chapterIndex<=:maxVisibleChapter ORDER BY chapterIndex")
    suspend fun factsVisibleAt(bookId: String, maxVisibleChapter: Int): List<KnowledgeFactEntity>

    @Query(
        "SELECT DISTINCT chapterIndex FROM chapter_facts " +
            "WHERE bookId=:bookId AND factType='SUMMARY' " +
            "AND knowledgeType='EXPLICIT' AND trim(objectText)!='' AND " + VERIFIED_CHAPTER + " " +
            "ORDER BY chapterIndex",
    )
    fun observeV2SummaryChapterIndices(bookId: String): Flow<List<Int>>

    @Query(
        "SELECT DISTINCT chapterIndex FROM chapter_facts " +
            "WHERE bookId=:bookId AND (" +
            "(factType='SUMMARY' AND knowledgeType IN ('EXPLICIT','LOCAL_FALLBACK') AND trim(objectText)!='' AND " + CURRENT_SUMMARY + ") OR " +
            "factType='LEGACY_SUMMARY'" +
            ") ORDER BY chapterIndex",
    )
    fun observeBasicSummaryChapterIndices(bookId: String): Flow<List<Int>>

    @Query(
        "SELECT DISTINCT chapterIndex FROM chapter_facts " +
            "WHERE bookId=:bookId AND factType='SUMMARY' " +
            "AND knowledgeType='EXPLICIT' AND trim(objectText)!='' AND " + VERIFIED_CHAPTER + " " +
            "ORDER BY chapterIndex",
    )
    suspend fun fullV2SummaryChapterIndices(bookId: String): List<Int>

    @Query(
        "SELECT COUNT(DISTINCT chapterIndex) FROM chapter_facts " +
            "WHERE bookId=:bookId AND factType='SUMMARY' " +
            "AND knowledgeType='EXPLICIT' AND trim(objectText)!='' AND " + VERIFIED_CHAPTER,
    )
    suspend fun v2SummaryChapterCount(bookId: String): Int

    @Query(
        "SELECT * FROM chapter_facts WHERE bookId=:bookId AND chapterIndex BETWEEN :startChapter AND :endChapter " +
            "AND factType='SUMMARY' AND knowledgeType='EXPLICIT' AND trim(objectText)!='' AND " + VERIFIED_CHAPTER + " " +
            "ORDER BY chapterIndex",
    )
    suspend fun v2SummaryFactsInRange(bookId: String, startChapter: Int, endChapter: Int): List<KnowledgeFactEntity>

    @Query("SELECT DISTINCT chapterIndex FROM chapter_facts WHERE bookId=:bookId AND factType='SUMMARY' " +
        "AND knowledgeType IN ('EXPLICIT','LOCAL_FALLBACK') AND trim(objectText)!='' AND " + CURRENT_SUMMARY)
    suspend fun basicSummaryChapterIndices(bookId: String): List<Int>

    @Query("SELECT * FROM chapter_facts WHERE bookId=:bookId AND factId=:factId LIMIT 1")
    suspend fun fact(bookId: String, factId: String): KnowledgeFactEntity?

    @Query(
        "SELECT e.* FROM knowledge_events e WHERE e.bookId=:bookId " +
            "AND EXISTS (SELECT 1 FROM event_sources own WHERE own.eventId=e.eventId) " +
            "AND NOT EXISTS (" +
            "SELECT 1 FROM event_sources s WHERE s.eventId=e.eventId AND s.chapterIndex>:maxVisibleChapter) " +
            "ORDER BY e.updatedAt",
    )
    suspend fun eventsVisibleAt(bookId: String, maxVisibleChapter: Int): List<KnowledgeEventEntity>

    @Query("SELECT * FROM event_participants WHERE eventId IN (:eventIds)")
    suspend fun participantsFor(eventIds: List<String>): List<EventParticipantEntity>

    @Query("SELECT * FROM knowledge_events WHERE eventId IN (:eventIds)")
    suspend fun eventsFor(eventIds: List<String>): List<KnowledgeEventEntity>

    @Query("SELECT * FROM event_sources WHERE eventId IN (:eventIds) ORDER BY eventId, sequence")
    suspend fun sourcesFor(eventIds: List<String>): List<EventSourceEntity>

    @Query("SELECT * FROM event_links WHERE bookId=:bookId ORDER BY fromEventId, toEventId")
    suspend fun linksFor(bookId: String): List<EventLinkEntity>

    @Query("DELETE FROM chapter_facts WHERE bookId=:bookId")
    suspend fun clearFacts(bookId: String)

    @Query("DELETE FROM chapter_facts WHERE bookId=:bookId AND knowledgeType='LEGACY_UNVERIFIED'")
    suspend fun clearLegacyFacts(bookId: String)

    @Query("DELETE FROM knowledge_events WHERE bookId=:bookId")
    suspend fun clearEvents(bookId: String)

    @Query(
        "DELETE FROM event_participants WHERE eventId IN (" +
            "SELECT eventId FROM knowledge_events WHERE bookId=:bookId)",
    )
    suspend fun clearParticipantsForBook(bookId: String)

    @Query("DELETE FROM event_sources WHERE bookId=:bookId")
    suspend fun clearSourcesForBook(bookId: String)

    @Query("DELETE FROM event_links WHERE bookId=:bookId")
    suspend fun clearLinksForBook(bookId: String)

    @Query("SELECT eventId FROM event_sources WHERE bookId=:bookId AND stableChapterId=:stableChapterId")
    suspend fun eventIdsForChapter(bookId: String, stableChapterId: String): List<String>

    @Query(
        "SELECT eventId FROM knowledge_events WHERE bookId=:bookId AND knowledgeType=:knowledgeType " +
            "AND eventId IN (SELECT eventId FROM event_sources WHERE bookId=:bookId AND stableChapterId=:stableChapterId)",
    )
    suspend fun eventIdsForChapterWithType(
        bookId: String,
        stableChapterId: String,
        knowledgeType: String,
    ): List<String>

    @Query(
        "SELECT factId FROM chapter_facts WHERE bookId=:bookId AND stableChapterId=:stableChapterId " +
            "AND knowledgeType=:knowledgeType",
    )
    suspend fun factIdsForChapterWithType(
        bookId: String,
        stableChapterId: String,
        knowledgeType: String,
    ): List<String>

    @Query("DELETE FROM chapter_facts WHERE bookId=:bookId AND stableChapterId=:stableChapterId")
    suspend fun clearFactsForChapter(bookId: String, stableChapterId: String)

    @Query("DELETE FROM event_participants WHERE eventId IN (:eventIds)")
    suspend fun clearParticipantsFor(eventIds: List<String>)

    @Query(
        "DELETE FROM event_participants WHERE id NOT IN (" +
            "SELECT MIN(id) FROM event_participants GROUP BY eventId, entityId)",
    )
    suspend fun dedupeParticipants()

    @Query("DELETE FROM event_sources WHERE eventId IN (:eventIds)")
    suspend fun clearSourcesFor(eventIds: List<String>)

    @Query("DELETE FROM knowledge_events WHERE eventId IN (:eventIds)")
    suspend fun clearEventsFor(eventIds: List<String>)

    @Query("DELETE FROM knowledge_events WHERE bookId=:bookId AND eventId NOT IN (SELECT eventId FROM event_sources WHERE bookId=:bookId)")
    suspend fun clearOrphanEvents(bookId: String)

    @Query("UPDATE chapter_facts SET subjectEntityId=:targetEntityId WHERE bookId=:bookId AND subjectEntityId=:sourceEntityId")
    suspend fun moveFactSubjects(bookId: String, sourceEntityId: String, targetEntityId: String)

    @Query("UPDATE chapter_facts SET objectEntityId=:targetEntityId WHERE bookId=:bookId AND objectEntityId=:sourceEntityId")
    suspend fun moveFactObjects(bookId: String, sourceEntityId: String, targetEntityId: String)

    @Query("UPDATE event_participants SET entityId=:targetEntityId WHERE eventId IN (SELECT eventId FROM knowledge_events WHERE bookId=:bookId) AND entityId=:sourceEntityId")
    suspend fun moveEventParticipants(bookId: String, sourceEntityId: String, targetEntityId: String)

    @Query(
        "UPDATE chapter_facts SET subjectEntityId=:targetEntityId " +
            "WHERE bookId=:bookId AND subjectEntityId=:sourceEntityId AND evidenceId IN (:evidenceIds)",
    )
    suspend fun moveFactSubjectsForEvidence(
        bookId: String,
        sourceEntityId: String,
        targetEntityId: String,
        evidenceIds: List<String>,
    )

    @Query(
        "UPDATE chapter_facts SET objectEntityId=:targetEntityId " +
            "WHERE bookId=:bookId AND objectEntityId=:sourceEntityId AND evidenceId IN (:evidenceIds)",
    )
    suspend fun moveFactObjectsForEvidence(
        bookId: String,
        sourceEntityId: String,
        targetEntityId: String,
        evidenceIds: List<String>,
    )

    @Query(
        "UPDATE event_participants SET entityId=:targetEntityId " +
            "WHERE entityId=:sourceEntityId AND eventId IN (" +
            "SELECT eventId FROM event_sources WHERE bookId=:bookId AND evidenceId IN (:evidenceIds))",
    )
    suspend fun moveEventParticipantsForEvidence(
        bookId: String,
        sourceEntityId: String,
        targetEntityId: String,
        evidenceIds: List<String>,
    )

    @Query(
        "UPDATE chapter_facts SET knowledgeType=:knowledgeType, updatedAt=:now " +
            "WHERE bookId=:bookId AND factId=:factId",
    )
    suspend fun setFactKnowledgeType(
        bookId: String,
        factId: String,
        knowledgeType: String,
        now: Long,
    )

    @Query(
        "UPDATE knowledge_events SET knowledgeType=:knowledgeType, updatedAt=:now " +
            "WHERE bookId=:bookId AND eventId=:eventId",
    )
    suspend fun setEventKnowledgeType(
        bookId: String,
        eventId: String,
        knowledgeType: String,
        now: Long,
    )
}
