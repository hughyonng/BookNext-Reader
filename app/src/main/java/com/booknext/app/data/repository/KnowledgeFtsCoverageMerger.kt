package com.booknext.app.data.repository

data class KnowledgeFtsBranchHit(
    val branch: KnowledgeFtsBranchSpec,
    val hits: List<KnowledgePassageStoredHit>,
    val elapsedMs: Double = 0.0,
)

data class KnowledgeFtsBranchCandidateDiagnostic(
    val rank: Int,
    val passageId: String,
    val stableChapterId: String,
    val chapterIndex: Int,
    val charStart: Int,
    val charEnd: Int,
    val chapterLength: Int,
    val accepted: Boolean,
    val original: String,
)

data class KnowledgeFtsBranchDiagnostic(
    val id: String,
    val role: KnowledgeFtsBranchRole,
    val conditionIndex: Int?,
    val queryText: String,
    val limit: Int,
    val returned: Int,
    val accepted: Int,
    val uniqueReturned: Int,
    val elapsedMs: Double = 0.0,
    val rawCandidateIds: List<String> = emptyList(),
    val acceptedCandidateIds: List<String> = emptyList(),
    val candidates: List<KnowledgeFtsBranchCandidateDiagnostic> = emptyList(),
)

data class KnowledgeFtsConditionSelection(
    val conditionIndex: Int,
    val selectedPassageId: String?,
    val branchRank: Int?,
    val coreMatched: Boolean,
)

data class KnowledgeFtsStageTimings(
    val planMs: Double = 0.0,
    val sqlMs: Double = 0.0,
    val sourceLoadMs: Double = 0.0,
    val attachMs: Double = 0.0,
    val mergeMs: Double = 0.0,
)

data class KnowledgeFtsRunDiagnostics(
    val planKind: KnowledgeFtsPlanKind,
    val conditionCount: Int,
    val branches: List<KnowledgeFtsBranchDiagnostic>,
    val rawCandidateCount: Int,
    val uniqueCandidateCount: Int,
    val candidateCount: Int,
    val duplicateOccurrences: Int,
    val nearDuplicatesDropped: Int,
    val cutoffDropped: Int,
    val conditions: List<KnowledgeFtsConditionSelection>,
    val expanded: Boolean,
    val acceptedAliases: List<String>,
    val rejectedAliasCounts: Map<KnowledgeAliasRejectionReason, Int>,
    val relaxed: Boolean,
    val stageTimings: KnowledgeFtsStageTimings = KnowledgeFtsStageTimings(),
)

data class KnowledgeFtsMergedResult(
    val candidates: List<KnowledgePassageStoredHit>,
    val diagnostics: KnowledgeFtsRunDiagnostics,
)

/**
 * 合并纯 FTS 分支结果。
 *
 * 不比较不同子查询的原始 BM25 分值，只使用分支内排名做固定权重的排名汇总；
 * 多条件题在通过核心锚点校验后为每个条件保留一个保证位，避免一个主题占满 top-8。
 */
object KnowledgeFtsCoverageMerger {
    private const val RRF_K = 60.0
    private const val PRIMARY_WEIGHT = 1.0
    private const val CONDITION_WEIGHT = 1.0
    private const val ANCHOR_WEIGHT = 1.35
    private const val ACTION_WEIGHT = 1.20
    private const val PROXIMITY_WEIGHT = 1.35
    private const val EVENT_WEIGHT = 1.40
    private const val ALIAS_WEIGHT = 0.75

    private data class Occurrence(
        val branch: KnowledgeFtsBranchSpec,
        val rank: Int,
    )

    private data class Entry(
        val hit: KnowledgePassageStoredHit,
        val occurrences: MutableList<Occurrence>,
    ) {
        val bestRank: Int
            get() = occurrences.minOf { it.rank }
        val rankScore: Double
            get() {
                val values = occurrences.map { occurrence ->
                    weight(occurrence.branch.role) / (RRF_K + occurrence.rank)
                }
                val best = values.maxOrNull() ?: 0.0
                val corroboration = (values.sum() - best).coerceAtMost(best * 0.10)
                return best + corroboration
            }

        fun rerankScore(plan: KnowledgeFtsQueryPlan): Double {
            if (!plan.anchorPlan.enabled) return rankScore
            val subjects = plan.anchorPlan.subjects
            val matchedSubjects = subjects.count { subject -> subject in hit.original }
            val subjectBonus = when {
                subjects.isEmpty() || matchedSubjects == 0 -> 0.0
                matchedSubjects == subjects.size -> 0.0075
                else -> 0.004 * matchedSubjects / subjects.size
            }
            val cueBonus = if (plan.anchorPlan.aliasQuestion &&
                KnowledgeLexicalPlan.containsAliasCue(hit.original)
            ) {
                0.006
            } else {
                0.0
            }
            return rankScore + subjectBonus + cueBonus
        }
    }

