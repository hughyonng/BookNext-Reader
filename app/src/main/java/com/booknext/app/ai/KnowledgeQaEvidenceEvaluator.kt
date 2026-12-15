package com.booknext.app.ai

import com.booknext.app.data.local.db.KnowledgeEvidenceEntity
import com.booknext.app.data.local.db.KnowledgeEvidenceOffsetBasis
import com.booknext.app.data.local.db.KnowledgeEvidenceOffsetSource
import com.booknext.app.data.repository.KnowledgeSearchHit
import com.booknext.app.data.repository.KnowledgeSnapshot

data class KnowledgeQaEvaluationInput(
    val case: KnowledgeQaCase,
    val chapters: List<BookChapter>,
    val snapshot: KnowledgeSnapshot,
    val knowledgeHits: List<KnowledgeSearchHit>,
    val aliasPassageResult: KnowledgePassageSearchResult,
    val productionPassageResult: KnowledgePassageSearchResult,
    val subqueryResults: List<KnowledgePassageSearchResult>,
    val evidenceFirstHits: List<KnowledgeSearchHit> = emptyList(),
    /** 请求发出前捕获的材料。缺省时生成和引用阶段保持未验证。 */
    val sent: com.booknext.app.domain.bookqa.AskMaterial? = null,
    val answer: com.booknext.app.domain.bookqa.AskBookResult? = null,
    val reviews: Map<String, KnowledgeConditionReview> = emptyMap(),
)

data class KnowledgeQaEvidenceObservation(
    val evidenceId: String,
    val quoteLength: Int,
    val status: KnowledgeQuoteLocationStatus,
    val sameChapter: Boolean,
    val overlapsGold: Boolean,
)

data class KnowledgeQaCaseResult(
    val case: KnowledgeQaCase,
    val matchedConditions: Int,
    val productionEvidenceMatchedConditions: Int,
    val subqueryMatchedConditions: Int,
    val knowledgeRank: Int,
    val knowledgeSameChapterRank: Int,
    val knowledgeUniqueRank: Int,
    val knowledgeUpperRank: Int,
    val knowledgeLocatorObservations: List<KnowledgeQaEvidenceObservation>,
    val evidenceFirstMatchedConditions: Int,
    val evidenceFirstRank: Int,
    val evidenceFirstCompleteRank: Int,
    val evidenceFirstSameChapterRank: Int,
    val evidenceFirstUniqueRank: Int,
    val evidenceFirstUpperRank: Int,
    val evidenceFirstTop: String,
    val evidenceFirstMaxChapter: Int,
    val withEvidenceFirstMatchedConditions: Int,
    val withEvidenceFirstCompleteRank: Int,
    val aliasPassageRank: Int,
    val productionPassageRank: Int,
    val productionCompleteRank: Int,
    val unionRank: Int,
    val completeRank: Int,
    val knowledgeSources: String,
    val knowledgeTop: String,
    val aliasPassageTop: String,
    val productionPassageTop: String,
    val knowledgeMaxChapter: Int,
    val aliasPassageMaxChapter: Int,
    val productionPassageMaxChapter: Int,
    val conditionTrace: List<KnowledgeConditionTrace> = emptyList(),
)

/**
 * 条件级 QA 证据评测。主指标只使用 PRE span；POST_HOC span 不参与评分。
 */
