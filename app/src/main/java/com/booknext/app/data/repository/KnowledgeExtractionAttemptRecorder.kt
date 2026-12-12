package com.booknext.app.data.repository

import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.KnowledgeCallFailure
import com.booknext.app.ai.KnowledgeChapterExtractionState
import com.booknext.app.ai.KnowledgeChunkExtractor
import com.booknext.app.ai.KnowledgeEventRefiner
import com.booknext.app.ai.KnowledgeExtractionCompletion
import com.booknext.app.data.local.db.ChapterIdentityEntity
import com.booknext.app.data.local.db.KnowledgeExtractionAttemptDao
import com.booknext.app.data.local.db.KnowledgeExtractionAttemptEntity
import javax.inject.Inject
import javax.inject.Singleton

/** 把一次模型调用的逐章完成度写进统一审计表。 */
@Singleton
class KnowledgeExtractionAttemptRecorder @Inject constructor(
    private val dao: KnowledgeExtractionAttemptDao,
) {
    suspend fun recordResult(
        bookId: String,
        chapters: List<BookChapter>,
        identities: Map<Int, ChapterIdentityEntity>,
        model: String,
        mode: String,
        passIndex: Int,
        promptVersion: Int,
        schemaVersion: Int,
        startedAt: Long,
        result: KnowledgeChunkExtractor.Result,
    ) {
        if (bookId.isBlank() || chapters.isEmpty()) return
        val updatedAt = System.currentTimeMillis()
        val truncated = result.finishReason.equals("length", ignoreCase = true)
        val rows = chapters.map { chapter ->
            val state = result.chapterStates[chapter.index] ?: fallbackState(result)
            val status = result.eventStates[chapter.index] ?: state.status
            val countsAsComplete = status == KnowledgeExtractionCompletion.COMPLETE ||
                status == KnowledgeExtractionCompletion.EMPTY_CONFIRMED
            row(
                bookId = bookId,
                chapter = chapter,
                identity = identities[chapter.index],
                model = model,
                mode = mode,
                passIndex = passIndex,
                promptVersion = promptVersion,
                schemaVersion = schemaVersion,
                status = status,
                finishReason = result.finishReason,
                errorCode = if (countsAsComplete) {
                    if (truncated) KnowledgeCallFailure.OUTPUT_TRUNCATED.name else null
                } else {
                    result.failureType.takeUnless { it == KnowledgeCallFailure.NONE }?.name
                },
                startedAt = startedAt,
                updatedAt = updatedAt,
                validationStateOverride = if (truncated && countsAsComplete) {
                    "closed_before_truncation"
                } else {
                    null
                },
            )
        }
        dao.insertAll(rows)
    }

    suspend fun recordUnexpectedFailure(
        bookId: String,
        chapters: List<BookChapter>,
        identities: Map<Int, ChapterIdentityEntity>,
        model: String,
        mode: String,
        passIndex: Int,
        promptVersion: Int,
        schemaVersion: Int,
        startedAt: Long,
        failure: KnowledgeCallFailure,
        finishReason: String? = null,
    ) {
        if (bookId.isBlank() || chapters.isEmpty()) return
        val updatedAt = System.currentTimeMillis()
        dao.insertAll(
            chapters.map { chapter ->
                row(
                    bookId = bookId,
                    chapter = chapter,
                    identity = identities[chapter.index],
                    model = model,
                    mode = mode,
                    passIndex = passIndex,
                    promptVersion = promptVersion,
                    schemaVersion = schemaVersion,
                    status = KnowledgeExtractionCompletion.INVALID,
                    finishReason = finishReason,
                    errorCode = failure.name,
                    startedAt = startedAt,
                    updatedAt = updatedAt,
                )
            },
        )
    }

    suspend fun recordEventConfirmation(
        bookId: String,
        chapter: BookChapter,
        identity: ChapterIdentityEntity?,
        model: String,
        status: KnowledgeChunkExtractor.EventPresence,
        promptVersion: Int,
        schemaVersion: Int,
        startedAt: Long,
        finishReason: String?,
        errorCode: String?,
    ) {
        if (bookId.isBlank()) return
        val now = System.currentTimeMillis()
        val completion = when (status) {
            KnowledgeChunkExtractor.EventPresence.NONE ->
                KnowledgeExtractionCompletion.EMPTY_CONFIRMED
            KnowledgeChunkExtractor.EventPresence.PRESENT,
            KnowledgeChunkExtractor.EventPresence.UNKNOWN ->
                KnowledgeExtractionCompletion.INVALID
        }
        dao.insertAll(
            listOf(
                row(
                    bookId = bookId,
                    chapter = chapter,
                    identity = identity,
                    model = model,
                    mode = com.booknext.app.data.local.db.KnowledgeExtractionAttemptMode.EVENT_PRESENCE,
                    passIndex = 0,
                    promptVersion = promptVersion,
                    schemaVersion = schemaVersion,
                    status = completion,
                    finishReason = finishReason,
                    errorCode = errorCode,
                    startedAt = startedAt,
                    updatedAt = now,
                ),
            ),
        )
    }

    suspend fun recordEventFallback(
        bookId: String,
        chapter: BookChapter,
        identity: ChapterIdentityEntity?,
        model: String,
        fallback: KnowledgeChunkExtractor.EventCandidateResult,
        promptVersion: Int,
        schemaVersion: Int,
        startedAt: Long,
    ) {
        if (bookId.isBlank()) return
        val completion = when {
            fallback.events.isNotEmpty() -> KnowledgeExtractionCompletion.COMPLETE
            fallback.confirmedEmpty -> KnowledgeExtractionCompletion.EMPTY_CONFIRMED
            else -> KnowledgeExtractionCompletion.INVALID
        }
        dao.insertAll(
            listOf(
                row(
                    bookId = bookId,
                    chapter = chapter,
                    identity = identity,
                    model = model,
                    mode = com.booknext.app.data.local.db.KnowledgeExtractionAttemptMode.EVENT_FALLBACK,
                    passIndex = 0,
                    promptVersion = promptVersion,
                    schemaVersion = schemaVersion,
                    status = completion,
                    finishReason = fallback.finishReason,
                    errorCode = fallback.failureType.takeUnless {
                        it == KnowledgeCallFailure.NONE
                    }?.name,
                    startedAt = startedAt,
                    updatedAt = System.currentTimeMillis(),
                ),
            ),
        )
    }

    suspend fun recordEventRefinement(
        bookId: String,
        chapter: BookChapter,
        identity: ChapterIdentityEntity?,
        model: String,
        promptVersion: Int,
        schemaVersion: Int,
        startedAt: Long,
        refinement: KnowledgeEventRefiner.Result,
    ) {
        if (bookId.isBlank()) return
        val completion = when {
            refinement.events.isNotEmpty() -> KnowledgeExtractionCompletion.COMPLETE
            refinement.confirmedEmpty -> KnowledgeExtractionCompletion.EMPTY_CONFIRMED
            else -> KnowledgeExtractionCompletion.INVALID
        }
        dao.insertAll(
            listOf(
                row(
                    bookId = bookId,
                    chapter = chapter,
                    identity = identity,
                    model = model,
                    mode = com.booknext.app.data.local.db.KnowledgeExtractionAttemptMode.EVENT_REFINEMENT,
                    passIndex = 0,
                    promptVersion = promptVersion,
                    schemaVersion = schemaVersion,
                    status = completion,
                    finishReason = refinement.finishReason,
                    errorCode = refinement.failureType.takeUnless {
                        it == KnowledgeCallFailure.NONE
                    }?.name,
                    startedAt = startedAt,
                    updatedAt = System.currentTimeMillis(),
                    validationStateOverride = refinement.method.takeIf {
                        it == "heuristic_fallback"
                    },
                ),
            ),
        )
    }

    private fun fallbackState(result: KnowledgeChunkExtractor.Result): KnowledgeChapterExtractionState =
        if (result.draft != null && result.failedChapterIds.isEmpty() && !result.failed) {
            KnowledgeChapterExtractionState(KnowledgeExtractionCompletion.COMPLETE)
        } else {
            KnowledgeChapterExtractionState(
                KnowledgeExtractionCompletion.INVALID,
                listOfNotNull(result.errorMessage),
            )
        }

    private fun row(
        bookId: String,
        chapter: BookChapter,
        identity: ChapterIdentityEntity?,
        model: String,
        mode: String,
        passIndex: Int,
        promptVersion: Int,
        schemaVersion: Int,
        status: KnowledgeExtractionCompletion,
        finishReason: String?,
        errorCode: String?,
        startedAt: Long,
        updatedAt: Long,
        validationStateOverride: String? = null,
    ) = KnowledgeExtractionAttemptEntity(
        bookId = bookId,
        stableChapterId = identity?.stableChapterId ?: "unresolved-${chapter.index}",
        chapterIndex = chapter.index,
        mode = mode,
        passIndex = passIndex,
        status = status.name,
        finishReason = finishReason,
        validationState = validationStateOverride ?: when (status) {
            KnowledgeExtractionCompletion.COMPLETE -> "valid"
            KnowledgeExtractionCompletion.PARTIAL -> "partial"
            KnowledgeExtractionCompletion.EMPTY_CONFIRMED -> "empty_confirmed"
            KnowledgeExtractionCompletion.INVALID -> "invalid"
        },
        promptVersion = promptVersion,
        schemaVersion = schemaVersion,
        model = model,
        errorCode = errorCode,
        startedAt = startedAt,
        updatedAt = updatedAt,
    )
}
