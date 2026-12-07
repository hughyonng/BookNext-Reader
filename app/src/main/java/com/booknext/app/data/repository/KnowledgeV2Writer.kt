package com.booknext.app.data.repository

import com.booknext.app.ai.ChapterExtractor
import com.booknext.app.ai.ChapterIdentityPlanner
import com.booknext.app.ai.ExtractPrompts
import com.booknext.app.ai.KnowledgeChapterDraft
import com.booknext.app.ai.KnowledgeChunkDraft
import com.booknext.app.ai.KnowledgeNamedDraft
import com.booknext.app.data.local.db.CanonicalEntityEntity
import com.booknext.app.data.local.db.ChapterEntityMentionEntity
import com.booknext.app.data.local.db.EntityAliasEntity
import com.booknext.app.data.local.db.EntityMentionStatus
import com.booknext.app.data.local.db.EventParticipantEntity
import com.booknext.app.data.local.db.EventSourceEntity
import com.booknext.app.data.local.db.KnowledgeBlockEntity
import com.booknext.app.data.local.db.KnowledgeBlockKind
import com.booknext.app.data.local.db.KnowledgeBlockStatus
import com.booknext.app.data.local.db.KnowledgeConfidence
import com.booknext.app.data.local.db.KnowledgeDependencyEntity
import com.booknext.app.data.local.db.KnowledgeDependencyDao
import com.booknext.app.data.local.db.KnowledgeEntityGraphDao
import com.booknext.app.data.local.db.KnowledgeEntityType
import com.booknext.app.data.local.db.KnowledgeEventEntity
import com.booknext.app.data.local.db.KnowledgeEventGraphDao
import com.booknext.app.data.local.db.KnowledgeEvidenceEntity
import com.booknext.app.data.local.db.KnowledgeFactEntity
import com.booknext.app.data.local.db.KnowledgeType
import com.booknext.app.data.local.db.ChapterIdentityEntity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 把一次已校验的分块抽取写成新版知识记录。旧的摘要/人物表也同步写入，
 * 以便新版 UI 完成前现有工具继续可用。
 */
