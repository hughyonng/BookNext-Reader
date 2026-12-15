package com.booknext.app.data.repository

import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeBuildStatus
import javax.inject.Inject
import javax.inject.Singleton

data class KnowledgeStatusSummary(
    val bookId: String,
    val status: String,
    val doneChapters: Int,
    val totalChapters: Int,
    val failedChapters: Int,
    val sourceMissingChapters: Int,
    val currentChapterIndex: Int,
    val activeModel: String,
    val lastError: String?,
    val integrityIssues: Int = 0,
    val ambiguousAliases: Int = 0,
) {
    val ready: Boolean
        get() = status == KnowledgeBuildStatus.COMPLETED && totalChapters > 0 &&
            doneChapters == totalChapters && failedChapters == 0 && sourceMissingChapters == 0 &&
            lastError.isNullOrBlank() && integrityIssues == 0 && ambiguousAliases == 0

    fun toMap(): Map<String, Any?> = mapOf(
        "bookId" to bookId,
        "status" to status,
        "doneChapters" to doneChapters,
        "totalChapters" to totalChapters,
        "failedChapters" to failedChapters,
        "sourceMissingChapters" to sourceMissingChapters,
        "currentChapterIndex" to currentChapterIndex,
        "activeModel" to activeModel,
        "lastError" to lastError,
        "integrityIssues" to integrityIssues,
        "isolatedAliasGroups" to ambiguousAliases,
        "retrievalAcceptance" to "unverified",
        "ready" to ready,
    )
}

@Singleton
class KnowledgeStatusService @Inject constructor(
    private val stateDao: KnowledgeBuildStateDao,
    private val chapters: ChapterRepository,
    private val sources: com.booknext.app.data.local.db.ChapterSourceMetaDao,
    private val events: com.booknext.app.data.local.db.KnowledgeEventGraphDao,
    private val reconciler: KnowledgeP0Reconciler,
) {
    suspend fun status(bookId: String): KnowledgeStatusSummary? {
        runCatching { reconciler.reconcilePersisted(bookId) }
        val state = stateDao.stateFor(bookId)
        val chapterCount = chapters.chapterCount(bookId)
        val all = stateDao.identitiesFor(bookId)
        if (state == null && chapterCount == 0 && all.isEmpty()) return null
        val identities = bodyIdentities(all, sources.forBook(bookId))
        val total = if (all.isNotEmpty()) identities.size else state?.totalChapters?.takeIf { it > 0 } ?: chapterCount
        val done = if (all.isEmpty()) state?.doneChapters ?: 0
            else events.fullV2SummaryChapterIndices(bookId).count { it in identities }
        return KnowledgeStatusSummary(
            bookId = bookId,
            status = state?.status ?: KnowledgeBuildStatus.PENDING,
            doneChapters = done.coerceIn(0, total),
            totalChapters = total,
            failedChapters = state?.failedChapters ?: 0,
            sourceMissingChapters = state?.sourceMissingChapters ?: 0,
            currentChapterIndex = state?.currentChapterIndex ?: 0,
            activeModel = state?.activeModel.orEmpty(),
            lastError = state?.lastError,
            integrityIssues = events.integrityIssues(bookId),
            ambiguousAliases = events.ambiguousAliases(bookId),
        )
    }
}

internal fun bodyIdentities(
    ids: List<com.booknext.app.data.local.db.ChapterIdentityEntity>,
    meta: List<com.booknext.app.data.local.db.ChapterSourceMetaEntity>,
): Map<Int, com.booknext.app.data.local.db.ChapterIdentityEntity> {
    val sources = meta.associateBy { it.stableChapterId }
    return ids.filter { id ->
        val saved = sources[id.stableChapterId]?.takeIf { it.chapterIndex == id.chapterIndex }
        val chapter = com.booknext.app.ai.BookChapter(id.chapterIndex, id.title, "", id.sourceHref)
        (saved == null || saved.sourceKind in setOf("BODY", "UNKNOWN")) &&
            com.booknext.app.ai.ChapterSourcePolicy.isKnowledgeIndexable(
                com.booknext.app.ai.ChapterSourceClassifier.classify(chapter).kind)
    }.associateBy { it.chapterIndex }
}
