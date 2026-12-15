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

data class KnowledgePassageSearchOutcome(
    val result: KnowledgePassageSearchResult,
    val ranked: KnowledgeFtsRankedResult?,
)

@Singleton
class KnowledgePassageSearchService @Inject constructor(
    private val store: KnowledgePassageStore,
    private val contentLoader: KnowledgeBookContentLoader,
    private val vectorStore: KnowledgeVectorStore,
    private val embedding: LocalVectorEmbeddingService,
    private val vectorSettings: VectorSettings,
) {
    // 旧索引只有分词预览，保留定位，禁止把分词结果当引文。
    suspend fun searchKnowledgeOnly(
        bookId: String,
        query: String,
        maxVisibleChapterIndex: Int,
        limit: Int = 8,
        minChapter: Int = 0,
        progress: Double = 1.0,
        mode: KnowledgeFtsMode = KnowledgeFtsMode.PURE,
        aliasSnapshot: KnowledgeSnapshot? = null,
        includeBranchCandidates: Boolean = false,
        chapterNumberIndex: Map<Int, Int> = emptyMap(),
        knowledgeSnapshot: KnowledgeSnapshot? = null,
    ): KnowledgePassageSearchResult = searchKnowledgeOnlyDetailed(
        bookId = bookId,
        query = query,
        maxVisibleChapterIndex = maxVisibleChapterIndex,
        limit = limit,
        minChapter = minChapter,
        progress = progress,
        mode = mode,
        aliasSnapshot = aliasSnapshot,
        includeBranchCandidates = includeBranchCandidates,
        chapterNumberIndex = chapterNumberIndex,
        knowledgeSnapshot = knowledgeSnapshot,
    ).result

    /**
     * 纯 FTS 生产入口的详细版本。
     *
     * 计时从接收原始 query 开始，包含查询计划、别名计划、分支检索、合并和结果映射；
     * 验收测试直接调用该入口，保证测试与生产走同一条代码路径。
     */
    suspend fun searchKnowledgeOnlyDetailed(
        bookId: String,
        query: String,
        maxVisibleChapterIndex: Int,
        limit: Int = 8,
        minChapter: Int = 0,
        progress: Double = 1.0,
        mode: KnowledgeFtsMode = KnowledgeFtsMode.PURE,
        aliasSnapshot: KnowledgeSnapshot? = null,
        includeBranchCandidates: Boolean = false,
        chapterNumberIndex: Map<Int, Int> = emptyMap(),
        knowledgeSnapshot: KnowledgeSnapshot? = null,
    ): KnowledgePassageSearchOutcome {
        val started = System.nanoTime()
        if (query.isBlank()) {
            val empty = result(
                hits = emptyList(),
                started = started,
                candidates = 0,
                maxVisibleChapterIndex = maxVisibleChapterIndex,
                limit = limit,
            )
            return KnowledgePassageSearchOutcome(empty, null)
        }
        val aliasPlan = if (mode == KnowledgeFtsMode.ALIAS && aliasSnapshot != null) {
            KnowledgeQueryAliasExpander.plan(aliasSnapshot, query)
        } else {
            null
        }
        val ranked = try {
            val plan = KnowledgeFtsQueryPlanner.plan(
                query = query,
                depth = KnowledgeRetrievalProfiles.PRODUCTION.ftsCandidateDepth(limit),
                resultLimit = KnowledgeRetrievalProfiles.PRODUCTION.resultLimit,
                mode = mode,
                aliasPlan = aliasPlan,
                chapterNumberIndex = chapterNumberIndex,
            )
            val supplemental = if (knowledgeSnapshot != null) {
                try {
                    KnowledgeEventCandidateRetriever.branches(knowledgeSnapshot, plan)
                        .mapNotNull { request ->
                            val hits = store.passagesCoveringEvidence(
                                bookId = bookId,
                                spans = request.evidence,
                                maxVisibleChapterIndex = maxVisibleChapterIndex,
                                minChapter = minChapter,
                                progress = progress,
                            )
                            if (hits.isEmpty()) null
                            else KnowledgeFtsBranchHit(request.branch, hits)
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            store.rankedWithDiagnostics(
                bookId = bookId,
                query = query,
                maxChapter = maxVisibleChapterIndex,
                depth = KnowledgeRetrievalProfiles.PRODUCTION.ftsCandidateDepth(limit),
                minChapter = minChapter,
                progress = progress,
                mode = mode,
                aliasPlan = aliasPlan,
                includeBranchCandidates = includeBranchCandidates,
                chapterNumberIndex = chapterNumberIndex,
                planOverride = plan,
                supplementalBranchHits = supplemental,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val failed = KnowledgePassageSearchResult(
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
            return KnowledgePassageSearchOutcome(failed, null)
        }
        val hits = ranked.hits.take(limit.coerceAtLeast(0)).mapIndexed { index, hit ->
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
                quote = hit.original,
                chapterLength = hit.chapterLength,
                chapterHash = hit.chapterHash,
                score = hit.score,
                rank = index + 1,
            )
        }
        val mapped = result(
            hits = hits,
            started = started,
            candidates = ranked.hits.size,
            maxVisibleChapterIndex = maxVisibleChapterIndex,
            limit = limit,
        )
        return KnowledgePassageSearchOutcome(mapped, ranked)
    }

    /**
     * 生产段落检索入口：向量关闭时走纯 FTS + 事件/摘要候选层；
     * 向量开启时仍保留原有混合路径，不让 B 路线绕过向量策略。
     */
    suspend fun searchForSnapshot(
        snapshot: KnowledgeSnapshot,
        query: String,
        limit: Int = KnowledgeRetrievalProfiles.PRODUCTION.resultLimit,
        chapters: List<BookChapter>? = null,
        expandAliases: Boolean = false,
    ): KnowledgePassageSearchResult {
        if (vectorSettings.enabled.value) {
            return search(
                bookId = snapshot.scope.bookId,
                query = query,
                maxVisibleChapterIndex = if (snapshot.scope.guardEnabled) {
                    snapshot.scope.maxVisibleChapterIndex
                } else {
                    Int.MAX_VALUE
                },
                limit = limit,
                chapters = chapters,
                expanded = if (expandAliases) {
                    KnowledgeQueryAliasExpander.expand(snapshot, query).text
                } else {
                    query
                },
            )
        }
        return searchKnowledgeOnlyDetailed(
            bookId = snapshot.scope.bookId,
            query = query,
            maxVisibleChapterIndex = if (snapshot.scope.guardEnabled) {
                snapshot.scope.maxVisibleChapterIndex
            } else {
                Int.MAX_VALUE
            },
            limit = limit,
            mode = if (expandAliases) KnowledgeFtsMode.ALIAS else KnowledgeFtsMode.PURE,
            aliasSnapshot = if (expandAliases) snapshot else null,
            knowledgeSnapshot = snapshot,
        ).result
    }

    suspend fun search(
        bookId: String,
        query: String,
        maxVisibleChapterIndex: Int,
        limit: Int = KnowledgeRetrievalProfiles.PRODUCTION.resultLimit,
        profile: KnowledgeRetrievalProfile = KnowledgeRetrievalProfiles.PRODUCTION,
        chapters: List<BookChapter>? = null,
        expanded: String = query,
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
            store.ranked(bookId, query, maxVisibleChapterIndex, profile.ftsCandidateDepth(limit), expanded = expanded)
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
        val hashes = mutableMapOf<Int, String>()
        var dropped = 0
        val hits = (fused + stored).distinctBy { it.passageId }.asSequence().mapIndexedNotNull { index, passage ->
            dropped++
            val chapter = chapterMap[passage.chapterIndex] ?: return@mapIndexedNotNull null
            if (passage.charStart < 0 || passage.charEnd > chapter.text.length || passage.charEnd <= passage.charStart) {
                return@mapIndexedNotNull null
            }
            val raw = chapter.text.substring(passage.charStart, passage.charEnd)
            val hash = hashes.getOrPut(chapter.index) {
                com.booknext.app.ai.ChapterIdentityPlanner.run { sha256(normalizeForIdentity(chapter.text)) }
            }
            if (passage.bookId != bookId || chapter.index > maxVisibleChapterIndex ||
                !passage.matchesSource(hash, raw)) return@mapIndexedNotNull null
            dropped--
            KnowledgePassageHit(
                chapterHash = hash,
                chapterLength = chapter.text.length,
                passageId = passage.passageId,
                bookId = passage.bookId,
                stableChapterId = passage.stableChapterId,
                chapterIndex = passage.chapterIndex,
                chapterTitle = passage.chapterTitle,
                sourceKind = passage.sourceKind,
                sourceHref = passage.sourceHref,
                charStart = passage.charStart,
                charEnd = passage.charEnd,
                quote = raw,
                score = passage.score,
                rank = index + 1,
            )
        }.take(limit.coerceAtLeast(0)).mapIndexed { i, hit -> hit.copy(rank = i + 1) }.toList()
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
        candidateDepth = KnowledgeRetrievalProfiles.PRODUCTION.ftsCandidateDepth(),
        itemsTruncated = candidates >= limit,
    )
}
