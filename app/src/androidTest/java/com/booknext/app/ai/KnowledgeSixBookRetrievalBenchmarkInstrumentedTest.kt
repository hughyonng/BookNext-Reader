package com.booknext.app.ai

import android.util.Log
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.booknext.app.data.repository.KnowledgeAccessScope
import com.booknext.app.data.repository.KnowledgePassageStore
import com.booknext.app.data.repository.KnowledgePassageStoredHit
import com.booknext.app.data.repository.KnowledgeQueryAliasExpander
import com.booknext.app.data.repository.KnowledgeRankFusion
import com.booknext.app.data.repository.KnowledgeRetrievalProfiles
import com.booknext.app.data.repository.KnowledgeSnapshot
import com.booknext.app.data.repository.KnowledgeVectorStore
import dagger.hilt.android.EntryPointAccessors
import java.util.UUID
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 六书检索 A/B：纯 FTS、纯 Dense、普通 RRF 和保守融合。
 *
 * 排名同时输出章节级兼容指标和 passage/gold-span 级指标。候选深度与生产共用
 * [KnowledgeRetrievalProfiles.PRODUCTION]，避免 benchmark 和生产各用一套参数。
 */
@RunWith(AndroidJUnit4::class)
class KnowledgeSixBookRetrievalBenchmarkInstrumentedTest {
    @Test
    fun comparesRetrievalStrategiesAcrossSixGoldenBooks() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val retrievalProfile = KnowledgeRetrievalProfiles.PRODUCTION
        val resultLimit = retrievalProfile.resultLimit
        val settings = VectorSettings(context)
        val requestedModel = InstrumentationRegistry.getArguments().getString("vectorModel")
        val model = VectorModels.byId(requestedModel ?: settings.modelId.value)
            ?: VectorModels.BGE_SMALL_ZH
        val modelStore = VectorModelStore(context)
        assumeTrue("${model.label} GGUF is not installed", modelStore.isReady(model))
        settings.selectModel(model)
        settings.setEnabled(true)
        val modelKey = settings.fingerprint(model)
        val embedding = LocalVectorEmbeddingService(modelStore, settings)
        val vectorStore = KnowledgeVectorStore(context)
        val passageStore = KnowledgePassageStore(context)
        val entry = EntryPointAccessors.fromApplication(
            context.applicationContext,
            KnowledgeEvaluationEntryPoint::class.java,
        )
        val entities = entry.books().observeAll().first()
        val content = entry.content()
        val states = entry.buildStates()
        val knowledgeRead = entry.knowledgeRead()
        val chaptersByBook = HashMap<String, List<BookChapter>>()
        val snapshotsByBook = HashMap<String, KnowledgeSnapshot>()

        KnowledgeRetrievalGoldenSet.books.forEach { book ->
            val entity = entities.firstOrNull { it.bookId == book.bookId }
                ?: entities.firstOrNull { it.title.contains(book.titleMatch) }
                ?: error("没有找到测试书：${book.label}")
            val chapters = content.load(book.bookId)
            chaptersByBook[book.label] = chapters
            val previousIdentities = states.identitiesFor(book.bookId)
            val existingStableIds = currentStableChapterIds(context, book.bookId)
            val identities = if (
                previousIdentities.isEmpty() &&
                existingStableIds.size == chapters.size
            ) {
                val orderedIds = chapters.sortedBy { it.index }.map { chapter ->
                    existingStableIds[chapter.index] ?: UUID.randomUUID().toString()
                }
                val iterator = orderedIds.iterator()
                ChapterIdentityPlanner.plan(
                    bookId = book.bookId,
                    previous = previousIdentities,
                    chapters = chapters,
                    newId = { iterator.next() },
                )
            } else {
                ChapterIdentityPlanner.plan(book.bookId, previousIdentities, chapters)
            }
            states.replaceIdentities(book.bookId, identities)
            var passageCount = 0
            val passageMs = measureTimeMillis {
                passageCount = passageStore.indexBook(book.bookId, chapters, identities)
            }
            var vectorCount = 0
            val vectorMs = measureTimeMillis {
                vectorCount = KnowledgeVectorIndexer(vectorStore, embedding, settings)
                    .indexBook(book.bookId, chapters, identities)
            }
            Log.i(
                TAG,
                "INDEX book=${book.label} tier=${book.tier} passagesAdded=$passageCount " +
                    "vectorsAdded=$vectorCount passageMs=$passageMs vectorMs=$vectorMs model=$modelKey",
            )
            val snapshot = knowledgeRead.snapshot(
                KnowledgeAccessScope(
                    bookId = book.bookId,
                    maxVisibleChapterIndex = chapters.maxOf { it.index },
                ),
            )
            snapshotsByBook[book.label] = snapshot
            Log.i(
                TAG,
                "SNAPSHOT book=${book.label} entities=${snapshot.entities.size} " +
                    "aliases=${snapshot.aliases.size} facts=${snapshot.facts.size} events=${snapshot.events.size}",
            )
        }

