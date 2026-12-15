package com.booknext.app.data.repository

import com.booknext.app.ai.ChapterExtractor
import com.booknext.app.ai.ChapterIdentityPlanner
import com.booknext.app.ai.ExtractPrompts
import com.booknext.app.ai.EventParticipantResolver
import com.booknext.app.ai.ItemQualityPolicy
import com.booknext.app.ai.KnowledgeNarratorIdentity
import com.booknext.app.ai.ItemQualityDecision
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
        val chapter: ChapterIdentityEntity,
        val evidenceId: String,
        val charStart: Long,
        val charEnd: Long,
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
        database.withTransaction {
        val fresh = draft.chapters.mapNotNull {
            database.knowledgeBuildStateDao().identityAt(bookId, it.chapterIndex)
        }.associateBy { it.chapterIndex }
        check(draft.chapters.all {
            val original = identities.getValue(it.chapterIndex)
            val current = fresh[it.chapterIndex]
            current != null && current.stableChapterId == original.stableChapterId && current.normalizedContentHash == original.normalizedContentHash &&
                chapterSources[it.chapterIndex]?.let { text ->
                    ChapterIdentityPlanner.sha256(ChapterIdentityPlanner.normalizeForIdentity(text))
                } == current.normalizedContentHash
        }) { "正文版本已变化，取消旧任务写入" }
        val allEntities = entityDao.allEntities(bookId).associateBy { it.entityId }.toMutableMap()
        val blocked = entityDao.blockedAliases(bookId).toHashSet()
        val aliases = entityDao.allAliases(bookId)
            .mapNotNull { alias ->
                val type = allEntities[alias.entityId]?.entityType ?: return@mapNotNull null
                "$type:${alias.normalizedAlias}" to alias
            }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, rows) ->
                val manual = rows.filter { it.confidence == "MANUAL" }
                val usable = if (manual.isEmpty()) rows else manual
                if (usable.distinctBy { it.entityId }.size == 1 &&
                    (manual.isNotEmpty() || rows.first().normalizedAlias !in blocked))
                    usable.minByOrNull { it.firstSeenChapterIndex }!!
                else rows.first().copy(entityId = "") // 歧义键只作占位，不允许推断身份
            }.toMutableMap()
        val entitiesToWrite = LinkedHashMap<String, CanonicalEntityEntity>()
        val aliasesToWrite = LinkedHashMap<String, EntityAliasEntity>()
        val mentions = ArrayList<ChapterEntityMentionEntity>()
        val facts = ArrayList<KnowledgeFactEntity>()
        val evidences = LinkedHashMap<String, KnowledgeEvidenceEntity>()
        val events = ArrayList<KnowledgeEventEntity>()
        val eventParticipants = ArrayList<EventParticipantEntity>()
        val manualParticipants = ArrayList<EventParticipantEntity>()
        val eventSources = ArrayList<EventSourceEntity>()
        val suspectedLinks = ArrayList<EntitySuspectedLinkEntity>()
        val suppressedFactIds = HashSet<String>()
        val suppressedEventIds = HashSet<String>()

        val itemDecisionRecords = ArrayList<ItemDecisionRecord>()
        val narratorDraft = narrator?.toDraft()
        for (chapterDraft in draft.chapters) {
            val chapter = identities.getValue(chapterDraft.chapterIndex)
            val suppressedEventSignatures = ArrayList<Pair<String, String>>()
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
                oldEventIds.chunked(400).forEach { ids ->
                    manualParticipants += eventDao.participantsFor(ids).filter { it.resolutionMethod == "manual" }
                }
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
                ?.takeIf { it.charEnd > it.charStart }
                ?.also { evidences[it.evidenceId] = it }
            val uniqueEvents = chapterDraft.events.distinctBy { event ->
                ChapterIdentityPlanner.normalizeForIdentity(event.text) + "\u0000" +
                    ChapterIdentityPlanner.normalizeForIdentity(event.quote) + ":" + event.charStart + ":" + event.charEnd + ":" + event.actorMention + ":" + event.patientMention + ":" + event.eventType
            }
            val itemQuality = ItemQualityPolicy.filter(chapterDraft.items, uniqueEvents)
            val qualityItems = itemQuality.kept
            val participantCharacters = if (narratorDraft == null || narrator.chapterIndex > chapter.chapterIndex) {
                chapterDraft.characters
            } else {
                (chapterDraft.characters + narratorDraft).distinctBy {
                    ChapterIdentityPlanner.normalizeForIdentity(it.name)
                }
            }
            addNamed(
                bookId, chapter, KnowledgeEntityType.PERSON,
                if (narratorDraft != null && narrator.chapterIndex == chapter.chapterIndex)
                    participantCharacters else chapterDraft.characters,
                chapterSources[chapter.chapterIndex],
                allEntities, aliases, entitiesToWrite, aliasesToWrite, mentions, facts, evidences, suspectedLinks,
            )

            val oldExtraction = ExtractPrompts.ChapterExtraction(
                summary = chapterDraft.summary,
                events = chapterDraft.events.map { it.quote },
                characters = chapterDraft.characters.map { ExtractPrompts.NamedNote(it.name, it.note) },
                places = chapterDraft.places.map { it.name },
                factions = chapterDraft.factions.map { it.name },
                items = qualityItems.map { ExtractPrompts.NamedNote(it.name, it.note) },
                sawCharsLine = true,
                charsExplicitlyEmpty = chapterDraft.characters.isEmpty(),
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
                state = "source:" + chapter.normalizedContentHash,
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
                check(ev.charEnd > ev.charStart) { "事件缺少可定位的原文，不能将本章标记为已完成" }
                evidences[ev.evidenceId] = ev
                val eventId = stableId(
                    "event",
                    bookId,
                    chapter.stableChapterId,
                    ChapterIdentityPlanner.normalizeForIdentity(event.text),
                    ChapterIdentityPlanner.normalizeForIdentity(event.quote),
                    event.charStart.toString(), event.charEnd.toString(), event.actorMention, event.patientMention, event.eventType,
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
                val verifiedCharacters = participantCharacters.map { person ->
                    val primary = aliases["PERSON:" + ChapterIdentityPlanner.normalizeForIdentity(person.name)]
                    person.copy(aliases = person.aliases.filter { name ->
                        val alias = aliases["PERSON:" + ChapterIdentityPlanner.normalizeForIdentity(name)]
                        alias != null && alias.entityId.isNotBlank() && alias.entityId == primary?.entityId &&
                            alias.firstSeenChapterIndex <= chapter.chapterIndex && alias.evidenceId != null
                    })
                }
                val participantResolution = EventParticipantResolver.resolve(
                    event, verifiedCharacters, narrator?.takeIf { it.chapterIndex <= chapter.chapterIndex },
                )
                val hints = (event.participants + event.actorMention + event.patientMention).filter { it.isNotBlank() }
                val resolvedNames = verifiedCharacters.filter { it.name in participantResolution.names }
                    .flatMap { it.aliases + it.name }.map(ChapterIdentityPlanner::normalizeForIdentity).toSet()
                hints.distinct().forEach { hint ->
                    val key = ChapterIdentityPlanner.normalizeForIdentity(hint)
                    if (key.isNotBlank() && key !in resolvedNames) {
                        suspectedLinks += EntitySuspectedLinkEntity(bookId = bookId, aliasText = hint,
                            normalizedAlias = key, candidateEntityId = null, suggestedCanonicalEntityId = null,
                            evidenceId = ev.evidenceId)
                    }
                }
                val roles = linkedMapOf<String, MutableSet<String>>()
                for (name in participantResolution.names) {
                    val key = ChapterIdentityPlanner.normalizeForIdentity(name)
                    val local = mentions.asSequence().filter {
                        it.stableChapterId == chapter.stableChapterId && it.normalizedAlias == key
                    }.mapNotNull { it.entityId }.filter { allEntities[it]?.entityType == "PERSON" }.distinct().toList()
                    val alias = aliases["PERSON:$key"]?.takeIf {
                        it.firstSeenChapterIndex <= chapter.chapterIndex && it.entityId.isNotBlank() &&
                            (it.evidenceId != null || allEntities[it.entityId]?.canonicalName == name)
                    }
                    val id = if (local.isEmpty()) alias?.entityId else local.singleOrNull()
                    if (id == null || allEntities[id]?.bookId != bookId) {
                        suspectedLinks += EntitySuspectedLinkEntity(bookId = bookId, aliasText = name,
                            normalizedAlias = key, candidateEntityId = null, suggestedCanonicalEntityId = null,
                            evidenceId = ev.evidenceId)
                        continue
                    }
                    val role = roles.getOrPut(id) { linkedSetOf() }
                    val names = verifiedCharacters.firstOrNull { it.name == name }?.aliases.orEmpty() + name
                    if (event.actorMention in names) role += "actor"
                    if (event.patientMention in names) role += "patient"
                }
                roles.forEach { (id, role) ->
                    eventParticipants += EventParticipantEntity(
                        eventId = eventId, entityId = id, role = role.joinToString("|"),
                        evidenceId = ev.evidenceId, confidence = participantResolution.confidence,
                        resolutionMethod = participantResolution.method,
                    )
                }
                // 仅使用逐字证据中方向明确的关系，不把同场、称谓猜测写成事实。
                val people = roles.keys.mapNotNull { id ->
                    val name = allEntities[id]?.canonicalName ?: return@mapNotNull null
                    (id to name).takeIf { name.length >= 2 && name in ev.quoteText }
                }
                if (people.size == 2 && ev.charEnd > ev.charStart) {
                    for ((subject, name) in people) {
                        val (other, target) = people.single { it.first != subject }
                        val a = Regex.escape(name)
                        val b = Regex.escape(target)
                        val relation = Regex("${a}的(父亲|母亲|生父|生母)(?:是|叫|名叫)$b").find(ev.quoteText)
                            ?: Regex("${a}(?:将|把)[^，。！？]{1,16}?(交给|送给|赠给)了?$b").find(ev.quoteText)
                            ?: continue
                        val predicate = relation.groupValues[1]
                        facts += KnowledgeFactEntity(
                            factId = stableId("relation", eventId, subject, predicate, other),
                            bookId = bookId, stableChapterId = chapter.stableChapterId, chapterIndex = chapter.chapterIndex,
                            factType = "RELATION", subjectEntityId = subject, objectEntityId = other,
                            predicate = predicate, objectText = relation.value, evidenceId = ev.evidenceId,
                            confidence = event.confidence, knowledgeType = events.last().knowledgeType,
                            promptVersion = ChapterExtractor.PROMPT_VERSION, schemaVersion = ChapterExtractor.SCHEMA_VERSION,
                        )
                    }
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
                if (evidenceEntity.charEnd <= evidenceEntity.charStart) return@forEach
                evidences[evidenceEntity.evidenceId] = evidenceEntity
                itemDecisionRecords += ItemDecisionRecord(
                    decision = decision,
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
        mentions.distinctBy { listOf(it.stableChapterId, it.entityId, it.normalizedAlias, it.evidenceId) }
            .forEach { entityDao.insertMention(it) }
        entityDao.upsertEvidenceAll(evidences.values.toList())
        entityAttributeDao.upsertAll(entityAttributes)
        val priorLinks = mutableSetOf<Pair<String, String>>()
        database.openHelper.writableDatabase.query(
            "SELECT normalizedAlias,COALESCE(evidenceId,'') FROM entity_suspected_links WHERE bookId=?",
            arrayOf(bookId),
        ).use { cursor ->
            while (cursor.moveToNext()) priorLinks += cursor.getString(0) to cursor.getString(1)
        }
        suspectedLinks.filterNot { (it.normalizedAlias to it.evidenceId.orEmpty()) in priorLinks }.distinctBy {
            listOf(it.bookId, it.normalizedAlias, it.candidateEntityId.orEmpty(), it.suggestedCanonicalEntityId.orEmpty(), it.evidenceId.orEmpty())
        }.forEach { entityDao.insertSuspectedLink(it) }
        val finalFacts = facts.map {
            if (it.factId in suppressedFactIds) it.copy(knowledgeType = KnowledgeType.CONTRADICTED.name) else it
        }
        val finalEvents = events.map {
            if (it.eventId in suppressedEventIds) it.copy(knowledgeType = KnowledgeType.CONTRADICTED.name) else it
        }
        eventDao.upsertFacts(finalFacts)
        finalEvents.forEach { eventDao.upsertEvent(it) }
        val sourcePairs = eventSources.map { it.eventId to it.evidenceId }.toSet()
        manualParticipants.filter { (it.eventId to it.evidenceId) in sourcePairs && it.entityId in allEntities }
            .forEach { manual ->
                eventParticipants.removeAll { it.eventId == manual.eventId && it.entityId == manual.entityId }
                eventParticipants += manual
            }
        check(eventParticipants.all { allEntities[it.entityId]?.bookId == bookId &&
            it.evidenceId != null && (it.eventId to it.evidenceId) in sourcePairs }) { "事件关联校验失败" }
        if (eventParticipants.isNotEmpty()) eventDao.insertParticipants(eventParticipants)
        if (eventSources.isNotEmpty()) eventDao.insertSources(eventSources)
        eventDao.clearOrphanEvents(bookId)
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
        draft.chapters.forEach {
            database.knowledgeLocalPassDao().clearForChapter(bookId, identities.getValue(it.chapterIndex).stableChapterId)
        }
        database.queueKnowledgeIndex(bookId, draft.chapters.map { it.chapterIndex } + listOfNotNull(blockSummary?.let { blockEnd }))
        }
        searchIndexer.refreshPending(database, bookId)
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
            val existingAlias = aliases["${type.name}:$normalized"]
            val canonicalMatches = allEntities.values.filter {
                it.entityType == type.name && ChapterIdentityPlanner.normalizeForIdentity(it.canonicalName) == normalized
            }
            val confirmed = existingAlias?.takeIf {
                it.entityId.isNotBlank() && (it.evidenceId != null || it.entityId.startsWith("manual_") || it.confidence == "MANUAL" ||
                    allEntities[it.entityId]?.canonicalName == value.name)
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
            val canonicalMatch = canonicalMatches.singleOrNull()
            val manual = confirmed?.takeIf { it.entityId.startsWith("manual_") || it.confidence == "MANUAL" }
            val ambiguous = canonicalMatches.size > 1 ||
                (existingAlias?.entityId == "" && canonicalMatch == null) ||
                (confirmed != null && canonicalMatch != null && confirmed.entityId != canonicalMatch.entityId)
            if (ev.charEnd <= ev.charStart || (manual == null && ambiguous)) {
                val proof = ev.takeIf { it.charEnd > it.charStart }
                if (proof != null) evidences[proof.evidenceId] = proof
                suspectedLinks += EntitySuspectedLinkEntity(
                    bookId = bookId, aliasText = value.name, normalizedAlias = normalized,
                    candidateEntityId = canonicalMatch?.entityId,
                    suggestedCanonicalEntityId = confirmed?.entityId, evidenceId = proof?.evidenceId)
                return@forEach
            }
            val entityId = manual?.entityId ?: canonicalMatch?.entityId ?: confirmed?.entityId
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
                canonicalName = existing?.canonicalName ?: value.name,
                firstSeenChapterIndex = minOf(existing?.firstSeenChapterIndex ?: chapter.chapterIndex, chapter.chapterIndex),
                lastSeenChapterIndex = maxOf(existing?.lastSeenChapterIndex ?: chapter.chapterIndex, chapter.chapterIndex),
                updatedAt = System.currentTimeMillis(),
            )
            allEntities[entityId] = updated
            entitiesToWrite[entityId] = updated
            evidences[ev.evidenceId] = ev
            for (name in (listOf(value.name) + value.aliases).distinct()) {
                if (!KnowledgeNamePolicy.usableAlias(name) || name in setOf("我", "俺", "咱")) continue
                val key = ChapterIdentityPlanner.normalizeForIdentity(name)
                val typed = "${type.name}:$key"
                val old = aliases[typed]
                val proof = if (key != normalized && sourceText != null && name.length >= 2 && value.name.length >= 2) {
                    val a = Regex.escape(value.name)
                    val b = Regex.escape(name)
                    val link = """[，,（( ]{0,2}(?:又名|化名|本名|改名|原名|别名|绰号|人称)(?:为|是|叫)?[“「 ]?"""
                    Regex("(?:$a$link$b|$b$link$a)").find(sourceText)?.let { match ->
                        evidence(bookId, chapter, "alias-$normalized-$key", match.value,
                            match.range.first.toLong(), (match.range.last + 1).toLong(), sourceText)
                    }
                } else null
                val supported = proof != null
                if ((old != null && old.entityId != entityId) || (key != normalized && !supported)) {
                    suspectedLinks += EntitySuspectedLinkEntity(bookId = bookId, aliasText = name, normalizedAlias = key,
                        candidateEntityId = old?.entityId?.takeIf { it.isNotBlank() },
                        suggestedCanonicalEntityId = entityId, evidenceId = ev.evidenceId)
                    continue
                }
                if (old != null && (old.confidence == "MANUAL" || old.firstSeenChapterIndex <= chapter.chapterIndex)) continue
                if (proof != null) evidences[proof.evidenceId] = proof
                val row = EntityAliasEntity(id = old?.id ?: 0L, bookId = bookId, entityId = entityId,
                    aliasText = name, normalizedAlias = key, firstSeenChapterIndex = chapter.chapterIndex,
                    confidence = value.confidence, evidenceId = proof?.evidenceId ?: ev.evidenceId.takeIf { name == updated.canonicalName })
                aliases[typed] = row
                aliasesToWrite[typed] = row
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
        evidenceId = stableId("evidence", bookId, chapter.stableChapterId, kind, quote, offset.start.toString(), offset.end.toString()),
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
            if (located.status == KnowledgeQuoteLocationStatus.UNIQUE && quote.isNotBlank() &&
                located.occurrences.single().let { sourceText.substring(it.start, it.end) == quote }) {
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
            if (sourceText == null || quote.isBlank()) return false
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
                val existingEntityId = aliases["${KnowledgeEntityType.ITEM.name}:$normalized"]?.entityId?.takeIf { it.isNotBlank() }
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
            val entityId = aliases["ITEM:$normalized"]?.entityId?.takeIf {
                allEntities[it]?.entityType == KnowledgeEntityType.ITEM.name
            } ?: allEntities.values.singleOrNull {
                it.entityType == KnowledgeEntityType.ITEM.name &&
                    ChapterIdentityPlanner.normalizeForIdentity(it.canonicalName) == normalized
            }?.entityId ?: return@forEach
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