    fun merge(
        plan: KnowledgeFtsQueryPlan,
        branchHits: List<KnowledgeFtsBranchHit>,
        includeBranchCandidates: Boolean = false,
        stageTimings: KnowledgeFtsStageTimings = KnowledgeFtsStageTimings(),
    ): KnowledgeFtsMergedResult {
        val entries = linkedMapOf<String, Entry>()
        var rawCount = 0
        val diagnostics = branchHits.map { result ->
            val limited = result.hits.take(result.branch.limit.coerceAtLeast(0))
            rawCount += limited.size
            val accepted = if ((result.branch.role == KnowledgeFtsBranchRole.CONDITION ||
                    result.branch.role == KnowledgeFtsBranchRole.ANCHOR ||
                    result.branch.role == KnowledgeFtsBranchRole.ACTION ||
                    result.branch.role == KnowledgeFtsBranchRole.PROXIMITY) &&
                result.branch.coreAnchors.isNotEmpty()
            ) {
                limited.filter { hit ->
                    matchesAnchors(
                        anchors = result.branch.coreAnchors,
                        hit = hit,
                        requireAll = result.branch.allAnchorsRequired,
                    )
                }
            } else {
                limited
            }
            val acceptedIds = accepted.mapTo(hashSetOf()) { it.passageId }
            accepted.forEachIndexed { index, hit ->
                if (hit.original.isBlank() || hit.chapterLength <= 0) return@forEachIndexed
                val entry = entries.getOrPut(hit.passageId) { Entry(hit, mutableListOf()) }
                entry.occurrences += Occurrence(result.branch, index + 1)
            }
            KnowledgeFtsBranchDiagnostic(
                id = result.branch.id,
                role = result.branch.role,
                conditionIndex = result.branch.conditionIndex,
                queryText = result.branch.queryText,
                limit = result.branch.limit,
                returned = limited.size,
                accepted = accepted.size,
                uniqueReturned = accepted.map { it.passageId }.distinct().size,
                elapsedMs = result.elapsedMs,
                rawCandidateIds = limited.map { it.passageId },
                acceptedCandidateIds = accepted.map { it.passageId },
                candidates = if (includeBranchCandidates) {
                    limited.mapIndexed { index, hit ->
                        KnowledgeFtsBranchCandidateDiagnostic(
                            rank = index + 1,
                            passageId = hit.passageId,
                            stableChapterId = hit.stableChapterId,
                            chapterIndex = hit.chapterIndex,
                            charStart = hit.charStart,
                            charEnd = hit.charEnd,
                            chapterLength = hit.chapterLength,
                            accepted = hit.passageId in acceptedIds,
                            original = hit.original,
                        )
                    }
                } else {
                    emptyList()
                },
            )
        }
        val entryOrder = compareByDescending<Entry> { it.rerankScore(plan) }
            .thenBy { it.bestRank }
            .thenBy { it.hit.chapterIndex }
            .thenBy { it.hit.charStart }
            .thenBy { it.hit.passageId }
        val baseOrdered = entries.values.sortedWith(
            entryOrder,
        )
        val conditionSelections = MutableList(plan.conditions.size) { index ->
            KnowledgeFtsConditionSelection(index, null, null, false)
        }
        val selected = linkedSetOf<Entry>()
        val nearDuplicateIds = linkedSetOf<String>()

        if (plan.conditions.size > 1) {
            val topEntries = selectCompoundTop(plan, baseOrdered, nearDuplicateIds)
            topEntries.forEach { selected += it }
            recordConditionSelections(plan, topEntries, conditionSelections)
        } else {
            val reserved = mutableListOf<Entry>()
            val anchorLeader = if (plan.conditions.size == 1 && plan.anchorPlan.relationQuestion) {
                val subjects = plan.anchorPlan.subjects
                baseOrdered
                    .asSequence()
                    .filter { entry ->
                        entry.occurrences.any { it.branch.role == KnowledgeFtsBranchRole.ANCHOR } &&
                            matchesAnchors(subjects, entry.hit, requireAll = subjects.size > 1)
                    }
                    .sortedWith(
                        compareBy<Entry> { entry ->
                            entry.occurrences
                                .filter { it.branch.role == KnowledgeFtsBranchRole.ANCHOR }
                                .minOf { it.rank }
                        }.thenByDescending { it.rerankScore(plan) }
                            .thenBy { it.hit.chapterIndex }
                            .thenBy { it.hit.charStart }
                            .thenBy { it.hit.passageId },
                    )
                    .firstOrNull()
                    ?.also { reserved += it }
            } else {
                null
            }
            if (plan.conditions.size == 1) {
                val condition = plan.conditions.single()
                val chosen = baseOrdered.firstOrNull { entry ->
                    matchesAnchors(condition.coreAnchors, entry.hit)
                }
                if (chosen != null) {
                    val rank = chosen.occurrences
                        .filter { it.branch.role == KnowledgeFtsBranchRole.PRIMARY }
                        .minOfOrNull { it.rank }
                    conditionSelections[0] = KnowledgeFtsConditionSelection(
                        conditionIndex = 0,
                        selectedPassageId = chosen.hit.passageId,
                        branchRank = rank,
                        coreMatched = true,
                    )
                }
            }

            if (anchorLeader != null) {
                val topEntries = linkedSetOf<Entry>()
                topEntries += anchorLeader
                val proximityOrder = baseOrdered
                    .mapNotNull { entry ->
                        entry.occurrences
                            .filter { it.branch.role == KnowledgeFtsBranchRole.PROXIMITY }
                            .minOfOrNull { it.rank }
                            ?.let { rank -> rank to entry }
                    }
                    .sortedWith(
                        compareBy<Pair<Int, Entry>> { it.first }
                            .thenBy { it.second.hit.chapterIndex }
                            .thenBy { it.second.hit.charStart }
                            .thenBy { it.second.hit.passageId },
                    )
                for ((_, entry) in proximityOrder) {
                    if (topEntries.size >= plan.resultLimit) break
                    if (entry === anchorLeader || topEntries.contains(entry)) continue
                    if (topEntries.any { existing -> nearDuplicate(existing.hit, entry.hit) }) {
                        nearDuplicateIds += entry.hit.passageId
                        continue
                    }
                    topEntries += entry
                }
                for (entry in baseOrdered) {
                    if (topEntries.size >= plan.resultLimit) break
                    if (topEntries.contains(entry)) continue
                    if (topEntries.any { existing -> nearDuplicate(existing.hit, entry.hit) }) {
                        nearDuplicateIds += entry.hit.passageId
                        continue
                    }
                    topEntries += entry
                }
                selected += topEntries
            } else {
                val topSet = linkedSetOf<Entry>()
                reserved.forEach { topSet += it }
                for (entry in baseOrdered) {
                    if (topSet.size >= plan.resultLimit) break
                    if (topSet.contains(entry)) continue
                    if (topSet.any { existing -> nearDuplicate(existing.hit, entry.hit) }) {
                        nearDuplicateIds += entry.hit.passageId
                        continue
                    }
                    topSet += entry
                }
                topSet.sortedWith(entryOrder).forEach { selected += it }
            }
        }

        for (entry in baseOrdered) {
            if (selected.size >= plan.candidateDepth) break
            if (selected.contains(entry)) continue
            if (selected.any { existing -> nearDuplicate(existing.hit, entry.hit) }) {
                nearDuplicateIds += entry.hit.passageId
                continue
            }
            selected += entry
        }
        val nearDropped = nearDuplicateIds.size
        val candidates = selected.take(plan.candidateDepth).map { it.hit }
        val cutoffDropped = (entries.size - nearDropped - candidates.size).coerceAtLeast(0)
        val rejectedAliasCounts = plan.aliasPlan?.rejectionCounts.orEmpty()
        return KnowledgeFtsMergedResult(
            candidates = candidates,
            diagnostics = KnowledgeFtsRunDiagnostics(
                planKind = plan.kind,
                conditionCount = plan.conditions.size,
                branches = diagnostics,
                rawCandidateCount = rawCount,
                uniqueCandidateCount = entries.size,
                candidateCount = candidates.size,
                duplicateOccurrences = (rawCount - entries.size).coerceAtLeast(0),
                nearDuplicatesDropped = nearDropped,
                cutoffDropped = cutoffDropped,
                conditions = conditionSelections,
                expanded = plan.expanded,
                acceptedAliases = plan.aliasPlan?.acceptedAliases.orEmpty(),
                rejectedAliasCounts = rejectedAliasCounts,
                relaxed = plan.relaxed,
                stageTimings = stageTimings,
            ),
        )
    }