object KnowledgeQaEvidenceEvaluator {
    fun evaluate(input: KnowledgeQaEvaluationInput): KnowledgeQaCaseResult {
        val case = input.case
        val locator = evaluateKnowledgeLocator(input, input.knowledgeHits)
        val evidenceFirstRanks = conditionRanks(input.evidenceFirstHits, case)
        val evidenceFirstLocator = evaluateKnowledgeLocator(input, input.evidenceFirstHits)
        val matches = case.conditions.map { condition ->
            val knowledgeRank = input.knowledgeHits.indexOfFirst { hit ->
                hit.matches(condition)
            }.let { if (it >= 0) it + 1 else 0 }
            val aliasRank = passageRank(input.aliasPassageResult, condition)
            val productionRank = passageRank(input.productionPassageResult, condition)
            ConditionMatch(
                knowledgeRank = knowledgeRank,
                aliasPassageRank = aliasRank,
                productionPassageRank = productionRank,
                unionRank = minPositive(knowledgeRank, productionRank),
            )
        }
        val unionRanks = matches.map { it.unionRank }
        val productionRanks = matches.map { it.productionPassageRank }
        val withEvidenceFirstRanks = matches.mapIndexed { index, match ->
            minPositive(
                match.knowledgeRank,
                minPositive(match.productionPassageRank, evidenceFirstRanks[index]),
            )
        }
        val completeRank = when (case.combine) {
            KnowledgeQaCombine.ALL -> unionRanks.maxOfOrNull { it }
                ?.takeIf { rank -> rank > 0 && unionRanks.all { it > 0 } }
                ?: 0

            KnowledgeQaCombine.ANY_OF -> firstPositive(unionRanks)
        }
        val productionCompleteRank = when (case.combine) {
            KnowledgeQaCombine.ALL -> productionRanks.maxOfOrNull { it }
                ?.takeIf { rank -> rank > 0 && productionRanks.all { it > 0 } }
                ?: 0

            KnowledgeQaCombine.ANY_OF -> firstPositive(productionRanks)
        }
        val subqueryMatched = case.conditions.count { condition ->
            input.subqueryResults.any { result -> passageRank(result, condition) > 0 }
        }
        return KnowledgeQaCaseResult(
            case = case,
            conditionTrace = case.conditions.map { KnowledgeConditionTrace.inspect(input, it) },
            matchedConditions = unionRanks.count { it > 0 },
            productionEvidenceMatchedConditions = productionRanks.count { it > 0 },
            subqueryMatchedConditions = subqueryMatched,
            knowledgeRank = firstPositive(matches.map { it.knowledgeRank }),
            knowledgeSameChapterRank = locator.sameChapterRank,
            knowledgeUniqueRank = locator.uniqueRank,
            knowledgeUpperRank = locator.upperRank,
            knowledgeLocatorObservations = locator.observations,
            evidenceFirstMatchedConditions = evidenceFirstRanks.count { it > 0 },
            evidenceFirstRank = firstPositive(evidenceFirstRanks),
            evidenceFirstCompleteRank = completeRank(case.combine, evidenceFirstRanks),
            evidenceFirstSameChapterRank = evidenceFirstLocator.sameChapterRank,
            evidenceFirstUniqueRank = evidenceFirstLocator.uniqueRank,
            evidenceFirstUpperRank = evidenceFirstLocator.upperRank,
            evidenceFirstTop = input.evidenceFirstHits.take(3).joinToString("|") { hit ->
                "${hit.kind}@${hit.startChapter}:${hit.quote.take(24)}"
            },
            evidenceFirstMaxChapter = input.evidenceFirstHits.maxOfOrNull { it.endChapter } ?: -1,
            withEvidenceFirstMatchedConditions = withEvidenceFirstRanks.count { it > 0 },
            withEvidenceFirstCompleteRank = completeRank(case.combine, withEvidenceFirstRanks),
            aliasPassageRank = firstPositive(matches.map { it.aliasPassageRank }),
            productionPassageRank = firstPositive(productionRanks),
            productionCompleteRank = productionCompleteRank,
            unionRank = firstPositive(unionRanks),
            completeRank = completeRank,
            knowledgeSources = input.knowledgeHits
                .filter { hit -> case.conditions.any { condition -> hit.matches(condition) } }
                .map { it.kind.substringBefore(':') }
                .distinct()
                .joinToString("+")
                .ifBlank { "none" },
            knowledgeTop = input.knowledgeHits.take(3).joinToString("|") { hit ->
                "${hit.kind}@${hit.startChapter}:${hit.text.take(24)}"
            },
            aliasPassageTop = input.aliasPassageResult.hits.take(3).joinToString("|") { hit ->
                "${hit.chapterIndex}:${hit.quote.take(24)}"
            },
            productionPassageTop = input.productionPassageResult.hits.take(3)
                .joinToString("|") { hit ->
                    "${hit.chapterIndex}:${hit.quote.take(24)}"
                },
            knowledgeMaxChapter = input.knowledgeHits.maxOfOrNull { it.endChapter } ?: -1,
            aliasPassageMaxChapter = input.aliasPassageResult.hits
                .maxOfOrNull { it.chapterIndex } ?: -1,
            productionPassageMaxChapter = input.productionPassageResult.hits
                .maxOfOrNull { it.chapterIndex } ?: -1,
        )
    }