        val results = ArrayList<CaseResult>()
        KnowledgeRetrievalGoldenSet.queries.forEach { query ->
            val book = KnowledgeRetrievalGoldenSet.books.first { it.label == query.bookLabel }
            val chapters = chaptersByBook.getValue(book.label)
            val maxChapter = chapters.maxOf { it.index }
            val visibleThrough = query.visibleThrough ?: maxChapter
            val gold = KnowledgeGoldSpanResolver.resolve(query, chapters)
            val expandedQuery = KnowledgeQueryAliasExpander.expand(
                snapshotsByBook.getValue(book.label),
                query.query,
            )
            val ftsCandidates = passageStore.search(
                bookId = book.bookId,
                query = query.query,
                maxVisibleChapterIndex = visibleThrough,
                limit = retrievalProfile.ftsCandidateDepth(resultLimit),
            )
            val ftsAliasCandidates = if (expandedQuery.expanded) {
                passageStore.search(
                    bookId = book.bookId,
                    query = expandedQuery.text,
                    maxVisibleChapterIndex = visibleThrough,
                    limit = retrievalProfile.ftsCandidateDepth(resultLimit),
                )
            } else {
                ftsCandidates
            }
            val denseSymmetric = denseHits(
                bookId = book.bookId,
                queryVector = embedding.embed(query.query),
                dimensions = model.dimensions,
                modelKey = modelKey,
                visibleThrough = visibleThrough,
                resultLimit = resultLimit,
                profile = retrievalProfile,
                passageStore = passageStore,
                vectorStore = vectorStore,
            )
            val denseAsymmetric = denseHits(
                bookId = book.bookId,
                queryVector = embedding.embedQuery(query.query),
                dimensions = model.dimensions,
                modelKey = modelKey,
                visibleThrough = visibleThrough,
                resultLimit = resultLimit,
                profile = retrievalProfile,
                passageStore = passageStore,
                vectorStore = vectorStore,
            )
            val methods = linkedMapOf(
                Method.FTS to ftsCandidates.take(resultLimit),
                Method.FTS_ALIAS to ftsAliasCandidates.take(resultLimit),
                Method.DENSE_SYMMETRIC to denseSymmetric.take(resultLimit),
                Method.DENSE_ASYMMETRIC to denseAsymmetric.take(resultLimit),
                Method.RRF_SYMMETRIC to KnowledgeRankFusion.fuse(
                    ftsCandidates,
                    denseSymmetric,
                    limit = resultLimit,
                ),
                Method.RRF_ASYMMETRIC to KnowledgeRankFusion.fuse(
                    ftsCandidates,
                    denseAsymmetric,
                    limit = resultLimit,
                ),
                Method.CONSERVATIVE_ASYMMETRIC to KnowledgeRankFusion.fuseConservative(
                    ftsCandidates,
                    denseAsymmetric,
                    limit = resultLimit,
                    frozenFts = retrievalProfile.frozenFts,
                    denseSupplementSlots = retrievalProfile.denseSupplementSlots,
                ),
                Method.CONSERVATIVE_ALIAS_ASYMMETRIC to KnowledgeRankFusion.fuseConservative(
                    ftsAliasCandidates,
                    denseAsymmetric,
                    limit = resultLimit,
                    frozenFts = retrievalProfile.frozenFts,
                    denseSupplementSlots = retrievalProfile.denseSupplementSlots,
                ),
            )
            val result = if (query.expectedChapter != null) {
                val chapterRanks = methods.mapValues { (_, hits) ->
                    rankOfChapter(hits, query.expectedChapter)
                }
                val spanRanks = methods.mapValues { (_, hits) ->
                    KnowledgeGoldSpanResolver.rankOfSpan(hits, gold)
                }
                val spanCoverage = methods.mapValues { (_, hits) ->
                    KnowledgeGoldSpanResolver.bestSpanCoverage(hits, gold)
                }
                val oracleFtsDense = gold.hasUsableSpan &&
                    (
                        KnowledgeGoldSpanResolver.rankOfSpan(ftsAliasCandidates, gold) > 0 ||
                            KnowledgeGoldSpanResolver.rankOfSpan(denseAsymmetric, gold) > 0
                        )
                CaseResult(
                    query = query,
                    tier = book.tier,
                    gold = gold,
                    chapterRanks = chapterRanks,
                    spanRanks = spanRanks,
                    spanCoverage = spanCoverage,
                    oracleFtsDense = oracleFtsDense,
                )
            } else {
                val maxReturned = methods.mapValues { (_, hits) ->
                    hits.maxOfOrNull { it.chapterIndex } ?: -1
                }
                CaseResult(
                    query = query,
                    tier = book.tier,
                    gold = gold,
                    maxReturnedChapters = maxReturned,
                )
            }
            results += result
            Log.i(
                TAG,
                "QUERY id=${query.id} book=${book.label} kind=${query.kind} " +
                    "gold=${gold.status} chapter=${gold.chapterIndex} span=${gold.start}..${gold.end} " +
                    "chapterHits=${gold.occurrencesInChapter} bookChapters=${gold.matchingChaptersInBook} " +
                    "manualReview=${gold.needsManualReview} " +
                    "aliasExpanded=${expandedQuery.expanded} aliasEntities=${expandedQuery.matchedEntityIds.size} " +
                    "contexts=${gold.contexts.take(6).joinToString(" || ")} " +
                    "chapterRanks=${result.chapterRanks} spanRanks=${result.spanRanks} " +
                    "coverage=${result.spanCoverage} oracleFtsDense=${result.oracleFtsDense} " +
                    "maxReturned=${result.maxReturnedChapters}",
            )
        }

