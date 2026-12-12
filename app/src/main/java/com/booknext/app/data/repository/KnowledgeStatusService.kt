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
) {
    val ready: Boolean
        get() = status == KnowledgeBuildStatus.COMPLETED && totalChapters > 0 &&
            doneChapters >= totalChapters && failedChapters == 0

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
        "ready" to ready,
    )
}

@Singleton
class KnowledgeStatusService @Inject constructor(
    private val stateDao: KnowledgeBuildStateDao,
    private val chapters: ChapterRepository,
) {
    suspend fun status(bookId: String): KnowledgeStatusSummary? {
        val state = stateDao.stateFor(bookId)
        val chapterCount = chapters.chapterCount(bookId)
        if (state == null && chapterCount == 0) return null
        val total = maxOf(state?.totalChapters ?: 0, chapterCount)
        return KnowledgeStatusSummary(
            bookId = bookId,
            status = state?.status ?: KnowledgeBuildStatus.PENDING,
            doneChapters = state?.doneChapters ?: 0,
            totalChapters = total,
            failedChapters = state?.failedChapters ?: 0,
            sourceMissingChapters = state?.sourceMissingChapters ?: 0,
            currentChapterIndex = state?.currentChapterIndex ?: 0,
            activeModel = state?.activeModel.orEmpty(),
            lastError = state?.lastError,
        )
    }
}
