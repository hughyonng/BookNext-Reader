package com.booknext.app.ai

/**
 * 防止事件精炼把明确的状态变化误删。
 *
 * 该保护层不设置事件数量目标，只保留文本或证据中含有高置信状态变化信号的候选。
 */
object KnowledgeEventRecallGuard {
    private val strongSignals = Regex(
        """我叫|名叫|姓萧|改名|从今而后|身份|圣使|解药|绳索|退兵|拓片|遗文""",
    )

    private val irreversibleAndRelationshipSignals = Regex(
        """死亡|死于非命|杀死|自刎|气绝|圆寂|投崖|背叛|决裂|结盟|婚约""",
    )

    private val plotResourceSignals = Regex(
        """拜上|英雄帖|绝交酒|聚贤庄|带头大哥|段正淳|父母之仇|报此大仇""",
    )

    fun retain(candidates: List<KnowledgeEvidenceCandidate>): List<KnowledgeEvidenceCandidate> =
        candidates.filter { candidate ->
            val text = candidate.text + "\u0000" + candidate.quote
            (
                strongSignals.containsMatchIn(text) ||
                    irreversibleAndRelationshipSignals.containsMatchIn(text) ||
                    plotResourceSignals.containsMatchIn(text)
                ) &&
                !KnowledgeGoldenEvaluation.isLikelyMicroAction(
                    candidate.text,
                    candidate.participants,
                )
        }
}
