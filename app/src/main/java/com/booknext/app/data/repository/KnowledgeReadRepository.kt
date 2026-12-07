package com.booknext.app.data.repository

import com.booknext.app.data.local.db.CanonicalEntityEntity
import com.booknext.app.data.local.db.ChapterEntityMentionEntity
import com.booknext.app.data.local.db.EntityAliasEntity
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
)

/**
 * 唯一的防剧透知识读取入口。内部所有查询都带截止章；叠加块只有完整落在截止章之前时才返回。
 */
@Singleton
class KnowledgeReadRepository @Inject constructor(
    private val entityDao: KnowledgeEntityGraphDao,
    private val eventDao: KnowledgeEventGraphDao,
    private val dependencyDao: KnowledgeDependencyDao,
) {
    suspend fun snapshot(scope: KnowledgeAccessScope): KnowledgeSnapshot {
        val maxChapter = if (scope.guardEnabled) scope.maxVisibleChapterIndex else Int.MAX_VALUE
        val entities = entityDao.entitiesVisibleAt(scope.bookId, maxChapter)
        val aliases = entityDao.aliasesVisibleAt(scope.bookId, maxChapter)
        val mentions = entityDao.mentionsVisibleAt(scope.bookId, maxChapter)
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
        )
    }

    private companion object {
        val hiddenKnowledgeTypes = setOf(
            KnowledgeType.INFERRED.name,
            KnowledgeType.UNCERTAIN.name,
            KnowledgeType.CONTRADICTED.name,
            KnowledgeType.LEGACY_UNVERIFIED.name,
        )
    }
}
