package com.booknext.app.ai

/** 把聚焦复核的 NONE 结果合并回一次完整抽取结果。 */
object KnowledgeEventConfirmationPolicy {
    fun applyEvents(
        result: KnowledgeChunkExtractor.Result,
        chapterIndex: Int,
        events: List<KnowledgeEvidenceCandidate>,
    ): KnowledgeChunkExtractor.Result {
        if (events.isEmpty()) return result
        val remainingFailures = result.failedChapterIds - chapterIndex
        val updatedChapters = result.draft?.chapters?.map { chapter ->
            if (chapter.chapterIndex == chapterIndex) {
                chapter.copy(events = events, eventsConfirmedEmpty = false)
            } else {
                chapter
            }
        }
        val cleanedIssues = result.draft?.issues
            ?.filterNot { it.contains("章节 $chapterIndex 未输出 EVENT") }
        return result.copy(
            draft = result.draft?.copy(chapters = updatedChapters.orEmpty(), issues = cleanedIssues.orEmpty()),
            failed = remainingFailures.isNotEmpty(),
            errorMessage = cleanedIssues?.takeIf { it.isNotEmpty() }?.distinct()?.joinToString("；"),
            resultCategory = if (remainingFailures.isEmpty()) "success" else result.resultCategory,
            failureType = if (remainingFailures.isEmpty()) KnowledgeCallFailure.NONE else result.failureType,
            failedChapterIds = remainingFailures,
            eventStates = result.eventStates + (chapterIndex to KnowledgeExtractionCompletion.COMPLETE),
            chapterStates = result.chapterStates + (
                chapterIndex to KnowledgeChapterExtractionState(
                    status = if (chapterIndex in remainingFailures) {
                        KnowledgeExtractionCompletion.PARTIAL
                    } else {
                        KnowledgeExtractionCompletion.COMPLETE
                    },
                    issues = result.chapterStates[chapterIndex]?.issues.orEmpty()
                        .filterNot { it.contains("NO_EVENTS") },
                )
                ),
        )
    }

    fun applyNoEvents(
        result: KnowledgeChunkExtractor.Result,
        chapterIndex: Int,
    ): KnowledgeChunkExtractor.Result {
        val currentEvent = result.eventStates[chapterIndex]
        if (currentEvent == null || currentEvent == KnowledgeExtractionCompletion.EMPTY_CONFIRMED) {
            return result
        }
        val remainingFailures = result.failedChapterIds - chapterIndex
        val updatedChapterStates = result.chapterStates.mapValues { (index, state) ->
            if (index == chapterIndex && state.status == KnowledgeExtractionCompletion.PARTIAL) {
                KnowledgeChapterExtractionState(
                    status = KnowledgeExtractionCompletion.COMPLETE,
                    issues = state.issues.filterNot { it.contains("NO_EVENTS") },
                )
            } else {
                state
            }
        }
        val updatedChapters = result.draft?.chapters?.map { chapter ->
            if (chapter.chapterIndex == chapterIndex) {
                chapter.copy(eventsConfirmedEmpty = chapter.events.isEmpty())
            } else {
                chapter
            }
        }
        val cleanedIssues = result.draft?.issues
            ?.filterNot {
                it.contains("章节 $chapterIndex 未输出 EVENT")
            }
        val stillFailed = remainingFailures.isNotEmpty()
        return result.copy(
            draft = result.draft?.copy(chapters = updatedChapters.orEmpty(), issues = cleanedIssues.orEmpty()),
            failed = stillFailed,
            errorMessage = cleanedIssues?.takeIf { it.isNotEmpty() }?.distinct()?.joinToString("；"),
            resultCategory = if (stillFailed) result.resultCategory else "success",
            failureType = if (stillFailed) result.failureType else KnowledgeCallFailure.NONE,
            failedChapterIds = remainingFailures,
            eventStates = result.eventStates + (chapterIndex to KnowledgeExtractionCompletion.EMPTY_CONFIRMED),
            chapterStates = updatedChapterStates,
        )
    }
}
