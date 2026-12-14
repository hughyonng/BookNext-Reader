package com.booknext.app.data.repository

import com.booknext.app.ai.ChapterExtractor
import com.booknext.app.ai.ChapterIdentityPlanner
import com.booknext.app.ai.ExtractPrompts
import com.booknext.app.ai.EventParticipantResolver
import com.booknext.app.ai.ItemQualityPolicy
import com.booknext.app.ai.KnowledgeNarratorIdentity
import com.booknext.app.ai.ItemQualityDecision
import com.booknext.app.ai.KnowledgeChapterDraft
import com.booknext.app.ai.KnowledgeChunkDraft
import com.booknext.app.ai.KnowledgeNamedDraft
import com.booknext.app.ai.KnowledgeNamePolicy
import com.booknext.app.ai.KnowledgeQuoteLocator
import com.booknext.app.ai.KnowledgeQuoteLocationStatus
import com.booknext.app.data.local.db.CanonicalEntityEntity
import com.booknext.app.data.local.db.AppDatabase
import com.booknext.app.data.local.db.ChapterEntityMentionEntity
import com.booknext.app.data.local.db.ChapterKnowledgeStatus
import com.booknext.app.data.local.db.EntityAliasEntity
import com.booknext.app.data.local.db.EntityAttributeDao
import com.booknext.app.data.local.db.EntityAttributeEntity
import com.booknext.app.data.local.db.EntityAttributeKey
import com.booknext.app.data.local.db.EntityMentionStatus
import com.booknext.app.data.local.db.EntityQualityStatus
import com.booknext.app.data.local.db.EntitySuspectedLinkEntity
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
import com.booknext.app.data.local.db.KnowledgeEvidenceOffsetBasis
import com.booknext.app.data.local.db.KnowledgeEvidenceOffsetSource
import com.booknext.app.data.local.db.KnowledgeFactEntity
import com.booknext.app.data.local.db.KnowledgeType
import com.booknext.app.data.local.db.ChapterIdentityEntity
import javax.inject.Inject
import javax.inject.Singleton
import androidx.room.withTransaction
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 把一次已校验的分块抽取写成新版知识记录。旧的摘要/人物表也同步写入，
 * 以便新版 UI 完成前现有工具继续可用。
 */
