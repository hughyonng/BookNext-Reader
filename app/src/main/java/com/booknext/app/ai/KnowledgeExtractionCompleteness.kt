package com.booknext.app.ai

/**
 * 一次分章抽取在单章层面的完成度。
 *
 * 这不是业务内容质量评分，而是回答一个更基础的问题：这次协议输出是否完整、
 * 是否因截断或格式问题只拿到一部分，以及能否据此把章节计入完成进度。
 */
enum class KnowledgeExtractionCompletion {
    COMPLETE,
    PARTIAL,
    INVALID,
    EMPTY_CONFIRMED,
}

data class KnowledgeChapterExtractionState(
    val status: KnowledgeExtractionCompletion,
    val issues: List<String> = emptyList(),
) {
    val countsAsComplete: Boolean
        get() = status == KnowledgeExtractionCompletion.COMPLETE ||
            status == KnowledgeExtractionCompletion.EMPTY_CONFIRMED
}
