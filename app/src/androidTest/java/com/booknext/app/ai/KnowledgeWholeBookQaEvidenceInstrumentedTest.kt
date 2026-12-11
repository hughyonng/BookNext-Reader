package com.booknext.app.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.booknext.app.data.repository.KnowledgeAccessScope
import com.booknext.app.data.repository.KnowledgeQueryAliasExpander
import com.booknext.app.data.repository.KnowledgeSearchHit
import com.booknext.app.data.repository.KnowledgeSnapshot
import com.booknext.app.data.local.db.KnowledgeEvidenceEntity
import com.booknext.app.data.local.db.KnowledgeEvidenceOffsetBasis
import com.booknext.app.data.local.db.KnowledgeEvidenceOffsetSource
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P3-A 整书问答证据基线。
 *
 * 本测试不生成自然语言答案，只验证回答一个问题所需的原文证据，能否从事实/事件检索、
 * passage 检索或两者合并结果中稳定找到。多证据题按逐项覆盖率计分，避免把“找到一半”
 * 误算成完整回答能力。
 */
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

        QA_CASES.map { it.bookLabel }.distinct().forEach { label ->
            val goldenBook = goldenBooks.getValue(label)
            val entity = books.firstOrNull { it.bookId == goldenBook.bookId }
                ?: books.firstOrNull { it.title.contains(goldenBook.titleMatch) }
                ?: error("没有找到测试书：$label")
            assertEquals("$label 的 bookId 已变化", goldenBook.bookId, entity.bookId)
            val chapters = content.load(entity.bookId)
            assertTrue("$label 没有正文", chapters.isNotEmpty())
            val buildState = entry.buildStates().stateFor(entity.bookId)
            chaptersByLabel[label] = chapters
            snapshotsByLabel[label] = knowledgeRead.snapshot(
                KnowledgeAccessScope(
                    bookId = entity.bookId,
                    maxVisibleChapterIndex = chapters.maxOf { it.index },
                ),
            )
            val snapshot = snapshotsByLabel.getValue(label)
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
            "整书问答金标与当前正文不一致：\n${anchorProblems.joinToString("\n")}",
            anchorProblems.isEmpty(),
        )

        val results = QA_CASES.map { case ->
            val book = goldenBooks.getValue(case.bookLabel)
            val chapters = chaptersByLabel.getValue(case.bookLabel)
            val snapshot = snapshotsByLabel.getValue(case.bookLabel)
            val expandedQuery = KnowledgeQueryAliasExpander.expand(snapshot, case.question)
            val knowledgeHits = knowledgeSearch.search(
                snapshot = snapshot,
                query = case.question,
                limit = RESULT_LIMIT,
            )
            val rawPassageResult = rawPassageSearch.search(
                bookId = book.bookId,
                query = case.question,
                maxVisibleChapterIndex = chapters.maxOf { it.index },
                limit = RESULT_LIMIT,
                chapters = chapters,
            )
            val passageResult = knowledgeSearch.searchPassages(
                snapshot = snapshot,
                query = case.question,
                limit = RESULT_LIMIT,
                chapters = chapters,
                expandAliases = true,
            )
            val subqueryResults = if (case.evidence.size > 1) {
                decomposeQuestion(case.question).map { subquery ->
                    knowledgeSearch.searchPassages(
                        snapshot = snapshot,
                        query = subquery,
                        limit = RESULT_LIMIT,
                        chapters = chapters,
                    )
                }
            } else {
                emptyList()
            }
            val result = evaluate(
                case = case,
                knowledgeHits = knowledgeHits,
                snapshot = snapshot,
                chapters = chapters,
                passageResult = passageResult,
                rawPassageResult = rawPassageResult,
                subqueryResults = subqueryResults,
            )
            Log.i(
                TAG,
                "CASE id=${case.id} category=${case.category} book=${case.bookLabel} " +
                    "evidence=${result.matchedNeeds}/${case.evidence.size} " +
                    "decomposedEvidence=${result.subqueryMatchedNeeds}/${case.evidence.size} " +
                    "aliasExpanded=${expandedQuery.expanded} " +
                    "aliasEntities=${expandedQuery.matchedEntityIds.size} " +
                    "knowledgeRank=${result.knowledgeRank} " +
                    "knowledgeSameChapterRank=${result.knowledgeSameChapterRank} " +
                    "knowledgeUniqueRank=${result.knowledgeUniqueRank} " +
                    "knowledgeUpperRank=${result.knowledgeUpperRank} " +
                    "aliasPassageRank=${result.passageRank} " +
                    "productionPassageRank=${result.rawPassageRank} " +
                    "productionEvidence=${result.rawPassageMatchedNeeds}/${case.evidence.size} " +
                    "unionRank=${result.unionRank} completeRank=${result.completeRank} " +
                    "knowledgeSources=${result.knowledgeSources} " +
                    "knowledgeTop=${result.knowledgeTop} passageTop=${result.passageTop} " +
                    "rawPassageTop=${result.rawPassageTop} " +
                    "trace=${passageResult.trace.mode}/${passageResult.trace.elapsedMs}ms",
            )
            result
        }

        logSummary("ALL", results)
        QaEvidenceCategory.entries.forEach { category ->
            logSummary(category.name, results.filter { it.case.category == category })
        }
        GoldenBookTier.entries.forEach { tier ->
            logSummary(
                "TIER_$tier",
                results.filter { result ->
                    goldenBooks.getValue(result.case.bookLabel).tier == tier
                },
            )
        }

        assertEquals("整书问答题数不正确", 18, results.size)
        assertEquals("每本书应有 3 道整书问答题", listOf(3), results.groupBy { it.case.bookLabel }.values.map { it.size }.distinct())
        assertTrue("多证据题至少应有 6 道", results.count { it.case.evidence.size > 1 } >= 6)
        assertTrue(
            "所有检索结果必须遵守整书可见范围",
            results.all { result ->
                val visibleThrough = chaptersByLabel
                    .getValue(result.case.bookLabel)
                    .maxOf { it.index }
                result.knowledgeMaxChapter <= visibleThrough &&
                    result.passageMaxChapter <= visibleThrough &&
                    result.rawPassageMaxChapter <= visibleThrough
            },
        )
        assertTrue(
            "至少一条路线应命中部分证据，否则评测链路可能未接通",
            results.any { it.matchedNeeds > 0 },
        )
        val productionHitAtK = results.count { it.rawPassageRank in 1..RESULT_LIMIT }
        val aliasHitAtK = results.count { it.passageRank in 1..RESULT_LIMIT }
        assertTrue(
            "冻结题集上，默认原始问题检索不应低于无条件别名扩展：" +
                "production=$productionHitAtK/$aliasHitAtK",
            productionHitAtK >= aliasHitAtK,
        )
        val knowledgeTextHitAtK = results.count { it.knowledgeRank in 1..RESULT_LIMIT }
        val knowledgeUniqueLocatorHitAtK = results.count {
            it.knowledgeUniqueRank in 1..RESULT_LIMIT
        }
        val knowledgeSameChapterHitAtK = results.count {
            it.knowledgeSameChapterRank in 1..RESULT_LIMIT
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
    }

    private fun validateAnchors(
        chaptersByLabel: Map<String, List<BookChapter>>,
    ): List<String> = buildList {
        QA_CASES.forEach { case ->
            val chapters = chaptersByLabel[case.bookLabel]
                ?: return@forEach
            case.evidence.forEach { need ->
                val chapter = chapters.firstOrNull { it.index == need.chapterIndex }
                if (chapter == null || need.anchors.none(chapter.text::contains)) {
                    val actual = chapters
                        .filter { chapterItem ->
                            need.anchors.any { chapterItem.text.contains(it) }
                        }
                        .map { it.index }
                    add(
                        "${case.id} need=${need.chapterIndex} actual=$actual " +
                            "anchors=${need.anchors}",
                    )
                }
            }
        }
    }

    private fun evaluate(
        case: QaCase,
        knowledgeHits: List<KnowledgeSearchHit>,
        snapshot: KnowledgeSnapshot,
        chapters: List<BookChapter>,
        passageResult: KnowledgePassageSearchResult,
        rawPassageResult: KnowledgePassageSearchResult,
        subqueryResults: List<KnowledgePassageSearchResult>,
    ): CaseResult {
        val locator = evaluateKnowledgeLocator(
            case = case,
            hits = knowledgeHits,
            snapshot = snapshot,
            chapters = chapters,
        )
        val matchesByNeed = case.evidence.map { need ->
            val knowledgeRank = knowledgeHits.indexOfFirst { hit ->
                hit.matches(need)
            }.let { if (it >= 0) it + 1 else 0 }
            val aliasPassageRank = passageRank(passageResult, need)
            val productionPassageRank = passageRank(rawPassageResult, need)
            NeedMatch(
                knowledgeRank = knowledgeRank,
                aliasPassageRank = aliasPassageRank,
                productionPassageRank = productionPassageRank,
                unionRank = minPositive(knowledgeRank, productionPassageRank),
            )
        }
        val knowledgeRanks = matchesByNeed.map { it.knowledgeRank }
        val passageRanks = matchesByNeed.map { it.aliasPassageRank }
        val unionRanks = matchesByNeed.map { it.unionRank }
        val rawPassageRanks = matchesByNeed.map { it.productionPassageRank }
        val rawCompleteRank = rawPassageRanks.maxOf { it }
            .takeIf { rank -> rank > 0 && rawPassageRanks.all { it > 0 } }
            ?: 0
        val subqueryMatchedNeeds = case.evidence.count { need ->
            subqueryResults.any { result ->
                result.hits.any { hit ->
                    hit.chapterIndex == need.chapterIndex &&
                        need.anchors.any(hit.quote::contains)
                }
            }
        }
        return CaseResult(
            case = case,
            matchedNeeds = unionRanks.count { it > 0 },
            subqueryMatchedNeeds = subqueryMatchedNeeds,
            knowledgeRank = firstPositive(knowledgeRanks),
            knowledgeSameChapterRank = locator.sameChapterRank,
            knowledgeUniqueRank = locator.uniqueRank,
            knowledgeUpperRank = locator.upperRank,
            knowledgeLocatorObservations = locator.observations,
            passageRank = firstPositive(passageRanks),
            rawPassageRank = firstPositive(rawPassageRanks),
            rawPassageMatchedNeeds = rawPassageRanks.count { it > 0 },
            rawPassageCompleteRank = rawCompleteRank,
            unionRank = firstPositive(unionRanks),
            completeRank = matchesByNeed.maxOf { it.unionRank }
                .takeIf { rank -> rank > 0 && unionRanks.all { it > 0 } }
                ?: 0,
            knowledgeSources = knowledgeHits
                .filter { hit ->
                    case.evidence.any { need -> hit.matches(need) }
                }
                .map { it.kind.substringBefore(':') }
                .distinct()
                .joinToString("+")
                .ifBlank { "none" },
            knowledgeTop = knowledgeHits.take(3).joinToString("|") { hit ->
                "${hit.kind}@${hit.startChapter}:${hit.text.take(24)}"
            },
            passageTop = passageResult.hits.take(3).joinToString("|") { hit ->
                "${hit.chapterIndex}:${hit.quote.take(24)}"
            },
            rawPassageTop = rawPassageResult.hits.take(3).joinToString("|") { hit ->
                "${hit.chapterIndex}:${hit.quote.take(24)}"
            },
            knowledgeMaxChapter = knowledgeHits.maxOfOrNull { it.endChapter } ?: -1,
            passageMaxChapter = passageResult.hits.maxOfOrNull { it.chapterIndex } ?: -1,
            rawPassageMaxChapter = rawPassageResult.hits.maxOfOrNull { it.chapterIndex } ?: -1,
        )
    }

    private fun evaluateKnowledgeLocator(
        case: QaCase,
        hits: List<KnowledgeSearchHit>,
        snapshot: KnowledgeSnapshot,
        chapters: List<BookChapter>,
    ): KnowledgeLocatorEvaluation {
        val chapterByIndex = chapters.associateBy { it.index }
        val evidenceById = snapshot.evidence.associateBy { it.evidenceId }
        val sourcesByEvent = snapshot.eventSources.groupBy { it.eventId }
        val anchorRanges = case.evidence.associateWith { need ->
            val text = chapterByIndex[need.chapterIndex]?.text.orEmpty()
            need.anchors.flatMap { anchor ->
                KnowledgeQuoteLocator.locate(text, anchor).occurrences
            }
        }
        val observations = ArrayList<EvidenceLocationObservation>()
        var sameChapterRank = 0
        var uniqueRank = 0
        var upperRank = 0

        hits.forEachIndexed { index, hit ->
            val evidence = when {
                hit.kind == "event" -> sourcesByEvent[hit.id]
                    .orEmpty()
                    .mapNotNull { source -> evidenceById[source.evidenceId] }

                hit.kind.startsWith("fact:") -> hit.evidenceId
                    ?.let(evidenceById::get)
                    ?.let(::listOf)
                    .orEmpty()

                else -> emptyList()
            }.distinctBy { it.evidenceId }
            if (evidence.isEmpty()) return@forEachIndexed

            val hitObservations = evidence.map { item ->
                val chapterText = chapterByIndex[item.chapterIndex]?.text.orEmpty()
                val location = locateEvidence(item, chapterText)
                val matchingNeeds = case.evidence.filter { need ->
                    need.chapterIndex == item.chapterIndex
                }
                val overlapsGold = matchingNeeds.any { need ->
                    anchorRanges[need].orEmpty().any { gold ->
                        location.occurrences.any { occurrence ->
                            KnowledgeQuoteLocator.overlapLength(occurrence, gold) > 0
                        }
                    }
                }
                EvidenceLocationObservation(
                    evidenceId = item.evidenceId,
                    quoteLength = item.quoteText.length,
                    status = location.status,
                    sameChapter = matchingNeeds.isNotEmpty(),
                    overlapsGold = overlapsGold,
                )
            }
            observations += hitObservations

            val rank = index + 1
            if (sameChapterRank == 0 && hitObservations.any { it.sameChapter }) {
                sameChapterRank = rank
            }
            val hasUniqueOverlap = hitObservations.any { observation ->
                observation.status == KnowledgeQuoteLocationStatus.UNIQUE &&
                    observation.overlapsGold
            }
            if (uniqueRank == 0 && hasUniqueOverlap) {
                uniqueRank = rank
            }
            if (upperRank == 0 && hitObservations.any { it.overlapsGold }) {
                upperRank = rank
            }
        }

        return KnowledgeLocatorEvaluation(
            sameChapterRank = sameChapterRank,
            uniqueRank = uniqueRank,
            upperRank = upperRank,
            observations = observations.distinctBy { it.evidenceId },
        )
    }

    private fun locateEvidence(
        evidence: KnowledgeEvidenceEntity,
        chapterText: String,
    ): KnowledgeQuoteLocation {
        if (
            evidence.offsetSource == KnowledgeEvidenceOffsetSource.PERSISTED &&
            evidence.offsetBasis == KnowledgeEvidenceOffsetBasis.RAW_CHAPTER &&
            evidence.charStart >= 0 &&
            evidence.charEnd > evidence.charStart &&
            evidence.charEnd <= chapterText.length
        ) {
            val range = KnowledgeTextRange(
                evidence.charStart.toInt(),
                evidence.charEnd.toInt(),
            )
            if (
                chapterText.substring(range.start, range.end) == evidence.quoteText &&
                (
                    evidence.sourceContentHash.isBlank() ||
                        evidence.sourceContentHash == ChapterIdentityPlanner.sha256(chapterText)
                    )
            ) {
                return KnowledgeQuoteLocation(
                    KnowledgeQuoteLocationStatus.UNIQUE,
                    listOf(range),
                )
            }
        }
        return KnowledgeQuoteLocator.locate(chapterText, evidence.quoteText)
    }

    private fun logSummary(scope: String, results: List<CaseResult>) {
        val knowledgeRanks = results.map { it.knowledgeRank }
        val knowledgeSameChapterRanks = results.map { it.knowledgeSameChapterRank }
        val knowledgeUniqueRanks = results.map { it.knowledgeUniqueRank }
        val knowledgeUpperRanks = results.map { it.knowledgeUpperRank }
        val passageRanks = results.map { it.passageRank }
        val rawPassageRanks = results.map { it.rawPassageRank }
        val rawCompleteRanks = results.map { it.rawPassageCompleteRank }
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
        Log.i(TAG, "SUMMARY scope=$scope n=${results.size} aliasPassage ${metrics(passageRanks)}")
        Log.i(TAG, "SUMMARY scope=$scope n=${results.size} productionPassage ${metrics(rawPassageRanks)}")
        Log.i(TAG, "SUMMARY scope=$scope n=${results.size} productionComplete ${metrics(rawCompleteRanks)}")
        Log.i(TAG, "SUMMARY scope=$scope n=${results.size} union ${metrics(unionRanks)}")
        Log.i(TAG, "SUMMARY scope=$scope n=${results.size} complete ${metrics(completeRanks)}")
        Log.i(
            TAG,
            "SUMMARY scope=$scope evidenceItems=" +
                "${results.sumOf { it.matchedNeeds }}/${results.sumOf { it.case.evidence.size }} " +
                "fullCoverage=${results.count { it.completeRank > 0 }}/${results.size} " +
                "productionEvidenceItems=" +
                "${results.sumOf { it.rawPassageMatchedNeeds }}/" +
                "${results.sumOf { it.case.evidence.size }} " +
                "rawFullCoverage=${results.count { it.rawPassageCompleteRank > 0 }}/${results.size} " +
                "decomposedItems=" +
                "${results.sumOf { it.subqueryMatchedNeeds }}/" +
                "${results.filter { it.case.evidence.size > 1 }.sumOf { it.case.evidence.size }} " +
                "decomposedFullCoverage=" +
                "${results.count { it.subqueryMatchedNeeds == it.case.evidence.size && it.case.evidence.size > 1 }}" +
                "/${results.count { it.case.evidence.size > 1 }} " +
                "knowledgeRoutes=" +
                results.groupingBy { it.knowledgeSources }.eachCount().entries
                    .joinToString(",") { "${it.key}:${it.value}" },
        )
        logLocatorEvidenceSummary(scope, results)
    }

    private fun logLocatorEvidenceSummary(scope: String, results: List<CaseResult>) {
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

    private fun KnowledgeSearchHit.matches(need: QaEvidenceNeed): Boolean =
        startChapter <= need.chapterIndex &&
            endChapter >= need.chapterIndex &&
            need.anchors.any { anchor ->
                quote.contains(anchor) || text.contains(anchor)
            }

    private fun firstPositive(values: List<Int>): Int =
        values.filter { it > 0 }.minOrNull() ?: 0

    private fun decomposeQuestion(question: String): List<String> =
        question
            .split('，', ',', '；', ';')
            .map(String::trim)
            .map { it.removeSuffix("？").removeSuffix("?") }
            .filter { it.length >= 2 }
            .distinct()

    private fun minPositive(left: Int, right: Int): Int =
        listOf(left, right).filter { it > 0 }.minOrNull() ?: 0

    private fun passageRank(
        result: KnowledgePassageSearchResult,
        need: QaEvidenceNeed,
    ): Int = result.hits.indexOfFirst { hit ->
        hit.chapterIndex == need.chapterIndex && need.anchors.any(hit.quote::contains)
    }.let { if (it >= 0) it + 1 else 0 }

    private data class QaEvidenceNeed(
        val chapterIndex: Int,
        val anchors: List<String>,
    )

    private data class QaCase(
        val id: String,
        val bookLabel: String,
        val category: QaEvidenceCategory,
        val question: String,
        val evidence: List<QaEvidenceNeed>,
    )

    private enum class QaEvidenceCategory {
        FACT,
        RELATION,
        CAUSAL,
        MULTI_EVIDENCE,
    }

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

    private data class NeedMatch(
        val knowledgeRank: Int,
        val aliasPassageRank: Int,
        val productionPassageRank: Int,
        val unionRank: Int,
    )

    private data class CaseResult(
        val case: QaCase,
        val matchedNeeds: Int,
        val subqueryMatchedNeeds: Int,
        val knowledgeRank: Int,
        val knowledgeSameChapterRank: Int,
        val knowledgeUniqueRank: Int,
        val knowledgeUpperRank: Int,
        val knowledgeLocatorObservations: List<EvidenceLocationObservation>,
        val passageRank: Int,
        val rawPassageRank: Int,
        val rawPassageMatchedNeeds: Int,
        val rawPassageCompleteRank: Int,
        val unionRank: Int,
        val completeRank: Int,
        val knowledgeSources: String,
        val knowledgeTop: String,
        val passageTop: String,
        val rawPassageTop: String,
        val knowledgeMaxChapter: Int,
        val passageMaxChapter: Int,
        val rawPassageMaxChapter: Int,
    )

    private data class EvidenceLocationObservation(
        val evidenceId: String,
        val quoteLength: Int,
        val status: KnowledgeQuoteLocationStatus,
        val sameChapter: Boolean,
        val overlapsGold: Boolean,
    )

    private data class KnowledgeLocatorEvaluation(
        val sameChapterRank: Int,
        val uniqueRank: Int,
        val upperRank: Int,
        val observations: List<EvidenceLocationObservation>,
    )

    private companion object {
        const val TAG = "BookNextWholeBookQa"
        const val RESULT_LIMIT = 8

        val QA_CASES = listOf(
            QaCase(
                id = "qa-huozhe-gamble",
                bookLabel = "活着",
                category = QaEvidenceCategory.FACT,
                question = "福贵年轻时把家产败在了什么事情上？",
                evidence = listOf(
                    QaEvidenceNeed(4, listOf("赌博全靠一双眼睛一双手")),
                ),
            ),
            QaCase(
                id = "qa-huozhe-death",
                bookLabel = "活着",
                category = QaEvidenceCategory.CAUSAL,
                question = "哪个孩子因为给县长妻子供血过多死在医院？",
                evidence = listOf(
                    QaEvidenceNeed(9, listOf("抽血的是个乌龟王八蛋")),
                ),
            ),
            QaCase(
                id = "qa-huozhe-causal",
                bookLabel = "活着",
                category = QaEvidenceCategory.MULTI_EVIDENCE,
                question = "福贵怎样败掉家产，后来为什么跪在家珍面前说自己完蛋了？",
                evidence = listOf(
                    QaEvidenceNeed(5, listOf("我那副模样让她信了")),
                    QaEvidenceNeed(4, listOf("赌博全靠一双眼睛一双手")),
                ),
            ),
            QaCase(
                id = "qa-bn-gd-ice",
                bookLabel = "百年孤独",
                category = QaEvidenceCategory.FACT,
                question = "父亲第一次带儿子见识的那种透明而坚硬的东西是什么？",
                evidence = listOf(
                    QaEvidenceNeed(4, listOf("见识冰块")),
                ),
            ),
            QaCase(
                id = "qa-bn-gd-wife",
                bookLabel = "百年孤独",
                category = QaEvidenceCategory.MULTI_EVIDENCE,
                question = "谁阻拦丈夫换磁铁，丈夫又拿哪些牲口换了磁铁？",
                evidence = listOf(
                    QaEvidenceNeed(4, listOf("他的妻子乌尔苏拉")),
                    QaEvidenceNeed(4, listOf("一头骡子和一对山羊")),
                ),
            ),
            QaCase(
                id = "qa-bn-gd-causal",
                bookLabel = "百年孤独",
                category = QaEvidenceCategory.CAUSAL,
                question = "何塞·阿尔卡蒂奥·布恩迪亚拿什么换了两块磁铁？",
                evidence = listOf(
                    QaEvidenceNeed(4, listOf("一头骡子和一对山羊")),
                ),
            ),
            QaCase(
                id = "qa-baiyexing-son",
                bookLabel = "白夜行",
                category = QaEvidenceCategory.MULTI_EVIDENCE,
                question = "死者桐原洋介的儿子是谁，警方后来追查到的凶器是什么？",
                evidence = listOf(
                    QaEvidenceNeed(4, listOf("桐原亮司")),
                    QaEvidenceNeed(11, listOf("一把剪刀")),
                ),
            ),
            QaCase(
                id = "qa-baiyexing-store",
                bookLabel = "白夜行",
                category = QaEvidenceCategory.CAUSAL,
                question = "刑警为什么到桐原当铺找松浦？",
                evidence = listOf(
                    QaEvidenceNeed(4, listOf("想就桐原洋介提款一事询问弥生子与松浦")),
                ),
            ),
            QaCase(
                id = "qa-baiyexing-weapon",
                bookLabel = "白夜行",
                category = QaEvidenceCategory.FACT,
                question = "警方后来追查到的凶器是哪件常见工具？",
                evidence = listOf(
                    QaEvidenceNeed(11, listOf("一把剪刀")),
                ),
            ),
            QaCase(
                id = "qa-bailuyuan-head",
                bookLabel = "白鹿原",
                category = QaEvidenceCategory.MULTI_EVIDENCE,
                question = "小说开头接手白家的族长是谁，他的长子又叫什么？",
                evidence = listOf(
                    QaEvidenceNeed(1, listOf("白嘉轩")),
                    QaEvidenceNeed(5, listOf("马驹叫白孝文")),
                ),
            ),
            QaCase(
                id = "qa-bailuyuan-son",
                bookLabel = "白鹿原",
                category = QaEvidenceCategory.RELATION,
                question = "白嘉轩的长子是谁？",
                evidence = listOf(
                    QaEvidenceNeed(5, listOf("马驹叫白孝文")),
                ),
            ),
            QaCase(
                id = "qa-bailuyuan-cause",
                bookLabel = "白鹿原",
                category = QaEvidenceCategory.CAUSAL,
                question = "白嘉轩为什么要替鹿三家承担徐先生的麦子和饭？",
                evidence = listOf(
                    QaEvidenceNeed(5, listOf("给徐先生的五升麦子由我这儿灌")),
                ),
            ),
            QaCase(
                id = "qa-tianlong-name",
                bookLabel = "天龙八部",
                category = QaEvidenceCategory.FACT,
                question = "乔峰确认身世后改叫什么名字？",
                evidence = listOf(
                    QaEvidenceNeed(22, listOf("从今而后，我是萧峰，不是乔峰了")),
                ),
            ),
            QaCase(
                id = "qa-tianlong-cause",
                bookLabel = "天龙八部",
                category = QaEvidenceCategory.MULTI_EVIDENCE,
                question = "乔峰为何改称萧峰，改姓后阿朱怎样称呼他？",
                evidence = listOf(
                    QaEvidenceNeed(22, listOf("乔峰忽然获知自己乃是契丹大姓")),
                    QaEvidenceNeed(22, listOf("萧大爷")),
                ),
            ),
            QaCase(
                id = "qa-tianlong-address",
                bookLabel = "天龙八部",
                category = QaEvidenceCategory.RELATION,
                question = "阿朱在乔峰改姓后怎样称呼他？",
                evidence = listOf(
                    QaEvidenceNeed(22, listOf("萧大爷")),
                ),
            ),
            QaCase(
                id = "qa-guimi-identity",
                bookLabel = "诡秘之主",
                category = QaEvidenceCategory.FACT,
                question = "周明瑞醒来后继承的大学毕业生身份是谁？",
                evidence = listOf(
                    QaEvidenceNeed(5, listOf("克莱恩.莫雷蒂")),
                ),
            ),
            QaCase(
                id = "qa-guimi-gathering",
                bookLabel = "诡秘之主",
                category = QaEvidenceCategory.FACT,
                question = "三人决定组建的定期隐秘聚会叫什么？",
                evidence = listOf(
                    QaEvidenceNeed(11, listOf("塔罗会的创始成员")),
                ),
            ),
            QaCase(
                id = "qa-guimi-code",
                bookLabel = "诡秘之主",
                category = QaEvidenceCategory.MULTI_EVIDENCE,
                question = "三人组建的隐秘聚会叫什么，奥黛丽选择的代号是什么？",
                evidence = listOf(
                    QaEvidenceNeed(11, listOf("我的称号是，‘正义’")),
                    QaEvidenceNeed(11, listOf("塔罗会的创始成员")),
                ),
            ),
        )
    }
}