        logSummary("ALL", results)
        GoldenBookTier.entries.forEach { tier ->
            logSummary(tier.name, results.filter { it.tier == tier })
        }
        GoldenQueryKind.entries.forEach { kind ->
            logSummary(kind.name, results.filter { it.query.kind == kind })
        }

        assertEquals(KnowledgeRetrievalGoldenSet.queries.size, results.size)
        assertEquals(
            KnowledgeRetrievalGoldenSet.queries.count { it.expectedChapter != null },
            results.count { it.query.expectedChapter != null },
        )
        assertEquals(
            KnowledgeRetrievalGoldenSet.queries.count { it.kind == GoldenQueryKind.SPOILER },
            results.count { it.query.kind == GoldenQueryKind.SPOILER },
        )
        assertTrue(
            results.filter { it.query.expectedChapter != null }
                .all {
                    it.chapterRanks.size == Method.entries.size &&
                        it.spanRanks.size == Method.entries.size
                },
        )
        assertTrue(
            results.filter { it.query.kind == GoldenQueryKind.SPOILER }.all { result ->
                result.maxReturnedChapters.values.all { it <= (result.query.visibleThrough ?: -1) }
            },
        )
        embedding.release()
    }

    private suspend fun denseHits(
        bookId: String,
        queryVector: FloatArray,
        dimensions: Int,
        modelKey: String,
        visibleThrough: Int,
        resultLimit: Int,
        profile: com.booknext.app.data.repository.KnowledgeRetrievalProfile,
        passageStore: KnowledgePassageStore,
        vectorStore: KnowledgeVectorStore,
    ): List<KnowledgePassageStoredHit> = vectorStore.search(
        bookId = bookId,
        modelId = modelKey,
        dimensions = dimensions,
        query = queryVector,
        maxVisibleChapterIndex = visibleThrough,
        limit = profile.denseResultLimit(resultLimit),
        candidateDepth = profile.denseCandidateDepth(resultLimit),
    ).mapNotNull { hit ->
        passageStore.findById(bookId, hit.passageId)
            ?.copy(score = 1.0 - hit.distance)
    }

    private fun currentStableChapterIds(
        context: android.content.Context,
        bookId: String,
    ): Map<Int, String> {
        val file = context.filesDir.resolve("knowledge_search.db")
        if (!file.isFile) return emptyMap()
        return runCatching {
            BundledSQLiteDriver().open(file.absolutePath).use { db ->
                db.prepare(
                    "SELECT chapterIndex,MIN(stableChapterId) FROM knowledge_passages " +
                        "WHERE bookId=? GROUP BY chapterIndex",
                ).use { statement ->
                    statement.bindText(1, bookId)
                    buildMap {
                        while (statement.step()) {
                            put(statement.getInt(0), statement.getText(1))
                        }
                    }
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun rankOfChapter(hits: List<KnowledgePassageStoredHit>, expectedChapter: Int): Int {
        val index = hits.indexOfFirst { it.chapterIndex == expectedChapter }
        return if (index >= 0) index + 1 else 0
    }

    private fun logSummary(scope: String, results: List<CaseResult>) {
        val ranking = results.filter { it.query.expectedChapter != null }
        Method.entries.forEach { method ->
            val chapterRanks = ranking.map { it.chapterRanks.getValue(method) }
            Log.i(
                TAG,
                "SUMMARY scope=$scope method=$method mode=chapter " +
                    metrics(chapterRanks, KnowledgeRetrievalProfiles.PRODUCTION.resultLimit),
            )
        }
        val passageRanking = ranking.filter { it.gold.hasUsableSpan }
        Method.entries.forEach { method ->
            val ranks = passageRanking.map { it.spanRanks.getValue(method) }
            val coverage = passageRanking.map { it.spanCoverage.getValue(method) }
            Log.i(
                TAG,
                "SUMMARY scope=$scope method=$method mode=passageGold " +
                    "${metrics(ranks, KnowledgeRetrievalProfiles.PRODUCTION.resultLimit)} " +
                    "spanCoverage=${coverage.averageOrZero()}",
            )
        }
        val oracle = ranking.filter { it.gold.hasUsableSpan }
        Log.i(
            TAG,
            "SUMMARY scope=$scope oracle=FTS_OR_DENSE_ASYMMETRIC " +
                "hit=${oracle.count { it.oracleFtsDense }}/${oracle.size}",
        )
        Log.i(
            TAG,
            "SUMMARY scope=$scope goldResolution " +
                "notApplicable=${results.count { it.gold.status == GoldSpanStatus.NOT_APPLICABLE }} " +
                "missing=${results.count { it.gold.status == GoldSpanStatus.MISSING }} " +
                "ambiguousChapter=${results.count { it.gold.status == GoldSpanStatus.AMBIGUOUS_CHAPTER }} " +
                "manualReview=${ranking.count { it.gold.needsManualReview }}",
        )
        val spoilers = results.filter { it.query.kind == GoldenQueryKind.SPOILER }
        Method.entries.forEach { method ->
            val safe = spoilers.count { result ->
                val max = result.maxReturnedChapters[method] ?: -1
                max <= (result.query.visibleThrough ?: -1)
            }
            Log.i(TAG, "SUMMARY scope=$scope method=$method spoilerSafe=$safe/${spoilers.size}")
        }
    }

    private fun metrics(ranks: List<Int>, k: Int): String {
        val result = RetrievalMetrics.summarize(ranks, k)
        return "n=${result.count} " +
            "hit@1=${result.hitAt1} " +
            "hit@5=${result.hitAt5} " +
            "hit@$k=${result.hitAtK} " +
            "MRR=${result.mrr} " +
            "nDCG@$k=${result.ndcgAtK} " +
            "hit@${k}_CI=${result.hitAtKConfidence.low}..${result.hitAtKConfidence.high} " +
            "MRR_CI=${result.mrrConfidence.low}..${result.mrrConfidence.high}"
    }

    private fun List<Double>.averageOrZero(): Double =
        if (isEmpty()) 0.0 else average()

    private enum class Method {
        FTS,
        FTS_ALIAS,
        DENSE_SYMMETRIC,
        DENSE_ASYMMETRIC,
        RRF_SYMMETRIC,
        RRF_ASYMMETRIC,
        CONSERVATIVE_ASYMMETRIC,
        CONSERVATIVE_ALIAS_ASYMMETRIC,
    }

    private data class CaseResult(
        val query: GoldenQuery,
        val tier: GoldenBookTier,
        val gold: GoldSpanResolution,
        val chapterRanks: Map<Method, Int> = emptyMap(),
        val spanRanks: Map<Method, Int> = emptyMap(),
        val spanCoverage: Map<Method, Double> = emptyMap(),
        val oracleFtsDense: Boolean = false,
        val maxReturnedChapters: Map<Method, Int> = emptyMap(),
    )

    private companion object {
        const val TAG = "BookNextSixBookBenchmark"
    }
}
