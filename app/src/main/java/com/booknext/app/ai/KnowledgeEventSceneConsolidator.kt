package com.booknext.app.ai

/**
 * 合并同一场景内描述同一叙事结果的碎片，不按数量截断。
 *
 * 只有参与者高度重合、证据相邻且状态变化类别一致时才合并。不同数字、
 * 不同结局类别或仅共享主角的事件会保持独立，避免牺牲核心事件召回。
 */
object KnowledgeEventSceneConsolidator {
    private const val MAX_EVIDENCE_GAP = 180
    private const val MIN_TEXT_SIMILARITY = 0.35

    private enum class OutcomeCategory {
        RELATION,
        COGNITION,
        RESOURCE,
        STATUS,
        GOAL,
        LOCATION,
    }

    private val categorySignals = mapOf(
        OutcomeCategory.RELATION to Regex(
            """结盟|背叛|决裂|结仇|婚约|成亲|拜师|收徒|认亲""",
        ),
        OutcomeCategory.COGNITION to Regex(
            """发现|得知|认出|明白|怀疑|秘密|线索|身份|揭露|承认""",
        ),
        OutcomeCategory.RESOURCE to Regex(
            """获得|失去|交给|赠予|赠送|抢走|夺走|偷走|藏起|毁掉|解药|信物|拓片""",
        ),
        OutcomeCategory.STATUS to Regex(
            """死亡|杀死|自刎|气绝|圆寂|受伤|昏迷|囚禁|获救|逃脱|没有呼吸|抱尸""",
        ),
        OutcomeCategory.GOAL to Regex(
            """决定|答应|同意|拒绝|命令|要求|计划|退兵|放弃|改变主意""",
        ),
        OutcomeCategory.LOCATION to Regex(
            """离开|返回|到达|前往|封锁|迁移""",
        ),
    )

    fun consolidate(events: List<KnowledgeEvidenceCandidate>): List<KnowledgeEvidenceCandidate> {
        if (events.size < 2) return events
        val sorted = events.sortedWith(
            compareBy<KnowledgeEvidenceCandidate> { it.charStart }.thenBy { it.charEnd },
        )
        val merged = ArrayList<KnowledgeEvidenceCandidate>()
        sorted.forEach { event ->
            val previous = merged.lastOrNull()
            if (previous != null && canMerge(previous, event)) {
                merged[merged.lastIndex] = merge(previous, event)
            } else {
                merged += event
            }
        }
        return merged
    }

    private fun canMerge(
        left: KnowledgeEvidenceCandidate,
        right: KnowledgeEvidenceCandidate,
    ): Boolean {
        val overlap = participantOverlap(left, right)
        if (overlap < 2 && !sameSingleParticipant(left, right)) return false
        val gap = (right.charStart - left.charEnd).coerceAtLeast(0)
        if (gap > MAX_EVIDENCE_GAP) return false
        if (hasConflictingNumbers(left.text + right.text)) return false
        val leftCategories = categories(left)
        val rightCategories = categories(right)
        if (leftCategories.isNotEmpty() && rightCategories.isNotEmpty()) {
            return leftCategories.any { it in rightCategories }
        }
        return textSimilarity(left.text, right.text) >= MIN_TEXT_SIMILARITY
    }

    private fun merge(
        left: KnowledgeEvidenceCandidate,
        right: KnowledgeEvidenceCandidate,
    ): KnowledgeEvidenceCandidate {
        val preferred = when {
            right.quote.length > left.quote.length -> right
            right.text.length > left.text.length -> right
            else -> left
        }
        return preferred.copy(
            participants = (left.participants + right.participants)
                .distinctBy(ChapterIdentityPlanner::normalizeForIdentity),
            eventType = strongerType(left.eventType, right.eventType),
            importance = strongerImportance(left.importance, right.importance),
            actorMention = left.actorMention.ifBlank { right.actorMention },
            patientMention = left.patientMention.ifBlank { right.patientMention },
        )
    }

    private fun categories(event: KnowledgeEvidenceCandidate): Set<OutcomeCategory> {
        val text = event.text + "\u0000" + event.quote
        return categorySignals
            .filterValues { it.containsMatchIn(text) }
            .keys
    }

    private fun participantOverlap(
        left: KnowledgeEvidenceCandidate,
        right: KnowledgeEvidenceCandidate,
    ): Int = left.participants
        .map(ChapterIdentityPlanner::normalizeForIdentity)
        .filter(String::isNotBlank)
        .toSet()
        .intersect(
            right.participants
                .map(ChapterIdentityPlanner::normalizeForIdentity)
                .filter(String::isNotBlank)
                .toSet(),
        )
        .size

    private fun sameSingleParticipant(
        left: KnowledgeEvidenceCandidate,
        right: KnowledgeEvidenceCandidate,
    ): Boolean = left.participants.size == 1 &&
        right.participants.size == 1 &&
        participantOverlap(left, right) == 1

    private fun hasConflictingNumbers(text: String): Boolean =
        Regex("""第?[0-9一二三四五六七八九十百千万]+""")
            .findAll(text)
            .map { it.value }
            .distinct()
            .count() > 1

    private fun textSimilarity(left: String, right: String): Double {
        val leftGrams = bigrams(ChapterIdentityPlanner.normalizeForIdentity(left))
        val rightGrams = bigrams(ChapterIdentityPlanner.normalizeForIdentity(right))
        if (leftGrams.isEmpty() || rightGrams.isEmpty()) return 0.0
        return leftGrams.intersect(rightGrams).size.toDouble() /
            leftGrams.union(rightGrams).size.toDouble()
    }

    private fun bigrams(text: String): Set<String> {
        if (text.length < 2) return emptySet()
        return (0 until text.length - 1).mapTo(HashSet()) { text.substring(it, it + 2) }
    }

    private fun strongerType(left: String, right: String): String {
        val priority = listOf("state_change", "discovery", "conflict", "action", "dialogue", "travel")
        return listOf(left.lowercase(), right.lowercase()).minByOrNull { value ->
            priority.indexOf(value).takeIf { it >= 0 } ?: priority.size
        } ?: left
    }

    private fun strongerImportance(left: String, right: String): String {
        fun score(value: String) = when (value.uppercase()) {
            "HIGH", "KEY" -> 3
            "MEDIUM", "NORMAL" -> 2
            "LOW", "MINOR" -> 1
            else -> 0
        }
        return if (score(left) >= score(right)) left else right
    }
}