    private fun selectCompoundTop(
        plan: KnowledgeFtsQueryPlan,
        baseOrdered: List<Entry>,
        nearDuplicateIds: MutableSet<String>,
    ): List<Entry> {
        val queues = plan.conditions.associate { condition ->
            condition.index to baseOrdered
                .filter { entry -> entry.coversCondition(condition.index) }
                .sortedWith(
                    compareByDescending<Entry> { entry ->
                        entry.conditionSpecificity(condition.index)
                    }.thenByDescending { entry ->
                        entry.conditionAnchorMatchCount(condition)
                    }.thenByDescending { it.rerankScore(plan) }
                        .thenBy { it.bestRank }
                        .thenBy { it.hit.chapterIndex }
                        .thenBy { it.hit.charStart }
                        .thenBy { it.hit.passageId },
                )
        }
        val cursors = plan.conditions.associate { it.index to 0 }.toMutableMap()
        val byCondition = plan.conditions.associate {
            it.index to mutableListOf<Entry>()
        }.toMutableMap()
        val selected = linkedSetOf<Entry>()
        val slotsPerCondition = (plan.resultLimit / plan.conditions.size).coerceAtLeast(1)

        for (slot in 0 until slotsPerCondition) {
            for (condition in plan.conditions) {
                if (selected.size >= plan.resultLimit) break
                val queue = queues[condition.index].orEmpty()
                var cursor = cursors[condition.index] ?: 0
                var fallback: Pair<Int, Entry>? = null
                var chosen: Pair<Int, Entry>? = null
                while (cursor < queue.size) {
                    val candidate = queue[cursor]
                    val nearSelected = selected.any { nearDuplicate(it.hit, candidate.hit) }
                    val nearCondition = byCondition[condition.index]
                        .orEmpty()
                        .any { nearDuplicate(it.hit, candidate.hit) }
                    if (nearSelected || nearCondition) {
                        if (nearSelected) nearDuplicateIds += candidate.hit.passageId
                        cursor++
                        continue
                    }
                    val otherChapters = if (plan.requireDistinctChapters) {
                        byCondition
                            .filterKeys { it != condition.index }
                            .values
                            .flatten()
                            .mapTo(hashSetOf()) { it.hit.chapterIndex }
                    } else {
                        emptySet()
                    }
                    if (otherChapters.isNotEmpty() &&
                        candidate.hit.chapterIndex in otherChapters
                    ) {
                        if (fallback == null) fallback = cursor to candidate
                        cursor++
                        continue
                    }
                    chosen = cursor to candidate
                    break
                }
                val picked = chosen ?: fallback
                if (picked == null) {
                    cursors[condition.index] = cursor
                    continue
                }
                cursors[condition.index] = picked.first + 1
                selected += picked.second
                byCondition.getValue(condition.index) += picked.second
            }
        }
        for (entry in baseOrdered) {
            if (selected.size >= plan.resultLimit) break
            if (selected.contains(entry)) continue
            if (selected.any { existing -> nearDuplicate(existing.hit, entry.hit) }) {
                nearDuplicateIds += entry.hit.passageId
                continue
            }
            selected += entry
        }
        return selected.toList()
    }

