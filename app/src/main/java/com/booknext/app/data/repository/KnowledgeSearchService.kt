package com.booknext.app.data.repository

import com.booknext.app.ai.BookCorpus
import com.booknext.app.ai.KnowledgeCite
import com.booknext.app.data.local.db.KnowledgeBlockEntity
import com.booknext.app.data.local.db.KnowledgeEventEntity
import com.booknext.app.data.local.db.KnowledgeFactEntity
import com.booknext.app.data.local.db.KnowledgeType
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
) {
    suspend fun search(
        snapshot: KnowledgeSnapshot,
        query: String,
        limit: Int = 8,
    ): List<KnowledgeSearchHit> {
        if (query.isBlank()) return emptyList()
        val expanded = expandAliases(snapshot, query)
        val qTokens = BookCorpus.tokens(expanded).distinct()
        if (qTokens.isEmpty()) return emptyList()
        runCatching { indexer.ensureSnapshotIndexed(snapshot) }
        val hits = ArrayList<KnowledgeSearchHit>()

        snapshot.facts
            .filter { it.knowledgeType != KnowledgeType.CONTRADICTED.name }
            .forEach { fact ->
                val score = score(qTokens, "${fact.predicate} ${fact.objectText}")
                if (score > 0) hits += KnowledgeSearchHit(
                    kind = "fact:${fact.factType}",
                    id = fact.factId,
                    startChapter = fact.chapterIndex,
                    endChapter = fact.chapterIndex,
                    evidenceId = fact.evidenceId,
                    quote = snapshot.evidence.firstOrNull { it.evidenceId == fact.evidenceId }?.quoteText.orEmpty(),
                    text = fact.objectText,
                    score = score,
                )
            }
        snapshot.events.forEach { event ->
            val score = score(qTokens, "${event.title} ${event.description} ${event.cause} ${event.result}")
            if (score > 0) {
                val sources = snapshot.eventSources.filter { it.eventId == event.eventId }
                val firstSource = sources.minByOrNull { it.sequence }
                hits += KnowledgeSearchHit(
                    kind = "event",
                    id = event.eventId,
                    startChapter = sources.minOfOrNull { it.chapterIndex } ?: 0,
                    endChapter = sources.maxOfOrNull { it.chapterIndex } ?: 0,
                    evidenceId = firstSource?.evidenceId,
                    quote = snapshot.evidence.firstOrNull { it.evidenceId == firstSource?.evidenceId }?.quoteText.orEmpty(),
                    text = listOf(event.title, event.description, event.result).filter { it.isNotBlank() }.joinToString(" "),
                    score = score,
                )
            }
        }
        snapshot.blocks.forEach { block: KnowledgeBlockEntity ->
            val score = score(qTokens, block.summary)
            if (score > 0) hits += KnowledgeSearchHit(
                kind = "block",
                id = block.blockId,
                startChapter = block.startChapter,
                endChapter = block.endChapter,
                evidenceId = null,
                quote = "",
                text = block.summary,
                score = score,
            )
        }
        val ftsOrder = runCatching {
            indexer.searchIds(
                bookId = snapshot.scope.bookId,
                maxVisibleChapterIndex = if (snapshot.scope.guardEnabled) {
                    snapshot.scope.maxVisibleChapterIndex
                } else {
                    Int.MAX_VALUE
                },
                query = expanded,
                limit = limit * 4,
            )
        }.getOrDefault(emptyList()).withIndex().associate { it.value to it.index }
        return hits.sortedWith(
            compareBy<KnowledgeSearchHit> { ftsOrder[it.id] ?: Int.MAX_VALUE }
                .thenByDescending { it.score }
                .thenBy { it.chapterIndex },
        ).take(limit)
    }

    private fun expandAliases(snapshot: KnowledgeSnapshot, query: String): String {
        val normalized = query.lowercase()
        val aliases = snapshot.aliases
            .filter { it.aliasText.isNotBlank() && normalized.contains(it.aliasText.lowercase()) }
            .map { it.entityId }
            .toSet()
        if (aliases.isEmpty()) return query
        val names = snapshot.entities.filter { it.entityId in aliases }.map { it.canonicalName }
        return (listOf(query) + names).joinToString(" ")
    }

    private fun score(queryTokens: List<String>, text: String): Double {
        val textTokens = BookCorpus.tokens(text).toSet()
        if (textTokens.isEmpty()) return 0.0
        val hits = queryTokens.count { it in textTokens }
        if (hits == 0) return 0.0
        return hits.toDouble() / queryTokens.size + hits.toDouble() / (textTokens.size + 1)
    }
}
