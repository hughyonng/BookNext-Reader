package com.booknext.app.ai

/**
 * 使用事件证据的实际字符位置检测章节尾部是否出现疑似漏抽。
 *
 * 该策略只决定是否需要对尾部做一次定向复核，不直接删除事件或宣告抽取失败。
 * 长段景物、动作和环境描写可以没有事件，因此只有尾部足够长且句中存在明确
 * 状态变化线索时才标记为疑似漏抽。
 */
object KnowledgeEventCoveragePolicy {
    private const val MIN_TAIL_CHARS = 2_000
    private const val MIN_TAIL_SENTENCES = 4

    private val narrativeChangeMarkers = Regex(
        """发现|得知|决定|答应|同意|拒绝|改变计划|提出|要求|命令|宣布|揭露|承认|认出""",
    )

    private val possessionAndMovementMarkers = Regex(
        """交给|赠予|赠送|抢走|偷走|夺走|藏起|毁掉|杀死|救下|受伤|死亡""",
    )

    private val relationshipAndSituationMarkers = Regex(
        """结盟|背叛|决裂|婚事|成亲|身份暴露|获得权力|失去地位|囚禁|封锁|离开|返回""",
    )

    data class Decision(
        val covered: Boolean,
        val explicitEmpty: Boolean,
        val lastEventEnd: Int,
        val tailChars: Int,
        val tailStartSentenceId: Int?,
        val tailEndSentenceId: Int?,
        val tailSentenceCount: Int,
        val narrativeSignalSentenceIds: List<Int>,
        val reason: String?,
    )

    fun evaluate(
        source: String,
        events: List<KnowledgeEvidenceCandidate>,
        explicitEmpty: Boolean = false,
    ): Decision {
        val safeLength = source.length
        val lastEventEnd = events
            .asSequence()
            .map { it.charEnd }
            .filter { it > 0L }
            .maxOrNull()
            ?.coerceAtMost(safeLength.toLong())
            ?.toInt()
            ?: 0
        val tailChars = (safeLength - lastEventEnd).coerceAtLeast(0)
        val tailSentences = KnowledgeSentenceIndex.split(source)
            .filter { it.end > lastEventEnd }
        val narrativeSentenceIds = tailSentences
            .filter { hasNarrativeSignal(it.text) }
            .map { it.id }
        val suspicious = tailChars >= MIN_TAIL_CHARS &&
            tailSentences.size >= MIN_TAIL_SENTENCES &&
            narrativeSentenceIds.isNotEmpty()

        val reason = when {
            !suspicious -> null
            explicitEmpty && events.isEmpty() ->
                "章节显式声明无事件，但尾部仍有较长的状态变化候选"
            else ->
                "最后一个事件之后仍有较长的状态变化候选，疑似未读到尾部事件"
        }
        return Decision(
            covered = !suspicious,
            explicitEmpty = explicitEmpty,
            lastEventEnd = lastEventEnd,
            tailChars = tailChars,
            tailStartSentenceId = tailSentences.firstOrNull()?.id,
            tailEndSentenceId = tailSentences.lastOrNull()?.id,
            tailSentenceCount = tailSentences.size,
            narrativeSignalSentenceIds = narrativeSentenceIds,
            reason = reason,
        )
    }

    private fun hasNarrativeSignal(text: String): Boolean =
        narrativeChangeMarkers.containsMatchIn(text) ||
            possessionAndMovementMarkers.containsMatchIn(text) ||
            relationshipAndSituationMarkers.containsMatchIn(text)
}