@Singleton
class KnowledgeV2Writer @Inject constructor(
    private val legacy: ChapterKnowledgeRepository,
    private val entityDao: KnowledgeEntityGraphDao,
    private val eventDao: KnowledgeEventGraphDao,
    private val dependencyDao: KnowledgeDependencyDao,
    private val searchIndexer: KnowledgeSearchIndexer,
) {
    data class Result(val ok: Boolean, val message: String = "")

    suspend fun writeBlock(
        bookId: String,
        model: String,
        identities: Map<Int, ChapterIdentityEntity>,
        draft: KnowledgeChunkDraft,
        blockIndex: Int,
        blockStart: Int,
        blockEnd: Int,
        blockSummary: String?,
        blockKind: String = KnowledgeBlockKind.DIRECT.name,
    ): Result {
        if (bookId.isBlank()) return Result(false, "bookId 为空")
        val allEntities = entityDao.allEntities(bookId).associateBy { it.entityId }.toMutableMap()
        val aliases = entityDao.allAliases(bookId)
            .sortedBy { if (it.entityId.startsWith("legacy_")) 0 else 1 }
            .associateBy { it.normalizedAlias }
            .toMutableMap()
        val entitiesToWrite = LinkedHashMap<String, CanonicalEntityEntity>()
        val aliasesToWrite = LinkedHashMap<String, EntityAliasEntity>()
        val mentions = ArrayList<ChapterEntityMentionEntity>()
        val facts = ArrayList<KnowledgeFactEntity>()
        val evidences = LinkedHashMap<String, KnowledgeEvidenceEntity>()
        val events = ArrayList<KnowledgeEventEntity>()
        val eventParticipants = ArrayList<EventParticipantEntity>()
        val eventSources = ArrayList<EventSourceEntity>()
        val suppressedFactIds = HashSet<String>()
        val suppressedEventIds = HashSet<String>()

        for (chapterDraft in draft.chapters) {
            val chapter = identities[chapterDraft.chapterIndex] ?: return Result(false, "缺少章节身份：${chapterDraft.chapterIndex}")
            dependencyDao.markBlocksStaleCovering(bookId, chapter.chapterIndex, System.currentTimeMillis())
            entityDao.clearMentionsForChapter(bookId, chapter.stableChapterId)
            suppressedFactIds += eventDao.factIdsForChapterWithType(
                bookId, chapter.stableChapterId, KnowledgeType.CONTRADICTED.name,
            )
            suppressedEventIds += eventDao.eventIdsForChapterWithType(
                bookId, chapter.stableChapterId, KnowledgeType.CONTRADICTED.name,
            )
            eventDao.clearFactsForChapter(bookId, chapter.stableChapterId)
            val oldEventIds = eventDao.eventIdsForChapter(bookId, chapter.stableChapterId)
            if (oldEventIds.isNotEmpty()) {
                eventDao.clearParticipantsFor(oldEventIds)
                eventDao.clearSourcesFor(oldEventIds)
                eventDao.clearEventsFor(oldEventIds)
            }
            val summaryEvidence = evidence(
                bookId, chapter, "summary", chapterDraft.summaryEvidence,
            )
            evidences[summaryEvidence.evidenceId] = summaryEvidence

            val oldExtraction = ExtractPrompts.ChapterExtraction(
                summary = chapterDraft.summary,
                events = chapterDraft.events.map { it.quote },
                characters = chapterDraft.characters.map { ExtractPrompts.NamedNote(it.name, it.note) },
                places = chapterDraft.places.map { it.name },
                factions = chapterDraft.factions.map { it.name },
                items = chapterDraft.items.map { ExtractPrompts.NamedNote(it.name, it.note) },
            )
            legacy.saveExtraction(bookId, chapterDraft.chapterIndex, oldExtraction, model)

            facts += KnowledgeFactEntity(
                factId = stableId("fact-summary", bookId, chapter.stableChapterId),
                bookId = bookId,
                stableChapterId = chapter.stableChapterId,
                chapterIndex = chapter.chapterIndex,
                factType = "SUMMARY",
                predicate = "summary",
                objectText = chapterDraft.summary,
                knowledgeType = KnowledgeType.EXPLICIT.name,
                confidence = KnowledgeConfidence.HIGH.name,
                evidenceId = summaryEvidence.evidenceId,
                promptVersion = ChapterExtractor.PROMPT_VERSION,
                schemaVersion = ChapterExtractor.SCHEMA_VERSION,
            )

            chapterDraft.events.forEachIndexed { eventIndex, event ->
                val ev = evidence(bookId, chapter, "event-$eventIndex", event.quote)
                evidences[ev.evidenceId] = ev
                val eventId = stableId("event", bookId, chapter.stableChapterId, eventIndex.toString())
                events += KnowledgeEventEntity(
                    eventId = eventId,
                    bookId = bookId,
                    eventType = "EVENT",
                    title = event.text,
                    description = event.text,
                    knowledgeType = event.knowledgeType,
                    confidence = event.confidence,
                    promptVersion = ChapterExtractor.PROMPT_VERSION,
                    schemaVersion = ChapterExtractor.SCHEMA_VERSION,
                )
                event.participants.mapNotNull { name ->
                    resolveNamedEntityId(
                        name = name,
                        chapter = chapterDraft,
                        bookId = bookId,
                        allEntities = allEntities,
                        aliases = aliases,
                    )
                }.distinct().forEach { entityId ->
                    eventParticipants += EventParticipantEntity(
                        eventId = eventId,
                        entityId = entityId,
                        evidenceId = ev.evidenceId,
                    )
                }
                eventSources += EventSourceEntity(
                    eventId = eventId,
                    bookId = bookId,
                    evidenceId = ev.evidenceId,
                    stableChapterId = chapter.stableChapterId,
                    chapterIndex = chapter.chapterIndex,
                )
            }

            addNamed(
                bookId, chapter, KnowledgeEntityType.PERSON, chapterDraft.characters,
                allEntities, aliases, entitiesToWrite, aliasesToWrite, mentions, facts, evidences,
            )
            addNamed(
                bookId, chapter, KnowledgeEntityType.PLACE, chapterDraft.places,
                allEntities, aliases, entitiesToWrite, aliasesToWrite, mentions, facts, evidences,
            )
            addNamed(
                bookId, chapter, KnowledgeEntityType.FACTION, chapterDraft.factions,
                allEntities, aliases, entitiesToWrite, aliasesToWrite, mentions, facts, evidences,
            )
            addNamed(
                bookId, chapter, KnowledgeEntityType.ITEM, chapterDraft.items,
                allEntities, aliases, entitiesToWrite, aliasesToWrite, mentions, facts, evidences,
            )
        }

        entityDao.upsertEntities(entitiesToWrite.values.toList())
        aliasesToWrite.values.forEach { entityDao.upsertAlias(it) }
        mentions.forEach { entityDao.insertMention(it) }
        entityDao.upsertEvidenceAll(evidences.values.toList())
        val finalFacts = facts.map {
            if (it.factId in suppressedFactIds) it.copy(knowledgeType = KnowledgeType.CONTRADICTED.name) else it
        }
        val finalEvents = events.map {
            if (it.eventId in suppressedEventIds) it.copy(knowledgeType = KnowledgeType.CONTRADICTED.name) else it
        }
        eventDao.upsertFacts(finalFacts)
        searchIndexer.replaceFacts(finalFacts)
        finalEvents.forEach { eventDao.upsertEvent(it) }
        val eventChapters = eventSources.groupBy { it.eventId }
            .mapValues { (_, sources) -> sources.minOf { it.chapterIndex } }
        searchIndexer.replaceEvents(finalEvents, eventChapters)
        if (eventParticipants.isNotEmpty()) eventDao.insertParticipants(eventParticipants)
        if (eventSources.isNotEmpty()) eventDao.insertSources(eventSources)
        eventDao.clearOrphanEvents(bookId)
        if (blockSummary != null) {
            val blockId = stableId("block", bookId, blockIndex.toString())
            dependencyDao.upsertBlock(
                KnowledgeBlockEntity(
                    blockId = blockId,
                    bookId = bookId,
                    blockIndex = blockIndex,
                    startChapter = blockStart,
                    endChapter = blockEnd,
                    summary = blockSummary,
                    kind = blockKind,
                    status = KnowledgeBlockStatus.COMPLETED.name,
                    promptVersion = ChapterExtractor.PROMPT_VERSION,
                    schemaVersion = ChapterExtractor.SCHEMA_VERSION,
                    model = model,
                ),
            )
            dependencyDao.blocksFor(bookId).firstOrNull { it.blockId == blockId }?.let {
                searchIndexer.replaceBlock(it)
            }
            dependencyDao.insertDependencies(
                draft.chapters.map { chapter ->
                    KnowledgeDependencyEntity(
                        bookId = bookId,
                        parentType = "CHAPTER",
                        parentId = identities.getValue(chapter.chapterIndex).stableChapterId,
                        childType = "BLOCK",
                        childId = blockId,
                    )
                },
            )
        }
        return Result(true)
    }

    private fun addNamed(
        bookId: String,
        chapter: ChapterIdentityEntity,
        type: KnowledgeEntityType,
        values: List<KnowledgeNamedDraft>,
        allEntities: MutableMap<String, CanonicalEntityEntity>,
        aliases: MutableMap<String, EntityAliasEntity>,
        entitiesToWrite: MutableMap<String, CanonicalEntityEntity>,
        aliasesToWrite: MutableMap<String, EntityAliasEntity>,
        mentions: MutableList<ChapterEntityMentionEntity>,
        facts: MutableList<KnowledgeFactEntity>,
        evidences: MutableMap<String, KnowledgeEvidenceEntity>,
    ) {
        values.forEach { value ->
            val normalized = ChapterIdentityPlanner.normalizeForIdentity(value.name)
            if (normalized.isBlank()) return@forEach
            val existingAlias = aliases[normalized]
            val entityId = existingAlias?.entityId ?: allEntities.values.firstOrNull {
                !it.entityId.startsWith("legacy_") &&
                    it.entityType == type.name &&
                    ChapterIdentityPlanner.normalizeForIdentity(it.canonicalName) == normalized
            }?.entityId ?: stableId("entity", bookId, type.name, normalized)
            val existing = allEntities[entityId]
            val updated = (existing ?: CanonicalEntityEntity(
                entityId = entityId,
                bookId = bookId,
                entityType = type.name,
                canonicalName = value.name,
                firstSeenChapterIndex = chapter.chapterIndex,
                lastSeenChapterIndex = chapter.chapterIndex,
                firstSeenStableChapterId = chapter.stableChapterId,
            )).copy(
                firstSeenChapterIndex = minOf(existing?.firstSeenChapterIndex ?: chapter.chapterIndex, chapter.chapterIndex),
                lastSeenChapterIndex = maxOf(existing?.lastSeenChapterIndex ?: chapter.chapterIndex, chapter.chapterIndex),
                updatedAt = System.currentTimeMillis(),
            )
            allEntities[entityId] = updated
            entitiesToWrite[entityId] = updated
            if (existingAlias == null) {
                val alias = EntityAliasEntity(
                    bookId = bookId,
                    entityId = entityId,
                    aliasText = value.name,
                    normalizedAlias = normalized,
                    firstSeenChapterIndex = chapter.chapterIndex,
                    confidence = value.confidence,
                )
                aliases[normalized] = alias
                aliasesToWrite[normalized] = alias
            }
            value.aliases.forEach { aliasText ->
                val aliasKey = ChapterIdentityPlanner.normalizeForIdentity(aliasText)
                if (aliasKey.isNotBlank() && aliasKey !in aliases) {
                    val alias = EntityAliasEntity(
                        bookId = bookId,
                        entityId = entityId,
                        aliasText = aliasText,
                        normalizedAlias = aliasKey,
                        firstSeenChapterIndex = chapter.chapterIndex,
                        confidence = value.confidence,
                    )
                    aliases[aliasKey] = alias
                    aliasesToWrite[aliasKey] = alias
                }
            }
            val ev = evidence(bookId, chapter, "${type.name}-${value.name}", value.evidence)
            evidences[ev.evidenceId] = ev
            mentions += ChapterEntityMentionEntity(
                bookId = bookId,
                stableChapterId = chapter.stableChapterId,
                chapterIndex = chapter.chapterIndex,
                entityId = entityId,
                rawNameInChapter = value.name,
                normalizedAlias = normalized,
                roleInChapter = value.note,
                evidenceId = ev.evidenceId,
                status = EntityMentionStatus.RESOLVED.name,
                confidence = value.confidence,
            )
            facts += KnowledgeFactEntity(
                factId = stableId("fact-${type.name}", bookId, chapter.stableChapterId, entityId),
                bookId = bookId,
                stableChapterId = chapter.stableChapterId,
                chapterIndex = chapter.chapterIndex,
                factType = type.name,
                subjectEntityId = entityId,
                predicate = "mentioned",
                objectText = value.note,
                knowledgeType = value.knowledgeType,
                confidence = value.confidence,
                evidenceId = ev.evidenceId,
                promptVersion = ChapterExtractor.PROMPT_VERSION,
                schemaVersion = ChapterExtractor.SCHEMA_VERSION,
            )
        }
    }

    private fun evidence(
        bookId: String,
        chapter: ChapterIdentityEntity,
        kind: String,
        quote: String,
    ): KnowledgeEvidenceEntity = KnowledgeEvidenceEntity(
        evidenceId = stableId("evidence", bookId, chapter.stableChapterId, kind, quote),
        bookId = bookId,
        stableChapterId = chapter.stableChapterId,
        chapterIndex = chapter.chapterIndex,
        formatType = if (chapter.sourceHref.startsWith("pdf:")) "PDF" else if (chapter.sourceHref.isNotBlank()) "EPUB" else "TXT",
        locatorType = "chapter_quote",
        locatorData = chapter.sourceHref,
        quoteText = quote,
        normalizedText = ChapterIdentityPlanner.normalizeForIdentity(quote),
        contentHash = ChapterIdentityPlanner.sha256(quote),
    )

    private fun resolveNamedEntityId(
        name: String,
        chapter: KnowledgeChapterDraft,
        bookId: String,
        allEntities: Map<String, CanonicalEntityEntity>,
        aliases: Map<String, EntityAliasEntity>,
    ): String? {
        val normalized = ChapterIdentityPlanner.normalizeForIdentity(name)
        if (normalized.isBlank()) return null
        aliases[normalized]?.let { return it.entityId }
        allEntities.values.firstOrNull {
            ChapterIdentityPlanner.normalizeForIdentity(it.canonicalName) == normalized
        }?.let { return it.entityId }
        val named = buildList {
            addAll(chapter.characters.map { KnowledgeEntityType.PERSON to it })
            addAll(chapter.places.map { KnowledgeEntityType.PLACE to it })
            addAll(chapter.factions.map { KnowledgeEntityType.FACTION to it })
            addAll(chapter.items.map { KnowledgeEntityType.ITEM to it })
        }
        val match = named.firstOrNull { (_, value) ->
            ChapterIdentityPlanner.normalizeForIdentity(value.name) == normalized ||
                value.aliases.any { ChapterIdentityPlanner.normalizeForIdentity(it) == normalized }
        } ?: return null
        val canonical = ChapterIdentityPlanner.normalizeForIdentity(match.second.name)
        return stableId("entity", bookId, match.first.name, canonical)
    }

    private fun stableId(vararg parts: String): String =
        "v2_" + ChapterIdentityPlanner.sha256(parts.joinToString("\u0000")).take(28)
}