@Singleton
class KnowledgeV2Writer @Inject constructor(
    private val database: AppDatabase,
    private val legacy: ChapterKnowledgeRepository,
    private val entityDao: KnowledgeEntityGraphDao,
    private val eventDao: KnowledgeEventGraphDao,
    private val dependencyDao: KnowledgeDependencyDao,
    private val entityAttributeDao: EntityAttributeDao,
    private val searchIndexer: KnowledgeSearchIndexer,
    private val correction: KnowledgeCorrectionService,
) {
    private val writeMutex = Mutex()

    data class Result(val ok: Boolean, val message: String = "")

    private data class ItemDecisionRecord(
        val decision: ItemQualityDecision,
        val chapterDraft: KnowledgeChapterDraft,
        val chapter: ChapterIdentityEntity,
        val evidenceId: String,
        val charStart: Long,
        val charEnd: Long,
    )

    private data class SearchIndexPayload(
        val facts: List<KnowledgeFactEntity>,
        val entityText: Map<String, String>,
        val events: List<KnowledgeEventEntity>,
        val eventChapters: Map<String, Int>,
        val block: KnowledgeBlockEntity?,
    )

    suspend fun writeBlock(
        bookId: String,
        model: String,
        identities: Map<Int, ChapterIdentityEntity>,
        draft: KnowledgeChunkDraft,
        blockIndex: Int,
        blockStart: Int,
        blockEnd: Int,
        blockSummary: String?,
        chapterSources: Map<Int, String> = emptyMap(),
        blockKind: String = KnowledgeBlockKind.DIRECT.name,
        narrator: KnowledgeNarratorIdentity? = null,
        summaryKnowledgeType: String = KnowledgeType.EXPLICIT.name,
    ): Result {
        if (bookId.isBlank()) return Result(false, "bookId 为空")
        val missingIdentities = draft.chapters.mapNotNull {
            it.chapterIndex.takeIf { index -> index !in identities }
        }
        if (missingIdentities.isNotEmpty()) {
            return Result(false, "缺少章节身份：${missingIdentities.joinToString(",")}")
        }
        return writeMutex.withLock {
        correction.reconcileLegacyEntities(bookId)
        val searchPayload = database.withTransaction {
        val allEntities = entityDao.allEntities(bookId).associateBy { it.entityId }.toMutableMap()
        val aliases = entityDao.allAliases(bookId)
            .mapNotNull { alias ->
                val type = allEntities[alias.entityId]?.entityType ?: return@mapNotNull null
                "$type:${alias.normalizedAlias}" to alias
            }
            .toMap()
            .toMutableMap()
        val entitiesToWrite = LinkedHashMap<String, CanonicalEntityEntity>()
        val aliasesToWrite = LinkedHashMap<String, EntityAliasEntity>()
        val mentions = ArrayList<ChapterEntityMentionEntity>()
        val facts = ArrayList<KnowledgeFactEntity>()
        val evidences = LinkedHashMap<String, KnowledgeEvidenceEntity>()
        val events = ArrayList<KnowledgeEventEntity>()
        val eventParticipants = ArrayList<EventParticipantEntity>()
        val eventSources = ArrayList<EventSourceEntity>()
        val suspectedLinks = ArrayList<EntitySuspectedLinkEntity>()
        val suppressedFactIds = HashSet<String>()
        val suppressedEventIds = HashSet<String>()
        val suppressedEventSignatures = ArrayList<Pair<String, String>>()
        val itemDecisionRecords = ArrayList<ItemDecisionRecord>()
        val narratorDraft = narrator?.toDraft()
        val narratorChapter = narrator?.let { identities[it.chapterIndex] }
        if (narratorDraft != null && narratorChapter != null) {
            addNamed(
                bookId = bookId,
                chapter = narratorChapter,
                type = KnowledgeEntityType.PERSON,
                values = listOf(narratorDraft),
                sourceText = chapterSources[narratorChapter.chapterIndex],
                allEntities = allEntities,
                aliases = aliases,
                entitiesToWrite = entitiesToWrite,
                aliasesToWrite = aliasesToWrite,
                mentions = mentions,
                facts = facts,
                evidences = evidences,
                suspectedLinks = suspectedLinks,
            )
        }

        for (chapterDraft in draft.chapters) {
            val chapter = identities.getValue(chapterDraft.chapterIndex)
            dependencyDao.markBlocksStaleCovering(bookId, chapter.chapterIndex, System.currentTimeMillis())
            entityDao.clearMentionsForChapter(bookId, chapter.stableChapterId)
            suppressedFactIds += eventDao.factIdsForChapterWithType(
                bookId, chapter.stableChapterId, KnowledgeType.CONTRADICTED.name,
            )
            val contradictedEventIds = eventDao.eventIdsForChapterWithType(
                bookId, chapter.stableChapterId, KnowledgeType.CONTRADICTED.name,
            )
            suppressedEventIds += contradictedEventIds
            if (contradictedEventIds.isNotEmpty()) {
                val contradictedEvents = eventDao.eventsFor(contradictedEventIds).associateBy { it.eventId }
                val contradictedSources = eventDao.sourcesFor(contradictedEventIds)
                    .groupBy { it.eventId }
                val evidenceById = entityDao.evidenceVisibleAt(bookId, chapter.chapterIndex)
                    .associateBy { it.evidenceId }
                contradictedEventIds.forEach { eventId ->
                    val event = contradictedEvents[eventId] ?: return@forEach
                    val quote = contradictedSources[eventId]
                        .orEmpty()
                        .firstNotNullOfOrNull { source -> evidenceById[source.evidenceId]?.quoteText }
                        .orEmpty()
                    suppressedEventSignatures +=
                        ChapterIdentityPlanner.normalizeForIdentity(event.title) to
                        ChapterIdentityPlanner.normalizeForIdentity(quote)
                }
            }
            eventDao.clearFactsForChapter(bookId, chapter.stableChapterId)
            val oldEventIds = eventDao.eventIdsForChapter(bookId, chapter.stableChapterId)
            if (oldEventIds.isNotEmpty()) {
                eventDao.clearParticipantsFor(oldEventIds)
                eventDao.clearSourcesFor(oldEventIds)
                eventDao.clearEventsFor(oldEventIds)
            }
            val summaryEvidence = chapterDraft.summaryEvidence
                .takeIf { it.isNotBlank() }
                ?.let {
                    evidence(
                        bookId = bookId,
                        chapter = chapter,
                        kind = "summary",
                        quote = it,
                        proposedStart = null,
                        proposedEnd = null,
                        sourceText = chapterSources[chapter.chapterIndex],
                    )
                }
                ?.also { evidences[it.evidenceId] = it }
            val uniqueEvents = chapterDraft.events.distinctBy { event ->
                ChapterIdentityPlanner.normalizeForIdentity(event.text) + "\u0000" +
                    ChapterIdentityPlanner.normalizeForIdentity(event.quote)
            }
            val itemQuality = ItemQualityPolicy.filter(chapterDraft.items, uniqueEvents)
            val qualityItems = itemQuality.kept
            val participantCharacters = if (narratorDraft == null) {
                chapterDraft.characters
            } else {
                (chapterDraft.characters + narratorDraft).distinctBy {
                    ChapterIdentityPlanner.normalizeForIdentity(it.name)
                }
            }
            val participantChapter = chapterDraft.copy(characters = participantCharacters)

            val oldExtraction = ExtractPrompts.ChapterExtraction(
                summary = chapterDraft.summary,
                events = chapterDraft.events.map { it.quote },
                characters = chapterDraft.characters.map { ExtractPrompts.NamedNote(it.name, it.note) },
                places = chapterDraft.places.map { it.name },
                factions = chapterDraft.factions.map { it.name },
                items = qualityItems.map { ExtractPrompts.NamedNote(it.name, it.note) },
            )
            val eventStatus = when {
                chapterDraft.events.isNotEmpty() -> ChapterKnowledgeStatus.DONE
                chapterDraft.eventsConfirmedEmpty -> ChapterKnowledgeStatus.EMPTY_CONFIRMED
                else -> ChapterKnowledgeStatus.LEGACY_UNKNOWN
            }
            legacy.saveExtraction(
                bookId,
                chapterDraft.chapterIndex,
                oldExtraction,
                model,
                eventStatus = eventStatus,
            )

            facts += KnowledgeFactEntity(
                factId = stableId("fact-summary", bookId, chapter.stableChapterId),
                bookId = bookId,
                stableChapterId = chapter.stableChapterId,
                chapterIndex = chapter.chapterIndex,
                factType = "SUMMARY",
                predicate = "summary",
                objectText = chapterDraft.summary,
                knowledgeType = summaryKnowledgeType,
                confidence = if (summaryKnowledgeType == KnowledgeType.LOCAL_FALLBACK.name) {
                    KnowledgeConfidence.MEDIUM.name
                } else {
                    KnowledgeConfidence.HIGH.name
                },
                evidenceId = summaryEvidence?.evidenceId,
                promptVersion = ChapterExtractor.PROMPT_VERSION,
                schemaVersion = ChapterExtractor.SCHEMA_VERSION,
            )

            uniqueEvents.forEachIndexed { eventIndex, event ->
                val ev = evidence(
                    bookId = bookId,
                    chapter = chapter,
                    kind = "event-$eventIndex",
                    quote = event.quote,
                    proposedStart = event.charStart,
                    proposedEnd = event.charEnd,
                    sourceText = chapterSources[chapter.chapterIndex],
                )
                evidences[ev.evidenceId] = ev
                val eventId = stableId(
                    "event",
                    bookId,
                    chapter.stableChapterId,
                    ChapterIdentityPlanner.normalizeForIdentity(event.text),
                    ChapterIdentityPlanner.normalizeForIdentity(event.quote),
                )
                val normalizedText = ChapterIdentityPlanner.normalizeForIdentity(event.text)
                val normalizedQuote = ChapterIdentityPlanner.normalizeForIdentity(event.quote)
                val correctedByContent = suppressedEventSignatures.any { (oldText, oldQuote) ->
                    oldQuote == normalizedQuote && (
                        oldText == normalizedText ||
                            oldText.contains(normalizedText) ||
                            normalizedText.contains(oldText)
                        )
                }
                events += KnowledgeEventEntity(
                    eventId = eventId,
                    bookId = bookId,
                    eventType = event.eventType.uppercase().ifBlank { "EVENT" },
                    title = event.text,
                    description = event.text,
                    knowledgeType = if (correctedByContent) {
                        KnowledgeType.CONTRADICTED.name
                    } else {
                        event.knowledgeType
                    },
                    confidence = event.confidence,
                    promptVersion = ChapterExtractor.PROMPT_VERSION,
                    schemaVersion = ChapterExtractor.SCHEMA_VERSION,
                )
                val participantResolution = EventParticipantResolver.resolve(
                    event,
                    participantCharacters,
                    narrator,
                )
                participantResolution.names.mapNotNull { name ->
                    resolveNamedEntityId(
                        name = name,
                        chapter = participantChapter,
                        bookId = bookId,
                        allEntities = allEntities,
                        aliases = aliases,
                    )
                }.distinct().forEach { entityId ->
                    eventParticipants += EventParticipantEntity(
                        eventId = eventId,
                        entityId = entityId,
                        evidenceId = ev.evidenceId,
                        confidence = participantResolution.confidence,
                        resolutionMethod = participantResolution.method,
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
                chapterSources[chapter.chapterIndex],
                allEntities, aliases, entitiesToWrite, aliasesToWrite, mentions, facts, evidences, suspectedLinks,
            )
            addNamed(
                bookId, chapter, KnowledgeEntityType.PLACE, chapterDraft.places,
                chapterSources[chapter.chapterIndex],
                allEntities, aliases, entitiesToWrite, aliasesToWrite, mentions, facts, evidences, suspectedLinks,
            )
            addNamed(
                bookId, chapter, KnowledgeEntityType.FACTION, chapterDraft.factions,
                chapterSources[chapter.chapterIndex],
                allEntities, aliases, entitiesToWrite, aliasesToWrite, mentions, facts, evidences, suspectedLinks,
            )
            addNamed(
                bookId, chapter, KnowledgeEntityType.ITEM, qualityItems,
                chapterSources[chapter.chapterIndex],
                allEntities, aliases, entitiesToWrite, aliasesToWrite, mentions, facts, evidences, suspectedLinks,
            )
            itemQuality.decisions.forEach { decision ->
                val normalized = ChapterIdentityPlanner.normalizeForIdentity(decision.item.name)
                if (normalized.isBlank()) return@forEach
                val evidenceEntity = evidence(
                    bookId = bookId,
                    chapter = chapter,
                    kind = "ITEM-${decision.item.name}",
                    quote = decision.item.evidence,
                    proposedStart = decision.item.charStart,
                    proposedEnd = decision.item.charEnd,
                    sourceText = chapterSources[chapter.chapterIndex],
                )
                evidences[evidenceEntity.evidenceId] = evidenceEntity
                itemDecisionRecords += ItemDecisionRecord(
                    decision = decision,
                    chapterDraft = chapterDraft,
                    chapter = chapter,
                    evidenceId = evidenceEntity.evidenceId,
                    charStart = evidenceEntity.charStart,
                    charEnd = evidenceEntity.charEnd,
                )
            }
        }

        val entityAttributes = collectItemQualityAttributes(
            bookId = bookId,
            records = itemDecisionRecords,
            allEntities = allEntities,
            aliases = aliases,
            mentions = mentions,
        )
        entityDao.upsertEntities(entitiesToWrite.values.toList())
        aliasesToWrite.values.forEach { entityDao.upsertAlias(it) }
        mentions.forEach { entityDao.insertMention(it) }
        entityDao.upsertEvidenceAll(evidences.values.toList())
        entityAttributeDao.upsertAll(entityAttributes)
        suspectedLinks.distinctBy {
            listOf(it.bookId, it.normalizedAlias, it.candidateEntityId.orEmpty(), it.suggestedCanonicalEntityId.orEmpty())
        }.forEach { entityDao.insertSuspectedLink(it) }
        val finalFacts = facts.map {
            if (it.factId in suppressedFactIds) it.copy(knowledgeType = KnowledgeType.CONTRADICTED.name) else it
        }
        val finalEvents = events.map {
            if (it.eventId in suppressedEventIds) it.copy(knowledgeType = KnowledgeType.CONTRADICTED.name) else it
        }
        val entityText = allEntities.mapValues { (entityId, entity) ->
            val aliasText = aliases.values
                .asSequence()
                .filter { it.entityId == entityId }
                .filter { KnowledgeNamePolicy.usableAlias(it.aliasText) }
                .map { it.aliasText }
            (sequenceOf(entity.canonicalName) + aliasText)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" ")
        }
        eventDao.upsertFacts(finalFacts)
        finalEvents.forEach { eventDao.upsertEvent(it) }
        val eventChapters = eventSources.groupBy { it.eventId }
            .mapValues { (_, sources) -> sources.minOf { it.chapterIndex } }
        if (eventParticipants.isNotEmpty()) eventDao.insertParticipants(eventParticipants)
        if (eventSources.isNotEmpty()) eventDao.insertSources(eventSources)
        eventDao.clearOrphanEvents(bookId)
        var indexedBlock: KnowledgeBlockEntity? = null
        if (blockSummary != null) {
            val blockId = stableId("block", bookId, blockIndex.toString())
            val blockEntity = KnowledgeBlockEntity(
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
            )
            dependencyDao.upsertBlock(blockEntity)
            indexedBlock = dependencyDao.blocksFor(bookId).firstOrNull { it.blockId == blockId }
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
        SearchIndexPayload(
            facts = finalFacts,
            entityText = entityText,
            events = finalEvents,
            eventChapters = eventChapters,
            block = indexedBlock,
        )
        }
        searchIndexer.replaceFacts(searchPayload.facts, searchPayload.entityText)
        searchIndexer.replaceEvents(searchPayload.events, searchPayload.eventChapters)
        searchPayload.block?.let { searchIndexer.replaceBlock(it) }
        Result(true)
        }
    }

    private fun addNamed(
        bookId: String,
        chapter: ChapterIdentityEntity,
        type: KnowledgeEntityType,
        values: List<KnowledgeNamedDraft>,
        sourceText: String?,
        allEntities: MutableMap<String, CanonicalEntityEntity>,
        aliases: MutableMap<String, EntityAliasEntity>,
        entitiesToWrite: MutableMap<String, CanonicalEntityEntity>,
        aliasesToWrite: MutableMap<String, EntityAliasEntity>,
        mentions: MutableList<ChapterEntityMentionEntity>,
        facts: MutableList<KnowledgeFactEntity>,
        evidences: MutableMap<String, KnowledgeEvidenceEntity>,
        suspectedLinks: MutableList<EntitySuspectedLinkEntity>,
    ) {
        values.forEach { value ->
            if (!KnowledgeNamePolicy.usableEntityName(value.name, type.name)) return@forEach
            val normalized = ChapterIdentityPlanner.normalizeForIdentity(value.name)
            if (normalized.isBlank()) return@forEach
            val aliasKeys = (value.aliases + value.name)
                .filter(KnowledgeNamePolicy::usableAlias)
                .map(ChapterIdentityPlanner::normalizeForIdentity)
                .filter { it.isNotBlank() }
            val existingAlias = aliasKeys.firstNotNullOfOrNull { aliases["${type.name}:$it"] }
            val canonicalMatch = allEntities.values.firstOrNull {
                it.entityType == type.name &&
                    ChapterIdentityPlanner.normalizeForIdentity(it.canonicalName) == normalized
            }
            val localPrefixMatch = if (value.knowledgeType == KnowledgeType.LOCAL_FALLBACK.name) {
                allEntities.values.firstOrNull {
                    if (it.entityType != type.name) return@firstOrNull false
                    val other = ChapterIdentityPlanner.normalizeForIdentity(it.canonicalName)
                    other != normalized &&
                        normalized.length >= 2 &&
                        other.length >= 2 &&
                        (other.startsWith(normalized) || normalized.startsWith(other)) &&
                        kotlin.math.abs(other.length - normalized.length) <= 4
                }
            } else null
            val entityId = existingAlias?.entityId ?: canonicalMatch?.entityId ?: localPrefixMatch?.entityId
                ?: stableId("entity", bookId, type.name, normalized)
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
                canonicalName = when {
                    existing != null &&
                        (existingAlias != null || localPrefixMatch != null || canonicalMatch != null) &&
                        value.name.length > existing.canonicalName.length -> value.name
                    else -> existing?.canonicalName ?: value.name
                },
                firstSeenChapterIndex = minOf(existing?.firstSeenChapterIndex ?: chapter.chapterIndex, chapter.chapterIndex),
                lastSeenChapterIndex = maxOf(existing?.lastSeenChapterIndex ?: chapter.chapterIndex, chapter.chapterIndex),
                updatedAt = System.currentTimeMillis(),
            )
            allEntities[entityId] = updated
            entitiesToWrite[entityId] = updated
            aliasKeys.forEach { aliasKey ->
                val typedKey = "${type.name}:$aliasKey"
                aliases[typedKey]?.let { old ->
                    if (chapter.chapterIndex < old.firstSeenChapterIndex) {
                        val earlier = old.copy(
                            firstSeenChapterIndex = chapter.chapterIndex,
                            updatedAt = System.currentTimeMillis(),
                        )
                        aliases[typedKey] = earlier
                        aliasesToWrite[typedKey] = earlier
                    }
                }
            }
            if (existingAlias == null) {
                val alias = EntityAliasEntity(
                    bookId = bookId,
                    entityId = entityId,
                    aliasText = value.name,
                    normalizedAlias = normalized,
                    firstSeenChapterIndex = chapter.chapterIndex,
                    confidence = value.confidence,
                )
                aliases["${type.name}:$normalized"] = alias
                aliasesToWrite["${type.name}:$normalized"] = alias
            }
            value.aliases.forEach { aliasText ->
                if (!KnowledgeNamePolicy.usableAlias(aliasText)) return@forEach
                val aliasKey = ChapterIdentityPlanner.normalizeForIdentity(aliasText)
                val typedKey = "${type.name}:$aliasKey"
                if (aliasKey.isNotBlank() && typedKey !in aliases) {
                    val alias = EntityAliasEntity(
                        bookId = bookId,
                        entityId = entityId,
                        aliasText = aliasText,
                        normalizedAlias = aliasKey,
                        firstSeenChapterIndex = chapter.chapterIndex,
                        confidence = value.confidence,
                    )
                    aliases[typedKey] = alias
                    aliasesToWrite[typedKey] = alias
                }
            }
            val ev = evidence(
                bookId = bookId,
                chapter = chapter,
                kind = "${type.name}-${value.name}",
                quote = value.evidence,
                proposedStart = value.charStart,
                proposedEnd = value.charEnd,
                sourceText = sourceText,
            )
            evidences[ev.evidenceId] = ev
            if (
                existingAlias != null &&
                canonicalMatch != null &&
                existingAlias.entityId != canonicalMatch.entityId
            ) {
                suspectedLinks += EntitySuspectedLinkEntity(
                    bookId = bookId,
                    aliasText = value.name,
                    normalizedAlias = normalized,
                    candidateEntityId = existingAlias.entityId,
                    suggestedCanonicalEntityId = canonicalMatch.entityId,
                    confidence = KnowledgeConfidence.MEDIUM.name,
                    evidenceId = ev.evidenceId,
                )
            }
            mentions += ChapterEntityMentionEntity(
                bookId = bookId,
                stableChapterId = chapter.stableChapterId,
                chapterIndex = chapter.chapterIndex,
                entityId = entityId,
                rawNameInChapter = value.name,
                normalizedAlias = normalized,
                roleInChapter = value.note,
                charStart = ev.charStart,
                charEnd = ev.charEnd,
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
        proposedStart: Long? = null,
        proposedEnd: Long? = null,
        sourceText: String? = null,
    ): KnowledgeEvidenceEntity {
        val offset = resolveEvidenceOffset(
            quote = quote,
            proposedStart = proposedStart,
            proposedEnd = proposedEnd,
            sourceText = sourceText,
            fallbackHash = chapter.normalizedContentHash,
        )
        return KnowledgeEvidenceEntity(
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
        charStart = offset.start,
        charEnd = offset.end,
        sourceContentHash = offset.sourceContentHash,
        offsetBasis = offset.basis,
        offsetSource = offset.source,
        )
    }

    private data class ResolvedEvidenceOffset(
        val start: Long,
        val end: Long,
        val sourceContentHash: String,
        val basis: String,
        val source: String,
    )

    private fun resolveEvidenceOffset(
        quote: String,
        proposedStart: Long?,
        proposedEnd: Long?,
        sourceText: String?,
        fallbackHash: String,
    ): ResolvedEvidenceOffset {
        val sourceHash = sourceText
            ?.takeIf(String::isNotBlank)
            ?.let(ChapterIdentityPlanner::sha256)
            ?: fallbackHash
        if (proposedStart != null && proposedEnd != null) {
            if (proposedSpanMatches(sourceText, proposedStart, proposedEnd, quote)) {
                return ResolvedEvidenceOffset(
                    start = proposedStart,
                    end = proposedEnd,
                    sourceContentHash = sourceHash,
                    basis = KnowledgeEvidenceOffsetBasis.RAW_CHAPTER,
                    source = KnowledgeEvidenceOffsetSource.PERSISTED,
                )
            }
        }
        if (sourceText != null) {
            val located = KnowledgeQuoteLocator.locate(sourceText, quote)
            if (located.status == KnowledgeQuoteLocationStatus.UNIQUE) {
                val range = located.occurrences.single()
                return ResolvedEvidenceOffset(
                    start = range.start.toLong(),
                    end = range.end.toLong(),
                    sourceContentHash = sourceHash,
                    basis = KnowledgeEvidenceOffsetBasis.RAW_CHAPTER,
                    source = KnowledgeEvidenceOffsetSource.QUOTE_LOOKUP_UNIQUE,
                )
            }
            return ResolvedEvidenceOffset(
                start = 0L,
                end = 0L,
                sourceContentHash = sourceHash,
                basis = KnowledgeEvidenceOffsetBasis.RAW_CHAPTER,
                source = KnowledgeEvidenceOffsetSource.UNRESOLVED,
            )
        }
        return ResolvedEvidenceOffset(
            start = 0L,
            end = 0L,
            sourceContentHash = sourceHash,
            basis = KnowledgeEvidenceOffsetBasis.UNKNOWN,
            source = KnowledgeEvidenceOffsetSource.UNRESOLVED,
        )
    }

    internal companion object {
        internal fun proposedSpanMatches(
            sourceText: String?,
            proposedStart: Long,
            proposedEnd: Long,
            quote: String,
        ): Boolean {
            if (proposedStart < 0 || proposedEnd <= proposedStart) return false
            if (sourceText == null) return true
            if (
                proposedStart > Int.MAX_VALUE ||
                proposedEnd > Int.MAX_VALUE ||
                proposedEnd > sourceText.length
            ) {
                return false
            }
            return sourceText.substring(proposedStart.toInt(), proposedEnd.toInt()) == quote
        }
    }

    private fun itemAttributes(
        bookId: String,
        entityId: String,
        decision: ItemQualityDecision,
        chapterIndex: Int,
        evidenceId: String,
        accepted: Boolean,
    ): List<EntityAttributeEntity> = listOf(
        EntityAttributeEntity(
            bookId = bookId,
            entityId = entityId,
            key = EntityAttributeKey.ITEM_NAME,
            value = decision.item.name,
            confidence = decision.item.confidence,
            evidenceId = evidenceId,
        ),
        EntityAttributeEntity(
            bookId = bookId,
            entityId = entityId,
            key = EntityAttributeKey.ITEM_CLASS,
            value = decision.itemClass.name,
            confidence = decision.item.confidence,
            evidenceId = evidenceId,
        ),
        EntityAttributeEntity(
            bookId = bookId,
            entityId = entityId,
            key = EntityAttributeKey.IMPORTANCE,
            value = decision.importance.name,
            confidence = decision.item.confidence,
            evidenceId = evidenceId,
        ),
        EntityAttributeEntity(
            bookId = bookId,
            entityId = entityId,
            key = EntityAttributeKey.QUALITY_STATUS,
            value = if (accepted) {
                EntityQualityStatus.ACCEPTED
            } else {
                EntityQualityStatus.FILTERED_QUALITY
            },
            confidence = decision.item.confidence,
            evidenceId = evidenceId,
        ),
        EntityAttributeEntity(
            bookId = bookId,
            entityId = entityId,
            key = EntityAttributeKey.QUALITY_REASON,
            value = decision.reason,
            confidence = decision.item.confidence,
            evidenceId = evidenceId,
        ),
        EntityAttributeEntity(
            bookId = bookId,
            entityId = entityId,
            key = EntityAttributeKey.SOURCE_CHAPTER,
            value = chapterIndex.toString(),
            confidence = decision.item.confidence,
            evidenceId = evidenceId,
        ),
    )

    /**
     * 同一批内同名物品只形成一个质量结论：任一章有事件或专名依据就整项保留。
     * 这样质量统计按“物品”计数，不按章节重复计数，也避免保留和过滤状态同时出现。
     */
    private suspend fun collectItemQualityAttributes(
        bookId: String,
        records: List<ItemDecisionRecord>,
        allEntities: Map<String, CanonicalEntityEntity>,
        aliases: Map<String, EntityAliasEntity>,
        mentions: MutableList<ChapterEntityMentionEntity>,
    ): List<EntityAttributeEntity> {
        if (records.isEmpty()) return emptyList()
        val attributes = ArrayList<EntityAttributeEntity>()
        records.groupBy {
            ChapterIdentityPlanner.normalizeForIdentity(it.decision.item.name)
        }.forEach { (normalized, candidates) ->
            if (normalized.isBlank()) return@forEach
            val accepted = candidates.filter { it.decision.accepted }
            val filteredId = stableId("filtered-item", bookId, normalized)
            if (accepted.isEmpty()) {
                val chosen = candidates.minWithOrNull(
                    compareBy<ItemDecisionRecord> { it.chapter.chapterIndex }
                        .thenBy { it.decision.item.name },
                ) ?: return@forEach
                val existingEntityId = aliases["${KnowledgeEntityType.ITEM.name}:$normalized"]?.entityId
                    ?: allEntities.values.firstOrNull {
                        it.entityType == KnowledgeEntityType.ITEM.name &&
                            ChapterIdentityPlanner.normalizeForIdentity(it.canonicalName) == normalized
                    }?.entityId
                if (existingEntityId != null) {
                    entityAttributeDao.deleteEntity(bookId, filteredId)
                    entityDao.clearMentionsForEntity(bookId, filteredId)
                    return@forEach
                }
                attributes += itemAttributes(
                    bookId = bookId,
                    entityId = filteredId,
                    decision = chosen.decision,
                    chapterIndex = chosen.chapter.chapterIndex,
                    evidenceId = chosen.evidenceId,
                    accepted = false,
                )
                mentions += ChapterEntityMentionEntity(
                    bookId = bookId,
                    stableChapterId = chosen.chapter.stableChapterId,
                    chapterIndex = chosen.chapter.chapterIndex,
                    entityId = filteredId,
                    rawNameInChapter = chosen.decision.item.name,
                    normalizedAlias = normalized,
                    roleInChapter = chosen.decision.item.note,
                    charStart = chosen.charStart,
                    charEnd = chosen.charEnd,
                    evidenceId = chosen.evidenceId,
                    status = EntityMentionStatus.FILTERED_QUALITY.name,
                    confidence = chosen.decision.item.confidence,
                )
                return@forEach
            }
            val chosen = accepted.minWithOrNull(
                compareBy<ItemDecisionRecord> { it.decision.importance.ordinal }
                    .thenBy { it.chapter.chapterIndex }
                    .thenBy { it.decision.item.name },
            ) ?: return@forEach
            val entityId = resolveNamedEntityId(
                name = chosen.decision.item.name,
                chapter = chosen.chapterDraft,
                bookId = bookId,
                allEntities = allEntities,
                aliases = aliases,
            ) ?: return@forEach
            entityAttributeDao.deleteEntity(bookId, filteredId)
            entityDao.clearMentionsForEntity(bookId, filteredId)
            attributes += itemAttributes(
                bookId = bookId,
                entityId = entityId,
                decision = chosen.decision,
                chapterIndex = chosen.chapter.chapterIndex,
                evidenceId = chosen.evidenceId,
                accepted = true,
            )
        }
        return attributes
    }

    private fun resolveNamedEntityId(
        name: String,
        chapter: KnowledgeChapterDraft,
        bookId: String,
        allEntities: Map<String, CanonicalEntityEntity>,
        aliases: Map<String, EntityAliasEntity>,
    ): String? {
        val normalized = ChapterIdentityPlanner.normalizeForIdentity(name)
        if (normalized.isBlank()) return null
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
        val type = match.first
        aliases["${type.name}:$normalized"]?.let { return it.entityId }
        allEntities.values.firstOrNull {
            it.entityType == type.name && ChapterIdentityPlanner.normalizeForIdentity(it.canonicalName) == normalized
        }?.let { return it.entityId }
        val canonical = ChapterIdentityPlanner.normalizeForIdentity(match.second.name)
        return stableId("entity", bookId, match.first.name, canonical)
    }

    private fun stableId(vararg parts: String): String =
        "v2_" + ChapterIdentityPlanner.sha256(parts.joinToString("\u0000")).take(28)

    private fun KnowledgeNarratorIdentity.toDraft(): KnowledgeNamedDraft =
        KnowledgeNamedDraft(
            name = name,
            note = "全书第一人称叙述者",
            evidence = evidence,
            aliases = listOf("我", "俺", "咱"),
            confidence = confidence,
        )
}
