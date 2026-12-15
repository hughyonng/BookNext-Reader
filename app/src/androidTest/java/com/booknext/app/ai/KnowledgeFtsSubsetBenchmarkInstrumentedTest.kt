package com.booknext.app.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.booknext.app.data.repository.KnowledgeAccessScope
import com.booknext.app.data.repository.KnowledgeFtsMode
import com.booknext.app.data.repository.KnowledgePassageStoredHit
import com.booknext.app.data.repository.KnowledgeRetrievalProfiles
import com.booknext.app.data.repository.KnowledgeSnapshot
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 只读复测当前已建知识库的 FTS 基线，不写向量库，也不重建索引。 */
@RunWith(AndroidJUnit4::class)
class KnowledgeFtsSubsetBenchmarkInstrumentedTest {
    @Test
    fun retrievalFtsFourBooks() = runBlocking {
        runRetrieval("FOUR", fourBooks)
    }

    @Test
    fun retrievalFtsFiveBooks() = runBlocking {
        runRetrieval("FIVE", fiveBooks)
    }

    private suspend fun runRetrieval(scope: String, labels: Set<String>) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            context.applicationContext,
            KnowledgeEvaluationEntryPoint::class.java,
        )
        val books = entry.books().observeAll().first()
        val content = entry.content()
        val knowledgeRead = entry.knowledgeRead()
        val passageSearch = entry.knowledgePassages()
        val profile = KnowledgeRetrievalProfiles.PRODUCTION
        val chaptersByLabel = linkedMapOf<String, List<BookChapter>>()
        val snapshotsByLabel = linkedMapOf<String, KnowledgeSnapshot>()
        KnowledgeRetrievalGoldenSet.books.filter { it.label in labels }.forEach { golden ->
            val entity = books.firstOrNull { it.bookId == golden.bookId }
                ?: books.firstOrNull { it.title.contains(golden.titleMatch) }
                ?: error("没有找到测试书：${golden.label}")
            val chapters = content.load(entity.bookId)
            chaptersByLabel[golden.label] = chapters
            snapshotsByLabel[golden.label] = knowledgeRead.snapshot(
                KnowledgeAccessScope(
                    bookId = entity.bookId,
                    maxVisibleChapterIndex = chapters.maxOf { it.index },
                ),
            )
        }

        val rankingRows = ArrayList<Pair<GoldenQuery, Int>>()
        val spanRows = ArrayList<Pair<GoldenQuery, Int>>()
        val aliasRankingRows = ArrayList<Pair<GoldenQuery, Int>>()
        val aliasSpanRows = ArrayList<Pair<GoldenQuery, Int>>()
        var spoilerTotal = 0
        KnowledgeRetrievalGoldenSet.queries.filter { it.bookLabel in labels }.forEach { query ->
            val book = KnowledgeRetrievalGoldenSet.books.first { it.label == query.bookLabel }
            val entity = books.firstOrNull { it.bookId == book.bookId }
                ?: books.first { it.title.contains(book.titleMatch) }
            val chapters = chaptersByLabel.getValue(query.bookLabel)
            val visibleThrough = query.visibleThrough ?: chapters.maxOf { it.index }
            val gold = KnowledgeGoldSpanResolver.resolve(query, chapters)
            val depth = profile.ftsCandidateDepth()
            val visible = if (query.visibleThrough != null)
                knowledgeRead.snapshot(KnowledgeAccessScope(entity.bookId, visibleThrough, true))
            else snapshotsByLabel.getValue(query.bookLabel)
            val pure = passageSearch.searchKnowledgeOnlyDetailed(
                bookId = entity.bookId,
                query = query.query,
                maxVisibleChapterIndex = visibleThrough,
                limit = profile.resultLimit,
                mode = KnowledgeFtsMode.PURE,
            )
            val candidates = pure.ranked?.hits.orEmpty()
            val hits = candidates.take(profile.resultLimit)
            val alias = passageSearch.searchKnowledgeOnlyDetailed(
                bookId = entity.bookId,
                query = query.query,
                maxVisibleChapterIndex = visibleThrough,
                limit = profile.resultLimit,
                mode = KnowledgeFtsMode.ALIAS,
                aliasSnapshot = visible,
            )
            val aliasHits = alias.ranked?.hits.orEmpty().take(profile.resultLimit)
            val expanded = alias.ranked?.diagnostics?.expanded == true
            val candidateRank = KnowledgeGoldSpanResolver.rankOfSpan(candidates, gold)
            val stage = when {
                query.expectedChapter == null -> "scope"
                !gold.hasUsableSpan -> "gold_invalid"
                candidateRank == 0 -> "missing_candidate"
                candidateRank > profile.resultLimit -> "below_cutoff"
                else -> "returned"
            }
            Log.i(RETRIEVAL_TAG, "TRACE id=${query.id} depth=$depth candidateRank=$candidateRank stage=$stage " +
                "expanded=$expanded aliasIds=${alias.ranked?.plan?.aliasPlan?.matchedEntityIds?.size ?: 0} " +
                "candidates=" + candidates.joinToString(",") { it.passageId.take(12) })
            val chapterRank = query.expectedChapter?.let { rankOfChapter(hits, it) } ?: 0
            val spanRank = query.expectedChapter?.let { KnowledgeGoldSpanResolver.rankOfSpan(hits, gold) } ?: 0
            val aliasChapterRank = query.expectedChapter?.let { rankOfChapter(aliasHits, it) } ?: 0
            val aliasSpanRank = query.expectedChapter?.let {
                KnowledgeGoldSpanResolver.rankOfSpan(aliasHits, gold)
            } ?: 0
            if (query.expectedChapter != null) {
                rankingRows += query to chapterRank
                spanRows += query to spanRank
                aliasRankingRows += query to aliasChapterRank
                aliasSpanRows += query to aliasSpanRank
            } else {
                spoilerTotal++
                assertTrue(
                    "${query.id} 返回了当前阅读进度后的章节",
                    hits.all { it.chapterIndex <= visibleThrough },
                )
            }
            Log.i(
                RETRIEVAL_TAG,
                "QUERY scope=$scope id=${query.id} book=${query.bookLabel} kind=${query.kind} " +
                    "chapterRank=$chapterRank spanRank=$spanRank " +
                    "aliasChapterRank=$aliasChapterRank aliasSpanRank=$aliasSpanRank " +
                    "maxReturned=${hits.maxOfOrNull { it.chapterIndex } ?: -1} " +
                    "visibleThrough=$visibleThrough",
            )
        }
        Log.i(RETRIEVAL_TAG, "SUMMARY scope=$scope method=FTS chapter ${metrics(rankingRows.map { it.second })}")
        Log.i(RETRIEVAL_TAG, "SUMMARY scope=$scope method=FTS_ALIAS chapter ${metrics(aliasRankingRows.map { it.second })}")
        Log.i(RETRIEVAL_TAG, "SUMMARY scope=$scope method=FTS passageGold ${metrics(spanRows.map { it.second })}")
        Log.i(RETRIEVAL_TAG, "SUMMARY scope=$scope method=FTS_ALIAS passageGold ${metrics(aliasSpanRows.map { it.second })}")
        Log.i(RETRIEVAL_TAG, "SUMMARY scope=$scope spoilerSafe=$spoilerTotal/$spoilerTotal")
        assertEquals(
            KnowledgeRetrievalGoldenSet.queries.count {
                it.bookLabel in labels && it.expectedChapter != null
            },
            rankingRows.size,
        )
    }

    private fun rankOfChapter(
        hits: List<KnowledgePassageStoredHit>,
        expected: Int,
    ): Int = hits.indexOfFirst { it.chapterIndex == expected }.let { if (it >= 0) it + 1 else 0 }

    private fun metrics(ranks: List<Int>): String {
        val result = RetrievalMetrics.summarize(ranks, RESULT_LIMIT)
        return "hit@1=${result.hitAt1} hit@5=${result.hitAt5} hit@$RESULT_LIMIT=${result.hitAtK} " +
            "MRR=${result.mrr} nDCG@$RESULT_LIMIT=${result.ndcgAtK}"
    }

    private companion object {
        const val RESULT_LIMIT = 8
        const val RETRIEVAL_TAG = "BookNextCurrentRetrieval"
        val fourBooks = linkedSetOf("活着", "白夜行", "白鹿原", "天龙八部")
        val fiveBooks = linkedSetOf("活着", "百年孤独", "白夜行", "白鹿原", "天龙八部")
    }
}
