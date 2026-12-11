package com.booknext.app.ai

import android.util.Log
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.booknext.app.data.repository.KnowledgePassageStore
import com.booknext.app.data.repository.KnowledgePassageStoredHit
import com.booknext.app.data.repository.KnowledgeRankFusion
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
 * P2 六书检索 A/B：纯 FTS、纯 Dense、当前 RRF、FTS 前排冻结的保守融合。
 *
 * 排名题按正确章节计分；防剧透题检查返回章节是否越过可见边界。
 */
@RunWith(AndroidJUnit4::class)
class KnowledgeSixBookRetrievalBenchmarkInstrumentedTest {
    @Test
    fun comparesRetrievalStrategiesAcrossSixGoldenBooks() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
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
        val chaptersByBook = HashMap<String, List<BookChapter>>()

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
        }

        val results = ArrayList<CaseResult>()
        KnowledgeRetrievalGoldenSet.queries.forEach { query ->
            val book = KnowledgeRetrievalGoldenSet.books.first { it.label == query.bookLabel }
            val chapters = chaptersByBook.getValue(book.label)
            val maxChapter = chapters.maxOf { it.index }
            val visibleThrough = query.visibleThrough ?: maxChapter
            val ftsCandidates = passageStore.search(
                bookId = book.bookId,
                query = query.query,
                maxVisibleChapterIndex = visibleThrough,
                limit = 20,
            )
            val queryVector = embedding.embed(query.query)
            val denseCandidates = vectorStore.search(
                bookId = book.bookId,
                modelId = modelKey,
                dimensions = model.dimensions,
                query = queryVector,
                maxVisibleChapterIndex = visibleThrough,
                limit = 20,
                candidateDepth = 80,
            ).mapNotNull { hit ->
                passageStore.findById(book.bookId, hit.passageId)
                    ?.copy(score = 1.0 - hit.distance)
            }
            val rrf = KnowledgeRankFusion.fuse(ftsCandidates, denseCandidates, limit = 10)
            val conservative = KnowledgeRankFusion.fuseConservative(
                fts = ftsCandidates,
                dense = denseCandidates,
                limit = 10,
                denseSupplementSlots = 2,
            )
            val methods = linkedMapOf(
                Method.FTS to ftsCandidates.take(10),
                Method.DENSE to denseCandidates.take(10),
                Method.RRF to rrf,
                Method.CONSERVATIVE_0 to KnowledgeRankFusion.fuseConservative(
                    fts = ftsCandidates,
                    dense = denseCandidates,
                    limit = 10,
                    denseSupplementSlots = 0,
                ),
                Method.CONSERVATIVE_1 to KnowledgeRankFusion.fuseConservative(
                    fts = ftsCandidates,
                    dense = denseCandidates,
                    limit = 10,
                    denseSupplementSlots = 1,
                ),
                Method.CONSERVATIVE_2 to conservative,
                Method.CONSERVATIVE_3 to KnowledgeRankFusion.fuseConservative(
                    fts = ftsCandidates,
                    dense = denseCandidates,
                    limit = 10,
                    denseSupplementSlots = 3,
                ),
            )
            val result = if (query.expectedChapter != null) {
                val ranks = methods.mapValues { (_, hits) -> rankOfChapter(hits, query.expectedChapter) }
                CaseResult(query = query, tier = book.tier, ranks = ranks)
            } else {
                val maxReturned = methods.mapValues { (_, hits) ->
                    hits.maxOfOrNull { it.chapterIndex } ?: -1
                }
                CaseResult(query = query, tier = book.tier, maxReturnedChapters = maxReturned)
            }
            results += result
            Log.i(
                TAG,
                "QUERY id=${query.id} book=${book.label} kind=${query.kind} " +
                    "ranks=${result.ranks} maxReturned=${result.maxReturnedChapters}",
            )
        }

        logSummary("ALL", results)
        GoldenBookTier.entries.forEach { tier ->
            logSummary(tier.name, results.filter { it.tier == tier })
        }
        GoldenQueryKind.entries.forEach { kind ->
            logSummary(kind.name, results.filter { it.query.kind == kind })
        }

        assertEquals(36, results.size)
        assertEquals(30, results.count { it.query.expectedChapter != null })
        assertEquals(6, results.count { it.query.kind == GoldenQueryKind.SPOILER })
        assertTrue(results.filter { it.query.expectedChapter != null }.all { it.ranks.size == 7 })
        assertTrue(
            results.filter { it.query.kind == GoldenQueryKind.SPOILER }.all { result ->
                result.maxReturnedChapters.values.all { it <= (result.query.visibleThrough ?: -1) }
            },
        )
        embedding.release()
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
            val ranks = ranking.map { it.ranks.getValue(method) }
            Log.i(TAG, "SUMMARY scope=$scope method=$method ${metrics(ranks)}")
        }
        val spoilers = results.filter { it.query.kind == GoldenQueryKind.SPOILER }
        Method.entries.forEach { method ->
            val safe = spoilers.count { result ->
                val max = result.maxReturnedChapters[method] ?: -1
                max <= (result.query.visibleThrough ?: -1)
            }
            Log.i(TAG, "SUMMARY scope=$scope method=$method spoilerSafe=$safe/${spoilers.size}")
        }
    }

    private fun metrics(ranks: List<Int>): String {
        if (ranks.isEmpty()) return "n=0"
        val n = ranks.size.toDouble()
        return "n=${ranks.size} " +
            "hit@1=${ranks.count { it == 1 } / n} " +
            "hit@5=${ranks.count { it in 1..5 } / n} " +
            "hit@10=${ranks.count { it in 1..10 } / n} " +
            "MRR=${ranks.sumOf { if (it > 0) 1.0 / it else 0.0 } / n}"
    }

    private enum class Method {
        FTS,
        DENSE,
        RRF,
        CONSERVATIVE_0,
        CONSERVATIVE_1,
        CONSERVATIVE_2,
        CONSERVATIVE_3,
    }

    private data class CaseResult(
        val query: GoldenQuery,
        val tier: GoldenBookTier,
        val ranks: Map<Method, Int> = emptyMap(),
        val maxReturnedChapters: Map<Method, Int> = emptyMap(),
    )

    private companion object {
        const val TAG = "BookNextSixBookBenchmark"
    }
}
