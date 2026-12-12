package com.booknext.app.data.repository

import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.KnowledgeCite
import com.booknext.app.ai.KnowledgePassageSearchResult
import com.booknext.app.data.local.db.KnowledgeBlockEntity
import com.booknext.app.data.local.db.KnowledgeBlockStatus
import com.booknext.app.data.local.db.KnowledgeEventEntity
import com.booknext.app.data.local.db.KnowledgeFactEntity
import com.booknext.app.data.local.db.KnowledgeType
import com.booknext.app.data.local.db.KnowledgeTokenizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class KnowledgeSearchHit(
    val kind: String,
    val id: String,
    val startChapter: Int,
    val endChapter: Int,
    val evidenceId: String?,
    val quote: String,
    val text: String,
    val score: Double,
) {
    val chapterIndex: Int get() = startChapter

    fun toCite(): KnowledgeCite = KnowledgeCite(
        id = id,
        kind = kind,
        startChapter = startChapter,
        endChapter = endChapter,
        quote = quote,
        evidenceId = evidenceId,
    )
}

/**
 * 新版知识检索的第一版：在已按 KnowledgeAccessScope 过滤后的快照上做 token/BM25 近似检索。
 * 后续可替换为 FTS5/向量实现，调用方不依赖具体索引。
 */
