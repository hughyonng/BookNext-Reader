package com.booknext.app.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.booknext.app.data.repository.KnowledgeAccessScope
import com.booknext.app.data.repository.KnowledgeQueryAliasExpander
import com.booknext.app.data.repository.KnowledgeSearchHit
import com.booknext.app.data.repository.KnowledgeSnapshot
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KnowledgeWholeBookQaEvidenceInstrumentedTest {
    @Test
    fun evaluatesEvidenceSupportForWholeBookQuestions() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            context.applicationContext,
            KnowledgeEvaluationEntryPoint::class.java,
        )
        val books = entry.books().observeAll().first()
        val content = entry.content()
        val knowledgeRead = entry.knowledgeRead()
        val knowledgeSearch = entry.knowledgeSearch()
        val rawPassageSearch = entry.knowledgePassages()
        val goldenBooks = KnowledgeRetrievalGoldenSet.books.associateBy { it.label }
        val chaptersByLabel = HashMap<String, List<BookChapter>>()
        val snapshotsByLabel = HashMap<String, KnowledgeSnapshot>()

        KnowledgeQaGoldenSetV1.cases.map { it.bookLabel }.distinct().forEach { label ->
            val goldenBook = goldenBooks.getValue(label)
            val entity = books.firstOrNull { it.bookId == goldenBook.bookId }
                ?: books.firstOrNull { it.title.contains(goldenBook.titleMatch) }
                ?: error("没有找到测试书：$label")
            assertEquals("$label 的 bookId 已变化", goldenBook.bookId, entity.bookId)
            val chapters = content.load(entity.bookId)
            assertTrue("$label 没有正文", chapters.isNotEmpty())
            chaptersByLabel[label] = chapters
            snapshotsByLabel[label] = knowledgeRead.snapshot(
                KnowledgeAccessScope(
                    bookId = entity.bookId,
                    maxVisibleChapterIndex = chapters.maxOf { it.index },
                ),
            )
            val snapshot = snapshotsByLabel.getValue(label)
            val buildState = entry.buildStates().stateFor(entity.bookId)
            Log.i(
                TAG,
                "SNAPSHOT book=$label chapters=${chapters.size} " +
                    "buildStatus=${buildState?.status ?: "missing"} " +
                    "doneChapters=${buildState?.doneChapters ?: 0}/${buildState?.totalChapters ?: 0} " +
                    "entities=${snapshot.entities.size} aliases=${snapshot.aliases.size} " +
                    "facts=${snapshot.facts.size} events=${snapshot.events.size} " +
                    "blocks=${snapshot.blocks.size} evidence=${snapshot.evidence.size}",
            )
        }

        val anchorProblems = validateAnchors(chaptersByLabel)
        assertTrue(
            "QA 金标与当前正文不一致：\n${anchorProblems.joinToString("\n")}",
            anchorProblems.isEmpty(),
        )

        val aliasExpandedByCase = HashMap<String, Boolean>()
        val results = KnowledgeQaGoldenSetV1.cases.map { case ->
            val book = goldenBooks.getValue(case.bookLabel)
            val chapters = chaptersByLabel.getValue(case.bookLabel)
            val snapshot = snapshotsByLabel.getValue(case.bookLabel)
            val expanded = KnowledgeQueryAliasExpander.expand(snapshot, case.question)
            aliasExpandedByCase[case.id] = expanded.expanded
            val knowledgeHits = knowledgeSearch.search(
                snapshot = snapshot,
                query = case.question,
                limit = RESULT_LIMIT,
            )
            val evidenceFirstHits = knowledgeSearch.searchEvidenceFirst(
                snapshot = snapshot,
                query = case.question,
                limit = RESULT_LIMIT,
            )
            val productionPassage = knowledgeSearch.searchPassages(
                snapshot = snapshot,
                query = case.question,
                limit = RESULT_LIMIT,
                chapters = chapters,
            )
            val aliasPassage = knowledgeSearch.searchPassages(
                snapshot = snapshot,
                query = case.question,
                limit = RESULT_LIMIT,
                chapters = chapters,
                expandAliases = true,
            )
            val queryPlan = KnowledgeContextualQueryPlanner.plan(snapshot, case.question)
            val subqueries = if (case.conditionCount > 1) {
                queryPlan.parts.map { query ->
                    knowledgeSearch.searchPassages(
                        snapshot = snapshot,
                        query = query,
                        limit = RESULT_LIMIT,
                        chapters = chapters,
                    )
                }
            } else {
                emptyList()
            }
            val result = KnowledgeQaEvidenceEvaluator.evaluate(
                KnowledgeQaEvaluationInput(
                    case = case,
                    chapters = chapters,
                    snapshot = snapshot,
                    knowledgeHits = knowledgeHits,
                    aliasPassageResult = aliasPassage,
                    productionPassageResult = productionPassage,
                    subqueryResults = subqueries,
                    evidenceFirstHits = evidenceFirstHits,
                ),
            )
            Log.i(
                TAG,
                "CASE id=${case.id} split=${case.split} category=${case.category} " +
                    "conditions=${result.matchedConditions}/${case.conditionCount} " +
                    "productionEvidence=${result.productionEvidenceMatchedConditions}/${case.conditionCount} " +
                    "decomposedEvidence=${result.subqueryMatchedConditions}/${case.conditionCount} " +
                    "queryParts=${queryPlan.parts.joinToString(" || ")} " +
                    "inheritedSubjects=${queryPlan.inheritedSubjects.joinToString("|")} " +
                    "aliasExpected=${case.aliasTriggerExpected} aliasExpanded=${expanded.expanded} " +
                    "aliasEntities=${expanded.matchedEntityIds.size} " +
                    "knowledgeRank=${result.knowledgeRank} " +
                    "knowledgeSameChapterRank=${result.knowledgeSameChapterRank} " +
                    "knowledgeUniqueRank=${result.knowledgeUniqueRank} " +
                    "knowledgeUpperRank=${result.knowledgeUpperRank} " +
                    "evidenceFirstConditions=" +
                    "${result.evidenceFirstMatchedConditions}/${case.conditionCount} " +
                    "evidenceFirstRank=${result.evidenceFirstRank} " +
                    "evidenceFirstCompleteRank=${result.evidenceFirstCompleteRank} " +
                    "evidenceFirstSameChapterRank=${result.evidenceFirstSameChapterRank} " +
                    "evidenceFirstUniqueRank=${result.evidenceFirstUniqueRank} " +
                    "evidenceFirstUpperRank=${result.evidenceFirstUpperRank} " +
                    "evidenceFirstTop=${result.evidenceFirstTop} " +
                    "withEvidenceFirstConditions=" +
                    "${result.withEvidenceFirstMatchedConditions}/${case.conditionCount} " +
                    "withEvidenceFirstCompleteRank=${result.withEvidenceFirstCompleteRank} " +
                    "aliasPassageRank=${result.aliasPassageRank} " +
                    "productionPassageRank=${result.productionPassageRank} " +
                    "unionRank=${result.unionRank} completeRank=${result.completeRank} " +
                    "knowledgeSources=${result.knowledgeSources} " +
                    "knowledgeTop=${result.knowledgeTop} " +
                    "aliasPassageTop=${result.aliasPassageTop} " +
                    "productionPassageTop=${result.productionPassageTop} " +
                    "productionTrace=${productionPassage.trace.mode}/" +
                    "${productionPassage.trace.elapsedMs}ms/" +
                    "fts=${productionPassage.trace.ftsCandidates}/" +
                    "dense=${productionPassage.trace.denseCandidates}/" +
                    "returned=${productionPassage.trace.returned}/" +
                    "degraded=${productionPassage.trace.degraded} " +
                    "aliasTrace=${aliasPassage.trace.mode}/" +
                    "${aliasPassage.trace.elapsedMs}ms/" +
                    "fts=${aliasPassage.trace.ftsCandidates}/" +
                    "dense=${aliasPassage.trace.denseCandidates}/" +
                    "returned=${aliasPassage.trace.returned}/" +
                    "degraded=${aliasPassage.trace.degraded}",
            )
            result
        }

        assertEquals(KnowledgeQaGoldenSetV1.cases.size, results.size)
        assertEquals(
            "baseline 题数应保持 18",
            18,
            results.count { it.case.split == KnowledgeQaSplit.BASELINE },
        )
        assertEquals(
            "pilot 题数应保持 18",
            18,
            results.count { it.case.split == KnowledgeQaSplit.PILOT },
        )
        assertTrue(
            "所有检索结果必须遵守可见范围",
            results.all { result ->
                val maxVisible = result.case.visibleThrough
                    ?: chaptersByLabel.getValue(result.case.bookLabel).maxOf { it.index }
                result.knowledgeMaxChapter <= maxVisible &&
                    result.evidenceFirstMaxChapter <= maxVisible &&
                    result.aliasPassageMaxChapter <= maxVisible &&
                    result.productionPassageMaxChapter <= maxVisible
            },
        )

        val baselineResults = results.filter { it.case.split == KnowledgeQaSplit.BASELINE }
        val productionHitAtK = baselineResults.count { it.productionPassageRank in 1..RESULT_LIMIT }
        val aliasHitAtK = baselineResults.count { it.aliasPassageRank in 1..RESULT_LIMIT }
        assertTrue(
            "冻结 baseline 上，生产原始问题检索不应低于全局别名扩展：" +
                "production=$productionHitAtK alias=$aliasHitAtK",
            productionHitAtK >= aliasHitAtK,
        )
        val knowledgeTextHitAtK = baselineResults.count { it.knowledgeRank in 1..RESULT_LIMIT }
        val knowledgeUniqueLocatorHitAtK = baselineResults.count {
            it.knowledgeUniqueRank in 1..RESULT_LIMIT
        }
        val knowledgeSameChapterHitAtK = baselineResults.count {
            it.knowledgeSameChapterRank in 1..RESULT_LIMIT
        }
        val evidenceFirstUniqueLocatorHitAtK = baselineResults.count {
            it.evidenceFirstUniqueRank in 1..RESULT_LIMIT
        }
        assertTrue(
            "unique evidence locator 不应少于展示文本 anchor 命中：" +
                "locator=$knowledgeUniqueLocatorHitAtK text=$knowledgeTextHitAtK",
            knowledgeUniqueLocatorHitAtK >= knowledgeTextHitAtK,
        )
        assertTrue(
            "同章诊断命中不应少于 unique evidence locator：" +
                "sameChapter=$knowledgeSameChapterHitAtK locator=$knowledgeUniqueLocatorHitAtK",
            knowledgeSameChapterHitAtK >= knowledgeUniqueLocatorHitAtK,
        )
        Log.i(
            TAG,
            "SUMMARY scope=BASELINE comparison knowledgeUniqueLocator=" +
                "$knowledgeUniqueLocatorHitAtK/${baselineResults.size} " +
                "evidenceFirstUniqueLocator=$evidenceFirstUniqueLocatorHitAtK/${baselineResults.size}",
        )

        logSummary("ALL", results)
        logSummary("BASELINE", baselineResults)
        logSummary("PILOT", results.filter { it.case.split == KnowledgeQaSplit.PILOT })
        KnowledgeQaCategory.entries.forEach { category ->
            logSummary(category.name, results.filter { it.case.category == category })
        }
        KnowledgeQaChapterGroups.build(KnowledgeQaGoldenSetV1.cases).forEach { group ->
            Log.i(
                TAG,
                "CHAPTER_GROUP id=${group.id} cases=${group.caseIds.size} " +
                    "books=${group.bookLabels.sorted()} chapters=${group.chapterIndices.sorted()}",
            )
        }
        val hardNegativeIds = KnowledgeQaGoldenSetV1.cases
            .filter {
                it.split == KnowledgeQaSplit.PILOT &&
                    it.aliasTriggerExpected.not() &&
                    it.question.containsAnyOf("叫", "称呼", "被称为")
            }
            .map { it.id }
        Log.i(TAG, "SUMMARY hardNegatives=${hardNegativeIds.joinToString(",")}")
        assertTrue("pilot 应包含别名门控硬负例", hardNegativeIds.size >= 3)
    }

    private fun validateAnchors(
        chaptersByLabel: Map<String, List<BookChapter>>,
    ): List<String> = buildList {
        KnowledgeQaGoldenSetV1.cases.forEach { case ->
            val chapters = chaptersByLabel[case.bookLabel] ?: return@forEach
            case.conditions.forEach { condition ->
                condition.preSpans.forEach { span ->
                    val chapter = chapters.firstOrNull { it.index == span.chapterIndex }
                    if (chapter == null || span.anchors.none(chapter.text::contains)) {
                        val actual = chapters
                            .filter { chapterItem ->
                                span.anchors.any(chapterItem.text::contains)
                            }
                            .map { it.index }
                        add(
                            "${case.id}/${condition.id} need=${span.chapterIndex} " +
                                "actual=$actual anchors=${span.anchors}",
                        )
                    }
                }
            }
        }
    }

    private fun logSummary(scope: String, results: List<KnowledgeQaCaseResult>) {
        if (results.isEmpty()) {
            Log.i(TAG, "SUMMARY scope=$scope n=0")
            return
        }
        val knowledgeRanks = results.map { it.knowledgeRank }
        val knowledgeSameChapterRanks = results.map { it.knowledgeSameChapterRank }
        val knowledgeUniqueRanks = results.map { it.knowledgeUniqueRank }
        val knowledgeUpperRanks = results.map { it.knowledgeUpperRank }
        val evidenceFirstRanks = results.map { it.evidenceFirstRank }
        val evidenceFirstCompleteRanks = results.map { it.evidenceFirstCompleteRank }
        val evidenceFirstSameChapterRanks = results.map { it.evidenceFirstSameChapterRank }
        val evidenceFirstUniqueRanks = results.map { it.evidenceFirstUniqueRank }
        val evidenceFirstUpperRanks = results.map { it.evidenceFirstUpperRank }
        val withEvidenceFirstCompleteRanks = results.map { it.withEvidenceFirstCompleteRank }
        val aliasPassageRanks = results.map { it.aliasPassageRank }
        val productionPassageRanks = results.map { it.productionPassageRank }
        val productionCompleteRanks = results.map { it.productionCompleteRank }
        val unionRanks = results.map { it.unionRank }
        val completeRanks = results.map { it.completeRank }
        Log.i(TAG, "SUMMARY scope=$scope n=${results.size} knowledge ${metrics(knowledgeRanks)}")
        Log.i(
            TAG,
            "SUMMARY scope=$scope n=${results.size} knowledgeSameChapter " +
                metrics(knowledgeSameChapterRanks),
        )
        Log.i(
            TAG,
            "SUMMARY scope=$scope n=${results.size} knowledgeUniqueLocator " +
                metrics(knowledgeUniqueRanks),
        )
        Log.i(
            TAG,
            "SUMMARY scope=$scope n=${results.size} knowledgeUpperLocator " +
                metrics(knowledgeUpperRanks),
        )
        Log.i(
            TAG,
            "SUMMARY scope=$scope n=${results.size} evidenceFirst " +
                metrics(evidenceFirstRanks),
        )
        Log.i(
            TAG,
            "SUMMARY scope=$scope n=${results.size} evidenceFirstSameChapter " +
                metrics(evidenceFirstSameChapterRanks),
        )
        Log.i(
            TAG,
            "SUMMARY scope=$scope n=${results.size} evidenceFirstUniqueLocator " +
                metrics(evidenceFirstUniqueRanks),
        )
        Log.i(
            TAG,
            "SUMMARY scope=$scope n=${results.size} evidenceFirstUpperLocator " +
                metrics(evidenceFirstUpperRanks),
        )
        Log.i(
            TAG,
            "SUMMARY scope=$scope n=${results.size} evidenceFirstComplete " +
                metrics(evidenceFirstCompleteRanks),
        )
        Log.i(
            TAG,
            "SUMMARY scope=$scope n=${results.size} withEvidenceFirstComplete " +
                metrics(withEvidenceFirstCompleteRanks),
        )
        Log.i(TAG, "SUMMARY scope=$scope n=${results.size} aliasPassage ${metrics(aliasPassageRanks)}")
        Log.i(
            TAG,
            "SUMMARY scope=$scope n=${results.size} productionPassage " +
                metrics(productionPassageRanks),
        )
        Log.i(
            TAG,
            "SUMMARY scope=$scope n=${results.size} productionComplete " +
                metrics(productionCompleteRanks),
        )
        Log.i(TAG, "SUMMARY scope=$scope n=${results.size} union ${metrics(unionRanks)}")
        Log.i(TAG, "SUMMARY scope=$scope n=${results.size} complete ${metrics(completeRanks)}")
        Log.i(
            TAG,
            "SUMMARY scope=$scope conditions=" +
                "${results.sumOf { it.matchedConditions }}/${results.sumOf { it.case.conditionCount }} " +
                "productionConditions=" +
                "${results.sumOf { it.productionEvidenceMatchedConditions }}/" +
                "${results.sumOf { it.case.conditionCount }} " +
                "fullCoverage=${results.count { it.completeRank > 0 }}/${results.size} " +
                "evidenceFirstConditions=" +
                "${results.sumOf { it.evidenceFirstMatchedConditions }}/" +
                "${results.sumOf { it.case.conditionCount }} " +
                "evidenceFirstFullCoverage=" +
                "${results.count { it.evidenceFirstCompleteRank > 0 }}/${results.size} " +
                "withEvidenceFirstConditions=" +
                "${results.sumOf { it.withEvidenceFirstMatchedConditions }}/" +
                "${results.sumOf { it.case.conditionCount }} " +
                "withEvidenceFirstFullCoverage=" +
                "${results.count { it.withEvidenceFirstCompleteRank > 0 }}/${results.size} " +
                "decomposedConditions=" +
                "${results.sumOf { it.subqueryMatchedConditions }}/" +
                "${results.filter { it.case.conditionCount > 1 }.sumOf { it.case.conditionCount }} " +
                "knowledgeRoutes=" +
                results.groupingBy { it.knowledgeSources }.eachCount().entries
                    .joinToString(",") { "${it.key}:${it.value}" },
        )
        logLocatorEvidenceSummary(scope, results)
    }

    private fun logLocatorEvidenceSummary(scope: String, results: List<KnowledgeQaCaseResult>) {
        val observations = results.flatMap { it.knowledgeLocatorObservations }
        val otherChapter = observations.count { !it.sameChapter }
        val sameChapter = observations.filter { it.sameChapter }
        val missing = sameChapter.count { it.status == KnowledgeQuoteLocationStatus.MISSING }
        val uniqueOverlap = sameChapter.count {
            it.status == KnowledgeQuoteLocationStatus.UNIQUE && it.overlapsGold
        }
        val uniqueNoOverlap = sameChapter.count {
            it.status == KnowledgeQuoteLocationStatus.UNIQUE && !it.overlapsGold
        }
        val ambiguousOverlap = sameChapter.count {
            it.status == KnowledgeQuoteLocationStatus.AMBIGUOUS && it.overlapsGold
        }
        val ambiguousNoOverlap = sameChapter.count {
            it.status == KnowledgeQuoteLocationStatus.AMBIGUOUS && !it.overlapsGold
        }
        Log.i(
            TAG,
            "SUMMARY scope=$scope knowledgeEvidence total=${observations.size} " +
                "otherChapter=$otherChapter uniqueOverlap=$uniqueOverlap " +
                "uniqueNoOverlap=$uniqueNoOverlap ambiguousOverlap=$ambiguousOverlap " +
                "ambiguousNoOverlap=$ambiguousNoOverlap missing=$missing",
        )
        QuoteLengthBucket.entries.forEach { bucket ->
            val values = observations.filter { bucket.contains(it.quoteLength) }
            val ambiguous = values.count { it.status == KnowledgeQuoteLocationStatus.AMBIGUOUS }
            val missing = values.count { it.status == KnowledgeQuoteLocationStatus.MISSING }
            Log.i(
                TAG,
                "SUMMARY scope=$scope quoteBucket=${bucket.label} total=${values.size} " +
                    "ambiguous=$ambiguous missing=$missing " +
                    "ambiguousRate=${if (values.isEmpty()) 0.0 else ambiguous.toDouble() / values.size}",
            )
        }
    }

    private fun metrics(ranks: List<Int>): String {
        val result = RetrievalMetrics.summarize(ranks, RESULT_LIMIT)
        return "hit@1=${result.hitAt1} hit@5=${result.hitAt5} " +
            "hit@$RESULT_LIMIT=${result.hitAtK} MRR=${result.mrr} " +
            "hit@${RESULT_LIMIT}_CI=${result.hitAtKConfidence.low}..${result.hitAtKConfidence.high} " +
            "MRR_CI=${result.mrrConfidence.low}..${result.mrrConfidence.high}"
    }

    private fun String.containsAnyOf(vararg values: String): Boolean =
        values.any(::contains)

    private enum class QuoteLengthBucket(
        val label: String,
        private val min: Int,
        private val max: Int,
    ) {
        SHORT("short<=12", 0, 12),
        MEDIUM("medium13-30", 13, 30),
        LONG("long>30", 31, Int.MAX_VALUE);

        fun contains(length: Int): Boolean = length in min..max
    }

    private companion object {
        const val TAG = "BookNextWholeBookQa"
        const val RESULT_LIMIT = 8
    }
}