    private fun passageRank(
        result: KnowledgePassageSearchResult,
        condition: KnowledgeQaCondition,
    ): Int = result.hits.indexOfFirst { hit ->
        condition.preSpans.any { span ->
            hit.chapterIndex == span.chapterIndex &&
                span.anchors.any(hit.quote::contains)
        }
    }.let { if (it >= 0) it + 1 else 0 }

    private fun KnowledgeSearchHit.matches(condition: KnowledgeQaCondition): Boolean =
        condition.preSpans.any { span ->
            startChapter <= span.chapterIndex &&
                endChapter >= span.chapterIndex &&
                span.anchors.any { anchor ->
                    quote.contains(anchor) || text.contains(anchor)
                }
        }

    private fun conditionRanks(
        hits: List<KnowledgeSearchHit>,
        case: KnowledgeQaCase,
    ): List<Int> = case.conditions.map { condition ->
        hits.indexOfFirst { hit -> hit.matches(condition) }
            .let { index -> if (index >= 0) index + 1 else 0 }
    }

    private fun completeRank(
        combine: KnowledgeQaCombine,
        ranks: List<Int>,
    ): Int = when (combine) {
        KnowledgeQaCombine.ALL -> ranks.maxOfOrNull { it }
            ?.takeIf { rank -> rank > 0 && ranks.all { it > 0 } }
            ?: 0

        KnowledgeQaCombine.ANY_OF -> firstPositive(ranks)
    }

    private fun evaluateKnowledgeLocator(
        input: KnowledgeQaEvaluationInput,
        hits: List<KnowledgeSearchHit>,
    ): KnowledgeLocatorEvaluation {
        val chapterByIndex = input.chapters.associateBy { it.index }
        val evidenceById = input.snapshot.evidence.associateBy { it.evidenceId }
        val sourcesByEvent = input.snapshot.eventSources.groupBy { it.eventId }
        val anchorRanges = input.case.conditions.associateWith { condition ->
            condition.preSpans.flatMap { span ->
                val text = chapterByIndex[span.chapterIndex]?.text.orEmpty()
                span.anchors.flatMap { anchor ->
                    KnowledgeQuoteLocator.locate(text, anchor).occurrences.map { range ->
                        GoldRange(span.chapterIndex, range)
                    }
                }
            }
        }
        val observations = ArrayList<KnowledgeQaEvidenceObservation>()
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
                val matchingConditions = input.case.conditions.filter { condition ->
                    condition.preSpans.any { it.chapterIndex == item.chapterIndex }
                }
                val overlapsGold = matchingConditions.any { condition ->
                    anchorRanges[condition].orEmpty().any { gold ->
                        gold.chapterIndex == item.chapterIndex &&
                            location.occurrences.any { occurrence ->
                                KnowledgeQuoteLocator.overlapLength(occurrence, gold.range) > 0
                            }
                    }
                }
                KnowledgeQaEvidenceObservation(
                    evidenceId = item.evidenceId,
                    quoteLength = item.quoteText.length,
                    status = location.status,
                    sameChapter = matchingConditions.isNotEmpty(),
                    overlapsGold = overlapsGold,
                )
            }
            observations += hitObservations

            val rank = index + 1
            if (sameChapterRank == 0 && hitObservations.any { it.sameChapter }) {
                sameChapterRank = rank
            }
            if (
                uniqueRank == 0 &&
                hitObservations.any {
                    it.status == KnowledgeQuoteLocationStatus.UNIQUE && it.overlapsGold
                }
            ) {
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

    private fun firstPositive(values: List<Int>): Int =
        values.filter { it > 0 }.minOrNull() ?: 0

    private fun minPositive(left: Int, right: Int): Int =
        listOf(left, right).filter { it > 0 }.minOrNull() ?: 0

    private data class ConditionMatch(
        val knowledgeRank: Int,
        val aliasPassageRank: Int,
        val productionPassageRank: Int,
        val unionRank: Int,
    )

    private data class GoldRange(
        val chapterIndex: Int,
        val range: KnowledgeTextRange,
    )

    private data class KnowledgeLocatorEvaluation(
        val sameChapterRank: Int,
        val uniqueRank: Int,
        val upperRank: Int,
        val observations: List<KnowledgeQaEvidenceObservation>,
    )
}
