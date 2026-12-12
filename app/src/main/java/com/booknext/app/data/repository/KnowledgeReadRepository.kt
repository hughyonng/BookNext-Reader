package com.booknext.app.data.repository

import com.booknext.app.ai.KnowledgeNamePolicy
import com.booknext.app.ai.SpoilerGuard
import com.booknext.app.data.local.db.CanonicalEntityEntity
import com.booknext.app.data.local.db.ChapterEntityMentionEntity
import com.booknext.app.data.local.db.EntityAliasEntity
import com.booknext.app.data.local.db.EntityAttributeDao
import com.booknext.app.data.local.db.EntityAttributeKey
import com.booknext.app.data.local.db.EntityQualityStatus
import com.booknext.app.data.local.db.EntitySuspectedLinkEntity
import com.booknext.app.data.local.db.EventParticipantEntity
import com.booknext.app.data.local.db.EventSourceEntity
import com.booknext.app.data.local.db.KnowledgeBlockEntity
import com.booknext.app.data.local.db.KnowledgeEntityGraphDao
import com.booknext.app.data.local.db.KnowledgeEventEntity
import com.booknext.app.data.local.db.KnowledgeEventGraphDao
import com.booknext.app.data.local.db.KnowledgeFactEntity
import com.booknext.app.data.local.db.KnowledgeType
import com.booknext.app.data.local.db.KnowledgeDependencyDao
import com.booknext.app.data.local.db.KnowledgeEvidenceEntity
import javax.inject.Inject
import javax.inject.Singleton

data class KnowledgeSnapshot(
    val scope: KnowledgeAccessScope,
    val entities: List<CanonicalEntityEntity>,
    val aliases: List<EntityAliasEntity>,
    val mentions: List<ChapterEntityMentionEntity>,
    val evidence: List<KnowledgeEvidenceEntity>,
    val facts: List<KnowledgeFactEntity>,
    val events: List<KnowledgeEventEntity>,
    val eventParticipants: List<EventParticipantEntity>,
    val eventSources: List<EventSourceEntity>,
    val suspectedLinks: List<EntitySuspectedLinkEntity>,
    val blocks: List<KnowledgeBlockEntity>,
    val filteredItems: Int,
)

/**
 * 唯一的防剧透知识读取入口。内部所有查询都带截止章；叠加块只有完整落在截止章之前时才返回。
 */
