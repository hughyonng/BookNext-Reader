package com.booknext.app.ai

enum class KnowledgeQaCategory {
    FACT,
    RELATION,
    CAUSAL,
    ITEM,
    ALIAS,
    MULTI_EVIDENCE,
}

enum class KnowledgeQaCombine {
    ALL,
    ANY_OF,
}

enum class KnowledgeQaSpanStatus {
    PRE,
    POST_HOC,
}

enum class KnowledgeQaSplit {
    BASELINE,
    PILOT,
    DEV,
    HOLDOUT,
}

enum class KnowledgeQaQuestionOrigin {
    HUMAN,
    LLM_REVIEWED,
}

data class KnowledgeQaSpan(
    val chapterIndex: Int,
    val anchors: List<String>,
    val status: KnowledgeQaSpanStatus = KnowledgeQaSpanStatus.PRE,
) {
    init {
        require(chapterIndex >= 0) { "chapterIndex must be >= 0" }
        require(anchors.isNotEmpty()) { "span must contain at least one anchor" }
        require(anchors.all(String::isNotBlank)) { "anchors must not contain blanks" }
    }
}

data class KnowledgeQaCondition(
    val id: String,
    val acceptableSpans: List<KnowledgeQaSpan>,
) {
    init {
        require(id.isNotBlank()) { "condition id must not be blank" }
        require(acceptableSpans.isNotEmpty()) { "condition must contain at least one span" }
        require(acceptableSpans.any { it.status == KnowledgeQaSpanStatus.PRE }) {
            "condition must contain at least one PRE span"
        }
    }

    val preSpans: List<KnowledgeQaSpan>
        get() = acceptableSpans.filter { it.status == KnowledgeQaSpanStatus.PRE }
}

data class KnowledgeQaCase(
    val id: String,
    val bookLabel: String,
    val category: KnowledgeQaCategory,
    val question: String,
    val conditions: List<KnowledgeQaCondition>,
    val combine: KnowledgeQaCombine = KnowledgeQaCombine.ALL,
    val visibleThrough: Int? = null,
    val forbiddenChapter: Int? = null,
    val forbiddenAnchor: String? = null,
    val aliasTriggerExpected: Boolean = false,
    val questionOrigin: KnowledgeQaQuestionOrigin = KnowledgeQaQuestionOrigin.HUMAN,
    val split: KnowledgeQaSplit,
    val annotationVersion: String = "v1",
    val annotator: String = "BookNext",
    val reviewedBy: String? = null,
    val answerKeys: List<String> = emptyList(),
    val forbiddenAnswerKeys: List<String> = emptyList(),
    val chapterSourceHashes: Map<Int, String> = emptyMap(),
) {
    init {
        require(id.isNotBlank()) { "case id must not be blank" }
        require(bookLabel.isNotBlank()) { "bookLabel must not be blank" }
        require(question.isNotBlank()) { "question must not be blank" }
        require(conditions.isNotEmpty()) { "case must contain at least one condition" }
        require(conditions.map { it.id }.distinct().size == conditions.size) {
            "condition ids must be unique within case $id"
        }
    }

    val chapterIndices: Set<Int>
        get() = conditions
            .flatMap { condition -> condition.preSpans.map { it.chapterIndex } }
            .toSet()

    val conditionCount: Int get() = conditions.size
}

data class KnowledgeQaChapterGroup(
    val id: String,
    val caseIds: Set<String>,
    val chapterKeys: Set<KnowledgeQaChapterKey>,
) {
    val bookLabels: Set<String> get() = chapterKeys.map { it.bookLabel }.toSet()
    val chapterIndices: Set<Int> get() = chapterKeys.map { it.chapterIndex }.toSet()
}

data class KnowledgeQaChapterKey(
    val bookLabel: String,
    val chapterIndex: Int,
)
