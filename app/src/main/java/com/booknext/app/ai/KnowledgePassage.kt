package com.booknext.app.ai

data class KnowledgePassage(
    val passageId: String,
    val bookId: String,
    val stableChapterId: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val sourceKind: KnowledgeChapterSourceKind,
    val sourceHref: String,
    val passageIndex: Int,
    val charStart: Int,
    val charEnd: Int,
    val contentHash: String,
    val text: String,
)

data class KnowledgePassageHit(
    val passageId: String,
    val bookId: String,
    val stableChapterId: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val sourceKind: KnowledgeChapterSourceKind,
    val sourceHref: String,
    val charStart: Int,
    val charEnd: Int,
    val quote: String,
    val score: Double,
    val rank: Int,
    val chapterLength: Int = 0,
    val chapterHash: String = "",
)

data class KnowledgeRetrievalTrace(
    val mode: String,
    val elapsedMs: Long,
    val ftsCandidates: Int,
    val denseCandidates: Int = 0,
    val fusedCandidates: Int = 0,
    val returned: Int,
    val maxVisibleChapterIndex: Int,
    val degraded: Boolean = false,
    val degradedReason: String? = null,
    val candidateDepth: Int = 0,
    val itemsTruncated: Boolean = false,
)

data class KnowledgePassageSearchResult(
    val hits: List<KnowledgePassageHit>,
    val trace: KnowledgeRetrievalTrace,
)
