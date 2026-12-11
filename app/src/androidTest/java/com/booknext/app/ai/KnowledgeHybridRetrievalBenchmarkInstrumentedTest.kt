package com.booknext.app.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.booknext.app.data.repository.KnowledgePassageSearchService
import com.booknext.app.data.repository.KnowledgePassageStore
import com.booknext.app.data.repository.KnowledgeVectorStore
import dagger.hilt.android.EntryPointAccessors
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KnowledgeHybridRetrievalBenchmarkInstrumentedTest {
    @Test
    fun comparesFtsDenseAndRrfOnIndexedXumaoBook() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val modelStore = VectorModelStore(context)
        val settings = VectorSettings(context)
        val requestedModel = InstrumentationRegistry.getArguments().getString("vectorModel")
        val model = VectorModels.byId(requestedModel ?: settings.modelId.value)
            ?: VectorModels.BGE_SMALL_ZH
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
        val loaded = runCatching { entry.content().load(BOOK_ID) }.getOrNull()
        assumeTrue("Xumao production knowledge index is not available", loaded != null)
        val chapters = requireNotNull(loaded)
        val identities = ChapterIdentityPlanner.plan(
            BOOK_ID,
            entry.buildStates().identitiesFor(BOOK_ID),
            chapters,
        )
        passageStore.indexBook(BOOK_ID, chapters, identities)
        val indexer = KnowledgeVectorIndexer(vectorStore, embedding, settings)
        indexer.indexBook(BOOK_ID, chapters, identities)
        val chapterByIndex = chapters.associateBy { it.index }
        val search = KnowledgePassageSearchService(
            store = passageStore,
            contentLoader = entry.content(),
            vectorStore = vectorStore,
            embedding = embedding,
            vectorSettings = settings,
        )

        val keyword = benchmark(
            label = "keyword",
            cases = KEYWORD_QUERIES,
            search = search,
            passageStore = passageStore,
            vectorStore = vectorStore,
            embedding = embedding,
            model = model,
            modelKey = modelKey,
            chapters = chapters,
            chapterByIndex = chapterByIndex,
        )
        val paraphrase = benchmark(
            label = "paraphrase",
            cases = PARAPHRASE_QUERIES,
            search = search,
            passageStore = passageStore,
            vectorStore = vectorStore,
            embedding = embedding,
            model = model,
            modelKey = modelKey,
            chapters = chapters,
            chapterByIndex = chapterByIndex,
        )
        assertTrue("FTS did not return any keyword hit", keyword.fts.hitAt10 > 0.0)
        assertTrue("Dense did not return any keyword hit", keyword.dense.hitAt10 > 0.0)
        assertTrue("RRF did not return any keyword hit", keyword.rrf.hitAt10 > 0.0)
        assertTrue("FTS did not return any paraphrase hit", paraphrase.fts.hitAt10 > 0.0)
        assertTrue("Dense did not return any paraphrase hit", paraphrase.dense.hitAt10 > 0.0)
        assertTrue("RRF did not return any paraphrase hit", paraphrase.rrf.hitAt10 > 0.0)
        embedding.release()
    }

    private suspend fun benchmark(
        label: String,
        cases: List<QueryCase>,
        search: KnowledgePassageSearchService,
        passageStore: KnowledgePassageStore,
        vectorStore: KnowledgeVectorStore,
        embedding: LocalVectorEmbeddingService,
        model: VectorModelOption,
        modelKey: String,
        chapters: List<BookChapter>,
        chapterByIndex: Map<Int, BookChapter>,
    ): BenchmarkResult {
        val ftsRanks = ArrayList<Int>()
        val denseRanks = ArrayList<Int>()
        val rrfRanks = ArrayList<Int>()
        val ftsLatencies = ArrayList<Long>()
        val denseLatencies = ArrayList<Long>()
        val rrfLatencies = ArrayList<Long>()
        cases.forEach { case ->
            val fts = measureTimeMillis {
                val hits = passageStore.search(BOOK_ID, case.query, chapters.lastIndex, limit = 10)
                ftsRanks += rank(
                    hits.map { Location(it.chapterIndex, it.charStart, it.charEnd) },
                    chapterByIndex,
                    case,
                )
            }
            ftsLatencies += fts

            val dense = measureTimeMillis {
                val queryVector = embedding.embedQuery(case.query)
                val vectorHits = vectorStore.search(
                    bookId = BOOK_ID,
                    modelId = modelKey,
                    dimensions = model.dimensions,
                    query = queryVector,
                    maxVisibleChapterIndex = chapters.lastIndex,
                    limit = 10,
                    candidateDepth = 40,
                )
                val hits = vectorHits.mapNotNull { hit ->
                    passageStore.findById(BOOK_ID, hit.passageId)
                }
                denseRanks += rank(
                    hits.map { Location(it.chapterIndex, it.charStart, it.charEnd) },
                    chapterByIndex,
                    case,
                )
            }
            denseLatencies += dense

            val rrf = measureTimeMillis {
                val result = search.search(
                    bookId = BOOK_ID,
                    query = case.query,
                    maxVisibleChapterIndex = chapters.lastIndex,
                    limit = 10,
                    chapters = chapters,
                )
                rrfRanks += rank(
                    result.hits.map { Location(it.chapterIndex, it.charStart, it.charEnd) },
                    chapterByIndex,
                    case,
                )
            }
            rrfLatencies += rrf
            Log.i(
                TAG,
                "${model.id} $label query=${case.query} gold=${case.gold} " +
                    "fts=${ftsRanks.last()} dense=${denseRanks.last()} rrf=${rrfRanks.last()} " +
                    "ms=$fts/$dense/$rrf",
            )
        }

        val fts = metrics(ftsRanks, ftsLatencies)
        val dense = metrics(denseRanks, denseLatencies)
        val rrf = metrics(rrfRanks, rrfLatencies)
        Log.i(TAG, "${model.id} $label FTS $fts")
        Log.i(TAG, "${model.id} $label Dense $dense")
        Log.i(TAG, "${model.id} $label RRF $rrf")
        return BenchmarkResult(fts = fts, dense = dense, rrf = rrf)
    }

    private fun rank(
        hits: List<Location>,
        chapters: Map<Int, BookChapter>,
        case: QueryCase,
    ): Int {
        case.expectedChapter?.let { expected ->
            val chapterRank = hits.indexOfFirst { it.chapterIndex == expected }
            return if (chapterRank >= 0) chapterRank + 1 else 0
        }
        val index = hits.indexOfFirst { hit ->
            val text = chapters[hit.chapterIndex]?.text ?: return@indexOfFirst false
            if (hit.start < 0 || hit.end > text.length || hit.end <= hit.start) {
                return@indexOfFirst false
            }
            case.gold in text.substring(hit.start, hit.end)
        }
        return if (index >= 0) index + 1 else 0
    }

    private fun metrics(ranks: List<Int>, latencies: List<Long>): Metrics {
        val n = ranks.size.toDouble()
        val sorted = latencies.sorted()
        return Metrics(
            hitAt1 = ranks.count { it == 1 } / n,
            hitAt5 = ranks.count { it in 1..5 } / n,
            hitAt10 = ranks.count { it in 1..10 } / n,
            mrr = ranks.sumOf { if (it > 0) 1.0 / it else 0.0 } / n,
            p50Ms = sorted[sorted.size / 2],
            p95Ms = sorted[((sorted.size * 0.95).toInt() - 1).coerceAtLeast(0)],
            avgMs = latencies.average(),
        )
    }

    private data class QueryCase(
        val query: String,
        val gold: String,
        val expectedChapter: Int? = null,
    )
    private data class Location(val chapterIndex: Int, val start: Int, val end: Int)
    private data class BenchmarkResult(val fts: Metrics, val dense: Metrics, val rrf: Metrics)
    private data class Metrics(
        val hitAt1: Double,
        val hitAt5: Double,
        val hitAt10: Double,
        val mrr: Double,
        val p50Ms: Long,
        val p95Ms: Long,
        val avgMs: Double,
    ) {
        override fun toString(): String = buildString {
            append("hit@1=${"%.4f".format(hitAt1)} ")
            append("hit@5=${"%.4f".format(hitAt5)} ")
            append("hit@10=${"%.4f".format(hitAt10)} ")
            append("MRR=${"%.4f".format(mrr)} ")
            append("p50=${p50Ms}ms p95=${p95Ms}ms avg=${"%.2f".format(avgMs)}ms")
        }
    }

    private companion object {
        const val TAG = "BookNextVectorBenchmark"
        const val BOOK_ID = "local_2442b7329a54b4ae"
        val KEYWORD_QUERIES = listOf(
            QueryCase("郑百如是什么身份", "郑百如"),
            QueryCase("颜少春初访许茂家", "颜少春"),
            QueryCase("四姑娘和许茂的关系", "四姑娘"),
            QueryCase("许秀云和金东水", "金东水"),
            QueryCase("雾茫茫一章发生了什么", "雾茫茫"),
            QueryCase("未圆的月亮一章内容", "未圆的月亮"),
            QueryCase("合作化工作组进村", "工作组"),
            QueryCase("许茂为什么不同意女儿的婚事", "女儿"),
            QueryCase("郑百如与许茂发生冲突", "郑百如"),
            QueryCase("颜少春调查农村情况", "颜少春"),
            QueryCase("不眠之夜发生了什么", "不眠之夜"),
            QueryCase("许茂家的几个女儿", "女儿"),
        )
        val PARAPHRASE_QUERIES = listOf(
            QueryCase("村里人为什么说她暂时不会搬离本地？", "许四姑娘决定不走了", 6),
            QueryCase("有人透露前夫在外乡已经另找了对象", "已在二十里外的严家坝“对上了一个象”", 6),
            QueryCase("老人过生日时，外乡男方准备上门谈亲事", "就要来赶礼，商量结婚的事", 6),
            QueryCase("干部在会上强调要把干活和百姓生计放在重要位置", "我们不应该努力把生产搞上去", 9),
            QueryCase("年轻人从一位女干部的话里受到鼓舞", "似乎从颜少春的身上看到了这样的希望", 9),
            QueryCase("妹妹想借前姐夫的关系给自己谋升学机会", "如果，四姐真能和他复婚的话", 9),
            QueryCase("她拿一本小说当借口离开尴尬饭局", "我借到一本《青春之歌》，你拿去看吧", 9),
            QueryCase("她态度坚决，不想搬到别处生活", "我实实的不走，我真不愿意离开这葫芦坝", 12),
            QueryCase("妹妹把远方亲人寄来的衣料和消息交给姐姐", "这是八姐寄回来的皮子，要你给爹缝起来", 12),
            QueryCase("前夫托人认错想重新在一起，她拒绝并要求保密", "他说他对不起你，过去的事，全是他错了", 12),
            QueryCase("父亲阻止孩子立刻给夜里来访的人开门", "老金却一把抓住儿子的手膀", 15),
            QueryCase("客人留下包裹，并转告上级干部快进村了", "四姨娘说的，县委的工作组就要到葫芦坝来了", 15),
        )
    }
}
