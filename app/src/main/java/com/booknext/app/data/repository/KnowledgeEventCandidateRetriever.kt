package com.booknext.app.data.repository

import com.booknext.app.data.local.db.KnowledgeQueryBuilder

internal data class KnowledgeEventEvidenceSpan(
    val evidenceId: String,
    val chapterIndex: Int,
    val charStart: Int,
    val charEnd: Int,
)

internal data class KnowledgeEventBranchRequest(
    val branch: KnowledgeFtsBranchSpec,
    val evidence: List<KnowledgeEventEvidenceSpan>,
)

/**
 * 把“说了什么/去了哪里/发生了什么冲突”等通用问法映射到已有事件类型，
 * 再用参与者与显式章节约束找到事件证据。这里只做原文候选发现，不把事件摘要当答案。
 */
internal object KnowledgeEventCandidateRetriever {
    private val causalQuestion = listOf("为什么", "为何", "原因")

    fun branches(
        snapshot: KnowledgeSnapshot,
        plan: KnowledgeFtsQueryPlan,
        maxEvidencePerCondition: Int = 48,
    ): List<KnowledgeEventBranchRequest> {
        if (plan.kind == KnowledgeFtsPlanKind.SHORT_QUOTE ||
            plan.anchorPlan.aliasQuestion ||
            plan.anchorPlan.relationQuestion ||
            causalQuestion.any { it in plan.originalQuery }
        ) {
            return emptyList()
        }
        val participantsByEvent = snapshot.eventParticipants.groupBy { it.eventId }
        val sourcesByEvent = snapshot.eventSources
            .groupBy { it.eventId }
            .mapValues { (_, rows) -> rows.sortedBy { it.sequence } }
        val evidenceById = snapshot.evidence.associateBy { it.evidenceId }
        val nameOwners = linkedMapOf<String, MutableSet<String>>()
        snapshot.entities.forEach { entity ->
            if (entity.canonicalName.length >= 2) {
                nameOwners.getOrPut(entity.canonicalName) { linkedSetOf() } += entity.entityId
            }
        }
        snapshot.aliases.forEach { alias ->
            if (alias.aliasText.length >= 2) {
                nameOwners.getOrPut(alias.aliasText) { linkedSetOf() } += alias.entityId
            }
        }
        return plan.conditions.mapNotNull { condition ->
            val conditionText = (condition.anchorPlan.subjects + condition.text)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" ")
            val eventType = eventTypeFor(conditionText) ?: return@mapNotNull null
            val subjectIds = matchedEntityIds(conditionText, nameOwners)
            if (subjectIds.isEmpty()) return@mapNotNull null
            val fixedChapter = fixedChapterFor(plan, condition.index)
            val terms = KnowledgeQueryBuilder.queryTerms(conditionText).distinct()
            val rankedEvents = snapshot.events
                .asSequence()
                .filter { it.eventType == eventType }
                .filter { event ->
                    val sources = sourcesByEvent[event.eventId].orEmpty()
                    sources.isNotEmpty() &&
                        (fixedChapter == null || sources.any { it.chapterIndex == fixedChapter })
                }
                .mapNotNull { event ->
                    val overlap = participantsByEvent[event.eventId]
                        .orEmpty()
                        .count { it.entityId in subjectIds }
                    if (overlap == 0) return@mapNotNull null
                    val text = listOf(event.title, event.description, event.cause, event.result)
                        .filter { it.isNotBlank() }
                        .joinToString(" ")
                    val tokenScore = terms.count { it in text }
                    event to (overlap * 100 + tokenScore * 5)
                }
                .sortedWith(
                    compareByDescending<Pair<com.booknext.app.data.local.db.KnowledgeEventEntity, Int>> { it.second }
                        .thenBy { it.first.eventId },
                )
                .map { it.first }
                .toList()
            val evidence = linkedMapOf<String, KnowledgeEventEvidenceSpan>()
            for (event in rankedEvents) {
                for (source in sourcesByEvent[event.eventId].orEmpty()) {
                    if (fixedChapter != null && source.chapterIndex != fixedChapter) continue
                    val row = evidenceById[source.evidenceId] ?: continue
                    if (row.chapterIndex > snapshot.scope.maxVisibleChapterIndex) continue
                    val start = row.charStart.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    val end = row.charEnd.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    if (start < 0 || end <= start) continue
                    evidence.putIfAbsent(
                        row.evidenceId,
                        KnowledgeEventEvidenceSpan(row.evidenceId, row.chapterIndex, start, end),
                    )
                    if (evidence.size >= maxEvidencePerCondition) break
                }
                if (evidence.size >= maxEvidencePerCondition) break
            }
            if (evidence.isEmpty()) return@mapNotNull null
            KnowledgeEventBranchRequest(
                branch = KnowledgeFtsBranchSpec(
                    id = "event-${condition.index}",
                    role = KnowledgeFtsBranchRole.EVENT,
                    queryText = conditionText,
                    matchExpression = "EVENT:$eventType",
                    limit = evidence.size,
                    conditionIndex = condition.index,
                    coreAnchors = condition.anchorPlan.subjects,
                    fixedChapterIndex = fixedChapter,
                ),
                evidence = evidence.values.toList(),
            )
        }
    }

    private fun eventTypeFor(text: String): String? = when {
        "冲突" in text -> "CONFLICT"
        "变化" in text || "经历" in text -> "STATE_CHANGE"
        listOf("谈", "说", "问", "回答", "解释", "提醒", "倾诉", "讲").any { it in text } -> "DIALOGUE"
        listOf("发现", "看见", "察觉", "明白", "知道").any { it in text } -> "DISCOVERY"
        listOf("去了哪里", "去哪里", "到哪", "前往", "离开", "回到").any { it in text } -> "TRAVEL"
        listOf("做了什么", "做什么", "干了什么", "干什么").any { it in text } -> "ACTION"
        else -> null
    }

    private fun fixedChapterFor(plan: KnowledgeFtsQueryPlan, conditionIndex: Int): Int? {
        if (plan.conditions.size == 1) {
            return plan.branches
                .mapNotNull { it.fixedChapterIndex }
                .distinct()
                .singleOrNull()
        }
        return plan.branches
            .firstOrNull {
                it.role == KnowledgeFtsBranchRole.CONDITION &&
                    it.conditionIndex == conditionIndex &&
                    it.fixedChapterIndex != null
            }
            ?.fixedChapterIndex
    }

    private fun matchedEntityIds(
        text: String,
        owners: Map<String, Set<String>>,
    ): Set<String> {
        val result = linkedSetOf<String>()
        owners.entries
            .filter { (name, _) -> name in text }
            .sortedByDescending { it.key.length }
            .forEach { (_, entityIds) -> result += entityIds }
        return result
    }
}