    private fun recordConditionSelections(
        plan: KnowledgeFtsQueryPlan,
        topEntries: List<Entry>,
        selections: MutableList<KnowledgeFtsConditionSelection>,
    ) {
        for (entry in topEntries) {
            for (condition in plan.conditions) {
                if (selections[condition.index].selectedPassageId != null) continue
                val occurrence = entry.occurrences
                    .asSequence()
                    .filter {
                        it.branch.conditionIndex == condition.index &&
                            occurrenceCoversCondition(it, entry.hit, condition.index)
                    }
                    .minByOrNull { it.rank }
                    ?: continue
                selections[condition.index] = KnowledgeFtsConditionSelection(
                    conditionIndex = condition.index,
                    selectedPassageId = entry.hit.passageId,
                    branchRank = occurrence.rank,
                    coreMatched = true,
                )
            }
        }
    }

    private fun Entry.coversCondition(conditionIndex: Int): Boolean =
        occurrences.any { occurrence ->
            occurrenceCoversCondition(occurrence, hit, conditionIndex)
        }

    private fun occurrenceCoversCondition(
        occurrence: Occurrence,
        hit: KnowledgePassageStoredHit,
        conditionIndex: Int,
    ): Boolean {
        if (occurrence.branch.conditionIndex != conditionIndex) return false
        return when (occurrence.branch.role) {
            KnowledgeFtsBranchRole.EVENT -> true
            KnowledgeFtsBranchRole.CONDITION,
            KnowledgeFtsBranchRole.ANCHOR,
            KnowledgeFtsBranchRole.ACTION,
            KnowledgeFtsBranchRole.PROXIMITY -> matchesCore(occurrence.branch, hit)
            else -> false
        }
    }