@Singleton
class KnowledgeSearchService @Inject constructor(
    private val indexer: KnowledgeSearchIndexer,
    private val passageSearch: KnowledgePassageSearchService? = null,
) {
    /**
     * 段落检索默认保留原始问题。实体别名扩展会增加 query term，实测会挤掉普通事实和因果题的
     * FTS 命中，因此只在调用方明确识别为别名问法时才启用。
     */
    suspend fun searchPassages(
        snapshot: KnowledgeSnapshot,
        query: String,
        limit: Int = 8,
        chapters: List<BookChapter>? = null,
        expandAliases: Boolean = false,
    ): KnowledgePassageSearchResult = passageSearch?.search(
        bookId = snapshot.scope.bookId,
        query = if (expandAliases) {
            KnowledgeQueryAliasExpander.expand(snapshot, query).text
        } else {
            query
        },
        maxVisibleChapterIndex = if (snapshot.scope.guardEnabled) {
            snapshot.scope.maxVisibleChapterIndex
        } else {
            Int.MAX_VALUE
        },
        limit = limit,
        chapters = chapters,
    ) ?: KnowledgePassageSearchResult(
        hits = emptyList(),
        trace = com.booknext.app.ai.KnowledgeRetrievalTrace(
            mode = "fts",
            elapsedMs = 0,
            ftsCandidates = 0,
            returned = 0,
            maxVisibleChapterIndex = snapshot.scope.maxVisibleChapterIndex,
            degraded = true,
            degradedReason = "段落检索服务未接入",
            candidateDepth = limit,
        ),
    )

    /**
     * 评测专用 evidence-first 路径：先检索原文 evidence，再回指事实和事件。
     * 不替换现有知识库检索，也不参与生产问答。
     */
    suspend fun searchEvidenceFirst(
        snapshot: KnowledgeSnapshot,
        query: String,
        limit: Int = 8,
    ): List<KnowledgeSearchHit> = withContext(Dispatchers.Default) {
        if (query.isBlank()) return@withContext emptyList()
        try {
            indexer.ensureSnapshotIndexed(snapshot)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return@withContext emptyList()
        }
        val maxVisibleChapterIndex = if (snapshot.scope.guardEnabled) {
            snapshot.scope.maxVisibleChapterIndex
        } else {
            Int.MAX_VALUE
        }
        val directEvidenceIds = try {
            indexer.searchEvidenceIds(
                bookId = snapshot.scope.bookId,
                maxVisibleChapterIndex = maxVisibleChapterIndex,
                query = query,
                limit = limit * 4,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }

        val evidenceById = snapshot.evidence.associateBy { it.evidenceId }
        val eventsById = snapshot.events.associateBy { it.eventId }
        val sourcesByEvent = snapshot.eventSources.groupBy { it.eventId }
        val sourcesByEvidence = snapshot.eventSources.groupBy { it.evidenceId }
        val factsByEvidence = snapshot.facts
            .filter { it.evidenceId != null }
            .groupBy { it.evidenceId }
        val participantsByEvent = snapshot.eventParticipants.groupBy { it.eventId }
        val queryEntityIds = KnowledgeQueryAliasExpander.expand(snapshot, query).matchedEntityIds
        val queryMentionChapters = snapshot.mentions
            .filter { it.entityId in queryEntityIds }
            .map { it.chapterIndex }
            .toSet()
        val aliasesByEntity = snapshot.aliases.groupBy { it.entityId }
        val entityText = snapshot.entities.associate { entity ->
            val aliases = aliasesByEntity[entity.entityId].orEmpty().map { it.aliasText }
            entity.entityId to (listOf(entity.canonicalName) + aliases).distinct().joinToString(" ")
        }
        val evidenceIds = directEvidenceIds
            .distinct()
            .take(limit * 4)
        if (evidenceIds.isEmpty()) return@withContext emptyList()
        val hits = LinkedHashMap<String, KnowledgeSearchHit>()

        val orderedEvidenceIds = evidenceIds.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<String>> { (_, evidenceId) ->
                    if (queryEntityIds.isEmpty()) {
                        false
                    } else {
                        val evidence = evidenceById[evidenceId]
                        val participantMatch = sourcesByEvidence[evidenceId].orEmpty().any { source ->
                            participantsByEvent[source.eventId].orEmpty().any {
                                it.entityId in queryEntityIds
                            }
                        }
                        participantMatch ||
                            (evidence != null && evidence.chapterIndex in queryMentionChapters)
                    }
                }.thenBy { it.index },
            )
            .map { it.value }

        orderedEvidenceIds.forEachIndexed { evidenceRank, evidenceId ->
            val evidence = evidenceById[evidenceId] ?: return@forEachIndexed
            val score = 1.0 / (evidenceRank + 1)
            sourcesByEvidence[evidenceId].orEmpty().forEach { source ->
                val event = eventsById[source.eventId] ?: return@forEach
                val eventSources = sourcesByEvent[event.eventId].orEmpty()
                val participants = participantsByEvent[event.eventId].orEmpty()
                    .mapNotNull { entityText[it.entityId] }
                    .joinToString(" ")
                hits.putIfAbsent(
                    "event:${event.eventId}",
                    KnowledgeSearchHit(
                        kind = "event",
                        id = event.eventId,
                        startChapter = eventSources.minOfOrNull { it.chapterIndex }
                            ?: evidence.chapterIndex,
                        endChapter = eventSources.maxOfOrNull { it.chapterIndex }
                            ?: evidence.chapterIndex,
                        evidenceId = evidence.evidenceId,
                        quote = evidence.quoteText,
                        text = listOf(
                            evidence.quoteText,
                            event.title,
                            event.description,
                            event.result,
                            participants,
                        ).filter { it.isNotBlank() }.joinToString(" "),
                        score = score,
                    ),
                )
            }
            factsByEvidence[evidenceId].orEmpty().forEach { fact ->
                hits.putIfAbsent(
                    "fact:${fact.factId}",
                    KnowledgeSearchHit(
                        kind = "fact:${fact.factType}",
                        id = fact.factId,
                        startChapter = fact.chapterIndex,
                        endChapter = fact.chapterIndex,
                        evidenceId = evidence.evidenceId,
                        quote = evidence.quoteText,
                        text = listOf(evidence.quoteText, fact.predicate, fact.objectText)
                            .filter { it.isNotBlank() }
                            .joinToString(" "),
                        score = score,
                    ),
                )
            }
        }
        hits.values
            .sortedWith(
                compareByDescending<KnowledgeSearchHit> { it.score }
                    .thenBy { it.chapterIndex }
                    .thenBy { it.id },
            )
            .take(limit)
    }

    suspend fun search(
        snapshot: KnowledgeSnapshot,
        query: String,
        limit: Int = 8,
    ): List<KnowledgeSearchHit> = withContext(Dispatchers.Default) {
        if (query.isBlank()) return@withContext emptyList()
        val expandedQuery = KnowledgeQueryAliasExpander.expand(snapshot, query)
        val qTokens = KnowledgeTokenizer.tokens(expandedQuery.text).distinct()
        if (qTokens.isEmpty()) return@withContext emptyList()
        try {
            indexer.ensureSnapshotIndexed(snapshot)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // 内存快照检索仍可使用。
        }
        val ftsIds = try {
            indexer.searchIds(
                bookId = snapshot.scope.bookId,
                maxVisibleChapterIndex = if (snapshot.scope.guardEnabled) {
                    snapshot.scope.maxVisibleChapterIndex
                } else {
                    Int.MAX_VALUE
                },
                query = expandedQuery.text,
                limit = limit * 4,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
        val ftsOrder = ftsIds.withIndex().associate { it.value to it.index }
        val recall = ftsOrder.keys
        val hits = ArrayList<KnowledgeSearchHit>()
        val aliasesByEntity = snapshot.aliases.groupBy { it.entityId }
        val evidenceById = snapshot.evidence.associateBy { it.evidenceId }
        val participantsByEvent = snapshot.eventParticipants.groupBy { it.eventId }
        val sourcesByEvent = snapshot.eventSources.groupBy { it.eventId }
        val entityText = snapshot.entities.associate { entity ->
            val aliases = aliasesByEntity[entity.entityId].orEmpty().map { it.aliasText }
            entity.entityId to (listOf(entity.canonicalName) + aliases).distinct().joinToString(" ")
        }

        snapshot.facts
            .filter { it.knowledgeType != KnowledgeType.CONTRADICTED.name }
            .filter { recall.isEmpty() || it.factId in recall }
            .forEach { fact ->
                val searchable = buildString {
                    append(fact.predicate).append(' ').append(fact.objectText)
                    fact.subjectEntityId?.let(entityText::get)?.let { append(' ').append(it) }
                    fact.objectEntityId?.let(entityText::get)?.let { append(' ').append(it) }
                }
                val score = score(qTokens, searchable)
                if (score > 0) hits += KnowledgeSearchHit(
                    kind = "fact:${fact.factType}",
                    id = fact.factId,
                    startChapter = fact.chapterIndex,
                    endChapter = fact.chapterIndex,
                    evidenceId = fact.evidenceId,
                    quote = fact.evidenceId?.let(evidenceById::get)?.quoteText.orEmpty(),
                    text = fact.objectText,
                    score = score,
                )
            }
        snapshot.events.filter { recall.isEmpty() || it.eventId in recall }.forEach { event ->
            val participants = participantsByEvent[event.eventId].orEmpty()
                .mapNotNull { entityText[it.entityId] }
                .joinToString(" ")
            val score = score(
                qTokens,
                "${event.title} ${event.description} ${event.cause} ${event.result} $participants",
            )
            if (score > 0) {
                val sources = sourcesByEvent[event.eventId].orEmpty()
                val firstSource = sources.minByOrNull { it.sequence }
                hits += KnowledgeSearchHit(
                    kind = "event",
                    id = event.eventId,
                    startChapter = sources.minOfOrNull { it.chapterIndex } ?: 0,
                    endChapter = sources.maxOfOrNull { it.chapterIndex } ?: 0,
                    evidenceId = firstSource?.evidenceId,
                    quote = firstSource?.evidenceId?.let(evidenceById::get)?.quoteText.orEmpty(),
                    text = listOf(event.title, event.description, event.result).filter { it.isNotBlank() }.joinToString(" "),
                    score = score,
                )
            }
        }
        snapshot.blocks.filter { recall.isEmpty() || it.blockId in recall }.forEach { block: KnowledgeBlockEntity ->
            val score = score(qTokens, block.summary)
            if (score > 0) hits += KnowledgeSearchHit(
                kind = "block",
                id = block.blockId,
                startChapter = block.startChapter,
                endChapter = block.endChapter,
                evidenceId = null,
                quote = "",
                text = if (block.status == KnowledgeBlockStatus.STALE.name) {
                    "（此阶段摘要可能过期，正在等待后台重建）${block.summary}"
                } else {
                    block.summary
                },
                score = score,
            )
        }
        hits.sortedWith(
            compareBy<KnowledgeSearchHit> { ftsOrder[it.id] ?: Int.MAX_VALUE }
                .thenByDescending { it.score }
                .thenBy { it.chapterIndex },
        ).take(limit)
    }

    private fun score(queryTokens: List<String>, text: String): Double {
        val textTokens = KnowledgeTokenizer.tokens(text).toSet()
        if (textTokens.isEmpty()) return 0.0
        val hits = queryTokens.count { it in textTokens }
        if (hits == 0) return 0.0
        return hits.toDouble() / queryTokens.size + hits.toDouble() / (textTokens.size + 1)
    }
}
