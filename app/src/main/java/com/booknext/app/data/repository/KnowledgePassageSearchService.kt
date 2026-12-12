package com.booknext.app.data.repository

import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.KnowledgePassageHit
import com.booknext.app.ai.KnowledgePassageSearchResult
import com.booknext.app.ai.KnowledgeRetrievalTrace
import com.booknext.app.ai.LocalVectorEmbeddingService
import com.booknext.app.ai.VectorModels
import com.booknext.app.ai.VectorSettings
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

@Singleton
class KnowledgePassageSearchService @Inject constructor(
    private val store: KnowledgePassageStore,
    private val contentLoader: KnowledgeBookContentLoader,
    private val vectorStore: KnowledgeVectorStore,
    private val embedding: LocalVectorEmbeddingService,
    private val vectorSettings: VectorSettings,
) {
    /**
     * Background/knowledge-only retrieval. It never loads the book file: hits use
     * the FTS preview plus saved offsets and must be treated as locator metadata,
     * not as a reconstructed verbatim quote.
     */
    suspend fun searchKnowledgeOnly(
        bookId: String,
        query: String,
        maxVisibleChapterIndex: Int,
        limit: Int = 6,
    ): KnowledgePassageSearchResult {
        val started = System.nanoTime()
        val stored = try {
            store.search(bookId, query, maxVisibleChapterIndex, limit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return KnowledgePassageSearchResult(
                emptyList(),
                trace(
                    started = started,
                    candidates = 0,
                    denseCandidates = 0,
                    returned = 0,
                    maxVisibleChapterIndex = maxVisibleChapterIndex,
                    limit = limit,
                    degraded = true,
                    reason = e.message,
                ),
            )
        }
        val hits = stored.mapIndexed { index, hit ->
            KnowledgePassageHit(
                passageId = hit.passageId,
                bookId = hit.bookId,
                stableChapterId = hit.stableChapterId,
                chapterIndex = hit.chapterIndex,
                chapterTitle = hit.chapterTitle,
                sourceKind = hit.sourceKind,
                sourceHref = hit.sourceHref,
                charStart = hit.charStart,
                charEnd = hit.charEnd,
                quote = hit.quotePreview,
                score = hit.score,
                rank = index + 1,
            )
        }
        return result(
            hits = hits,
            started = started,
            candidates = stored.size,
            maxVisibleChapterIndex = maxVisibleChapterIndex,
            limit = limit,
        )
    }

    suspend fun search(
        bookId: String,
        query: String,
        maxVisibleChapterIndex: Int,
        limit: Int = KnowledgeRetrievalProfiles.PRODUCTION.resultLimit,
        profile: KnowledgeRetrievalProfile = KnowledgeRetrievalProfiles.PRODUCTION,
        chapters: List<BookChapter>? = null,
    ): KnowledgePassageSearchResult {
        val started = System.nanoTime()
        if (query.isBlank()) {
            return result(
                hits = emptyList(),
                started = started,
                candidates = 0,
                maxVisibleChapterIndex = maxVisibleChapterIndex,
                limit = limit,
            )
        }
        var denseError: String? = null
        val dense = try {
            searchDense(
                bookId = bookId,
                query = query,
                maxVisibleChapterIndex = maxVisibleChapterIndex,
                resultLimit = limit,
                profile = profile,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            denseError = e.message ?: "向量检索失败"
            emptyList()
        }
        val stored = try {
            store.search(bookId, query, maxVisibleChapterIndex, profile.ftsCandidateDepth(limit))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return KnowledgePassageSearchResult(
                emptyList(),
                trace(
                    started,
                    0,
                    dense.size,
                    0,
                    maxVisibleChapterIndex,
                    limit,
                    degraded = true,
                    reason = e.message,
                ),
            )
        }
        val fused = KnowledgeRankFusion.fuseConservative(
            fts = stored,
            dense = dense,
            limit = limit,
            frozenFts = profile.frozenFts,
            denseSupplementSlots = profile.denseSupplementSlots,
        )
        if (fused.isEmpty()) {
            return result(
                hits = emptyList(),
                started = started,
                candidates = 0,
                maxVisibleChapterIndex = maxVisibleChapterIndex,
                limit = limit,
                denseCandidates = dense.size,
                degraded = denseError != null,
                reason = denseError,
            )
        }
        val chapterMap = try {
            chapters?.takeIf { it.isNotEmpty() }?.associateBy { it.index }
                ?: contentLoader.load(bookId).associateBy { it.index }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return KnowledgePassageSearchResult(
                emptyList(),
                trace(
                    started,
                    stored.size,
                    dense.size,
                    0,
                    maxVisibleChapterIndex,
                    limit,
                    degraded = true,
                    reason = e.message,
                ),
            )
        }
        val hits = fused.mapIndexedNotNull { index, passage ->
            val chapter = chapterMap[passage.chapterIndex] ?: return@mapIndexedNotNull null
            if (passage.charStart < 0 || passage.charEnd > chapter.text.length || passage.charEnd <= passage.charStart) {
                return@mapIndexedNotNull null
            }
            KnowledgePassageHit(
                passageId = passage.passageId,
                bookId = passage.bookId,
                stableChapterId = passage.stableChapterId,
                chapterIndex = passage.chapterIndex,
                chapterTitle = passage.chapterTitle,
                sourceKind = passage.sourceKind,
                sourceHref = passage.sourceHref,
                charStart = passage.charStart,
                charEnd = passage.charEnd,
                quote = chapter.text.substring(passage.charStart, passage.charEnd),
                score = passage.score,
                rank = index + 1,
            )
        }
        val dropped = fused.size - hits.size
        return result(
            hits = hits,
            started = started,
            candidates = stored.size,
            denseCandidates = dense.size,
            maxVisibleChapterIndex = maxVisibleChapterIndex,
            limit = limit,
            degraded = denseError != null || dropped > 0,
            reason = denseError
                ?: if (dropped > 0) "段落索引位置与当前正文不一致，已丢弃 $dropped 条候选" else null,
        )
    }

    private suspend fun searchDense(
        bookId: String,
        query: String,
        maxVisibleChapterIndex: Int,
        resultLimit: Int,
        profile: KnowledgeRetrievalProfile,
    ): List<KnowledgePassageStoredHit> {
        if (!vectorSettings.enabled.value) return emptyList()
        val model = VectorModels.byId(vectorSettings.modelId.value) ?: return emptyList()
        val modelKey = vectorSettings.fingerprint(model)
        val embeddingVector = embedding.embedQuery(query)
        if (embeddingVector.isEmpty()) return emptyList()
        val denseHits = vectorStore.search(
            bookId = bookId,
            modelId = modelKey,
            dimensions = model.dimensions,
            query = embeddingVector,
            maxVisibleChapterIndex = maxVisibleChapterIndex,
            limit = profile.denseResultLimit(resultLimit),
            candidateDepth = profile.denseCandidateDepth(resultLimit),
        )
        return denseHits.mapNotNull { hit ->
            store.findById(bookId, hit.passageId)?.copy(score = 1.0 - hit.distance)
        }
    }

    private fun result(
        hits: List<KnowledgePassageHit>,
        started: Long,
        candidates: Int,
        maxVisibleChapterIndex: Int,
        limit: Int,
        denseCandidates: Int = 0,
        degraded: Boolean = false,
        reason: String? = null,
    ) = KnowledgePassageSearchResult(
        hits = hits,
        trace = trace(
            started,
            candidates,
            denseCandidates,
            hits.size,
            maxVisibleChapterIndex,
            limit,
            degraded,
            reason,
        ),
    )

    private fun trace(
        started: Long,
        candidates: Int,
        denseCandidates: Int,
        returned: Int,
        maxVisibleChapterIndex: Int,
        limit: Int,
        degraded: Boolean = false,
        reason: String? = null,
    ) = KnowledgeRetrievalTrace(
        mode = if (denseCandidates > 0) "hybrid" else "fts",
        elapsedMs = (System.nanoTime() - started) / 1_000_000,
        ftsCandidates = candidates,
        denseCandidates = denseCandidates,
        fusedCandidates = if (denseCandidates > 0) candidates + denseCandidates else candidates,
        returned = returned,
        maxVisibleChapterIndex = maxVisibleChapterIndex,
        degraded = degraded,
        degradedReason = reason,
        candidateDepth = limit,
        itemsTruncated = candidates >= limit,
    )
}