@Singleton
class KnowledgeReadRepository @Inject constructor(
    private val entityDao: KnowledgeEntityGraphDao,
    private val eventDao: KnowledgeEventGraphDao,
    private val dependencyDao: KnowledgeDependencyDao,
    private val entityAttributeDao: EntityAttributeDao,
) {
    suspend fun snapshot(scope: KnowledgeAccessScope): KnowledgeSnapshot {
        val maxChapter = if (scope.guardEnabled) scope.maxVisibleChapterIndex else Int.MAX_VALUE
        val includeLowTrust = scope.includeLowTrust
        fun visible(entityId: String?) =
            includeLowTrust || (entityId != null && !entityId.startsWith("legacy_"))
        val rawEntities = entityDao.entitiesVisibleAt(scope.bookId, maxChapter)
            .filter { visible(it.entityId) }
        val aliases = entityDao.aliasesVisibleAt(scope.bookId, maxChapter)
            .filter { visible(it.entityId) }
        val mentions = entityDao.mentionsVisibleAt(scope.bookId, maxChapter)
            .filter { visible(it.entityId) }
        val aliasesByEntity = aliases.groupBy { it.entityId }
        val mentionsByEntity = mentions.groupBy { it.entityId }
        val entities = rawEntities.map { entity ->
            val visibleAliases = aliasesByEntity[entity.entityId].orEmpty()
            val visibleMentions = mentionsByEntity[entity.entityId].orEmpty()
            val first = listOfNotNull(
                visibleAliases.minOfOrNull { it.firstSeenChapterIndex },
                visibleMentions.minOfOrNull { it.chapterIndex },
            ).minOrNull() ?: entity.firstSeenChapterIndex
            val last = visibleMentions.maxOfOrNull { it.chapterIndex } ?: first
            val displayName = chooseDisplayName(entity, visibleAliases, visibleMentions)
            entity.copy(
                canonicalName = displayName,
                firstSeenChapterIndex = first,
                lastSeenChapterIndex = last,
            )
        }
        val evidence = entityDao.evidenceVisibleAt(scope.bookId, maxChapter)
        val facts = eventDao.factsVisibleAt(scope.bookId, maxChapter)
            .filter { scope.includeLowTrust || it.knowledgeType !in hiddenKnowledgeTypes }
        val events = eventDao.eventsVisibleAt(scope.bookId, maxChapter)
            .filter { scope.includeLowTrust || it.knowledgeType !in hiddenKnowledgeTypes }
        val eventIds = events.map { it.eventId }
        val participants = if (eventIds.isEmpty()) emptyList() else eventDao.participantsFor(eventIds)
        val sources = if (eventIds.isEmpty()) emptyList() else eventDao.sourcesFor(eventIds)
        val suspected = entityDao.suspectedVisibleAt(scope.bookId, maxChapter)
        val blocks = dependencyDao.blocksVisibleAt(scope.bookId, maxChapter)
        val filteredItems = entityAttributeDao.countByValue(
            scope.bookId,
            EntityAttributeKey.QUALITY_STATUS,
            EntityQualityStatus.FILTERED_QUALITY,
        )
        return KnowledgeSnapshot(
            scope = scope,
            entities = entities,
            aliases = aliases,
            mentions = mentions,
            evidence = evidence,
            facts = facts,
            events = events,
            eventParticipants = participants,
            eventSources = sources,
            suspectedLinks = suspected,
            blocks = blocks,
            filteredItems = filteredItems,
        )
    }

    /**
     * 防剧透扫描需要全书全量实体，而不是当前可见快照。
     * 同一名字保留最早出现章，别名和原文提及都参与计算。
     */
    suspend fun knownEntities(bookId: String): List<SpoilerGuard.KnownEntity> {
        if (bookId.isBlank()) return emptyList()
        val entities = entityDao.entitiesVisibleAt(bookId, Int.MAX_VALUE)
            .filter { it.entityType == "PERSON" || it.entityType == "PLACE" }
        if (entities.isEmpty()) return emptyList()
        val byId = entities.associateBy { it.entityId }
        val aliases = entityDao.aliasesVisibleAt(bookId, Int.MAX_VALUE).filter { it.entityId in byId }
        val mentions = entityDao.mentionsVisibleAt(bookId, Int.MAX_VALUE).filter { it.entityId in byId }
        val aliasesByEntity = aliases.groupBy { it.entityId }
        val mentionsByEntity = mentions.groupBy { it.entityId }
        val firstByName = LinkedHashMap<String, Int>()
        fun add(name: String, chapter: Int) {
            val clean = name.trim()
            if (!KnowledgeNamePolicy.usableAlias(clean)) return
            firstByName[clean] = minOf(firstByName[clean] ?: chapter, chapter)
        }
        entities.forEach { entity ->
            val ownAliases = aliasesByEntity[entity.entityId].orEmpty()
            val ownMentions = mentionsByEntity[entity.entityId].orEmpty()
            add(
                entity.canonicalName,
                minOf(
                    entity.firstSeenChapterIndex,
                    ownAliases.minOfOrNull { it.firstSeenChapterIndex } ?: Int.MAX_VALUE,
                    ownMentions.minOfOrNull { it.chapterIndex } ?: Int.MAX_VALUE,
                ),
            )
        }
        aliases.forEach { add(it.aliasText, it.firstSeenChapterIndex) }
        mentions.forEach { add(it.rawNameInChapter, it.chapterIndex) }
        return firstByName.map { (name, chapter) -> SpoilerGuard.KnownEntity(name, chapter) }
            .sortedWith(compareBy<SpoilerGuard.KnownEntity> { it.firstChapter }.thenBy { it.name })
    }

    private companion object {
        val hiddenKnowledgeTypes = setOf(
            KnowledgeType.INFERRED.name,
            KnowledgeType.UNCERTAIN.name,
            KnowledgeType.CONTRADICTED.name,
            KnowledgeType.LEGACY_UNVERIFIED.name,
        )
    }

    private fun chooseDisplayName(
        entity: CanonicalEntityEntity,
        aliases: List<EntityAliasEntity>,
        mentions: List<ChapterEntityMentionEntity>,
    ): String {
        val canonical = entity.canonicalName.trim()
        if (
            canonical.isNotBlank() &&
            (
                aliases.any { it.aliasText.trim() == canonical } ||
                    mentions.any { it.rawNameInChapter.trim() == canonical }
                )
        ) {
            return canonical
        }
        val usableMentions = mentions
            .mapNotNull { mention ->
                mention.rawNameInChapter.trim().takeIf(KnowledgeNamePolicy::usableAlias)
                    ?.let { it to mention.chapterIndex }
            }
        val bestMention = usableMentions
            .groupBy({ it.first }, { it.second })
            .entries
            .sortedWith(
                compareByDescending<Map.Entry<String, List<Int>>> { it.value.size }
                    .thenBy { it.value.minOrNull() ?: Int.MAX_VALUE }
                    .thenBy { it.key },
            )
            .firstOrNull()
            ?.key
        if (bestMention != null) return bestMention
        return aliases
            .filter { KnowledgeNamePolicy.usableAlias(it.aliasText) }
            .minWithOrNull(compareBy<EntityAliasEntity> { it.firstSeenChapterIndex }.thenBy { it.aliasText })
            ?.aliasText
            ?: canonical
    }
}
