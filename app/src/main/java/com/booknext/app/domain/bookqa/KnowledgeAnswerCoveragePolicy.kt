package com.booknext.app.domain.bookqa

data class KnowledgeAnswerCoverage(
    val knowledgeComplete: Boolean,
    val allowModelSupplement: Boolean,
)

/**
 * 决定书籍问答是否需要允许通用模型补充。
 *
 * 知识库完整且本次有命中的材料时保持严格知识库回答；知识库未完成，或者完整但
 * 本次没有检索到任何可用材料时，允许模型补充并明确标注来源，避免把“资料没命中”
 * 误变成拒绝回答。
 */
object KnowledgeAnswerCoveragePolicy {
    fun evaluate(
        doneChapters: Int,
        totalChapters: Int,
        retrievedEvidenceCount: Int,
    ): KnowledgeAnswerCoverage {
        val total = totalChapters.coerceAtLeast(1)
        val done = doneChapters.coerceIn(0, total)
        val complete = done >= total
        return KnowledgeAnswerCoverage(
            knowledgeComplete = complete,
            allowModelSupplement = !complete || retrievedEvidenceCount <= 0,
        )
    }
}