    private fun Entry.conditionSpecificity(conditionIndex: Int): Int {
        val roles = occurrences
            .filter { it.branch.conditionIndex == conditionIndex }
            .mapTo(hashSetOf()) { it.branch.role }
        return when {
            KnowledgeFtsBranchRole.EVENT in roles -> 4
            KnowledgeFtsBranchRole.ACTION in roles -> 3
            KnowledgeFtsBranchRole.CONDITION in roles ||
                KnowledgeFtsBranchRole.PROXIMITY in roles -> 2
            KnowledgeFtsBranchRole.ANCHOR in roles -> 1
            else -> 0
        }
    }

    private fun Entry.conditionAnchorMatchCount(condition: KnowledgeFtsConditionSpec): Int {
        val subjects = condition.anchorPlan.subjects
        val subjectMatches = if (subjects.isNotEmpty()) {
            subjects.count { it in hit.original } * 10
        } else {
            occurrences
            .filter { occurrence ->
                (occurrence.branch.role == KnowledgeFtsBranchRole.EVENT ||
                    occurrence.branch.role == KnowledgeFtsBranchRole.CONDITION ||
                    occurrence.branch.role == KnowledgeFtsBranchRole.ANCHOR ||
                    occurrence.branch.role == KnowledgeFtsBranchRole.ACTION ||
                    occurrence.branch.role == KnowledgeFtsBranchRole.PROXIMITY) &&
                    occurrence.branch.conditionIndex == condition.index
            }
            .maxOfOrNull { occurrence ->
                occurrence.branch.coreAnchors.distinct().count { it in hit.original }
            } ?: 0
        }
        return subjectMatches + condition.coreAnchors.distinct().count { it in hit.original }
    }

    private fun matchesCore(branch: KnowledgeFtsBranchSpec, hit: KnowledgePassageStoredHit): Boolean =
        matchesAnchors(
            anchors = branch.coreAnchors,
            hit = hit,
            requireAll = branch.allAnchorsRequired,
        )

    private fun matchesAnchors(
        anchors: List<String>,
        hit: KnowledgePassageStoredHit,
        requireAll: Boolean = false,
    ): Boolean = anchors.isEmpty() || if (requireAll) {
        anchors.all { it in hit.original }
    } else {
        anchors.any { it in hit.original }
    }

    private fun weight(role: KnowledgeFtsBranchRole): Double = when (role) {
        KnowledgeFtsBranchRole.PRIMARY -> PRIMARY_WEIGHT
        KnowledgeFtsBranchRole.CONDITION -> CONDITION_WEIGHT
        KnowledgeFtsBranchRole.ANCHOR -> ANCHOR_WEIGHT
        KnowledgeFtsBranchRole.ACTION -> ACTION_WEIGHT
        KnowledgeFtsBranchRole.PROXIMITY -> PROXIMITY_WEIGHT
        KnowledgeFtsBranchRole.EVENT -> EVENT_WEIGHT
        KnowledgeFtsBranchRole.ALIAS -> ALIAS_WEIGHT
    }

    private fun nearDuplicate(
        left: KnowledgePassageStoredHit,
        right: KnowledgePassageStoredHit,
    ): Boolean {
        if (left.passageId == right.passageId) return true
        if (left.stableChapterId != right.stableChapterId) return false
        if (left.original.isNotBlank() && left.original == right.original) return true
        val leftLength = left.charEnd - left.charStart
        val rightLength = right.charEnd - right.charStart
        if (leftLength <= 0 || rightLength <= 0) return false
        val overlap = minOf(left.charEnd, right.charEnd) - maxOf(left.charStart, right.charStart)
        return overlap > minOf(leftLength, rightLength) * 0.8
    }
}
