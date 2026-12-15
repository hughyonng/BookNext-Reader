package com.booknext.app.ai

/** 自动结果只报告可观测的匹配。语义支持和点击落点需要单独复核。 */
data class KnowledgeConditionReview(
    val extractedCorrectly: Boolean? = null,
    val linkedCorrectly: Boolean? = null,
    val answeredCorrectly: Boolean? = null,
    val citationSupportsClaim: Boolean? = null,
    val jumpCoversSentence: Boolean? = null,
)

data class KnowledgeConditionTrace(
    val conditionId: String,
    val visibleOriginal: Boolean?,
    val extractedEvidenceIds: Set<String>,
    val linkedEventIds: Set<String>,
    val knowledgeRank: Int?,
    val passageRank: Int?,
    val sentNumbers: List<Int>?,
    val explicitCitations: List<Int>?,
    val review: KnowledgeConditionReview,
) {
    val firstObservedFailure: String?
        get() = when {
            visibleOriginal == false -> "原文范围"
            review.extractedCorrectly == false -> "抽取"
            review.linkedCorrectly == false -> "关联"
            knowledgeRank == null && passageRank == null && sentNumbers?.isNotEmpty() != true -> "检索未命中标注"
            sentNumbers?.isEmpty() == true -> "实发摘录未命中标注"
            review.answeredCorrectly == false -> "回答"
            review.citationSupportsClaim == false -> "引用支持"
            review.jumpCoversSentence == false -> "回跳"
            else -> null
        }

    companion object {
        fun inspect(input: KnowledgeQaEvaluationInput, condition: KnowledgeQaCondition): KnowledgeConditionTrace {
            val byIndex = input.chapters.associateBy { it.index }
            fun matches(index: Int, text: String) = condition.preSpans.any {
                it.chapterIndex == index && it.anchors.any(text::contains) && input.snapshot.scope.allows(index)
            }
            val available = condition.preSpans.mapNotNull { byIndex[it.chapterIndex] }
            val visible = when {
                available.any { matches(it.index, it.text) } -> true
                available.size == condition.preSpans.size -> false
                else -> null
            }
            val evidence = input.snapshot.evidence.filter { matches(it.chapterIndex, it.quoteText) }
                .mapTo(hashSetOf()) { it.evidenceId }
            val events = input.snapshot.eventSources.filter { it.evidenceId in evidence }
                .mapTo(hashSetOf()) { it.eventId }
            val graph = input.knowledgeHits.indexOfFirst { it.evidenceId in evidence }
            val passage = input.productionPassageResult.hits.indexOfFirst { matches(it.chapterIndex, it.quote) }
            val sent = input.sent?.let { material ->
                val prompt = material.messages.lastOrNull { it.role == "user" }?.content.orEmpty()
                material.excerpts.mapIndexedNotNull { i, row ->
                    val n = i + 1
                    val source = byIndex[row.chapter]?.text ?: return@mapIndexedNotNull null
                    n.takeIf { matches(row.chapter, row.text) && source.startsWith(row.text, row.start) &&
                        ReadPrompts.excerptLine(n, row) in prompt }
                }
            }
            val cited = input.answer?.let { result ->
                if (result.citesAreRefs) emptyList() else result.citations.map { it.n }.filter { n ->
                    sent?.contains(n) == true && result.excerpts.getOrNull(n - 1) == input.sent.excerpts.getOrNull(n - 1)
                }
            }
            return KnowledgeConditionTrace(condition.id, visible, evidence, events,
                (graph + 1).takeIf { it > 0 }, (passage + 1).takeIf { it > 0 }, sent, cited,
                input.reviews[condition.id] ?: KnowledgeConditionReview())
        }
    }
}
