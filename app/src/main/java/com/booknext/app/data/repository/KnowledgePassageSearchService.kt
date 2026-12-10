package com.booknext.app.data.repository

import com.booknext.app.ai.KnowledgePassageHit
import com.booknext.app.ai.KnowledgePassageSearchResult
import com.booknext.app.ai.KnowledgeRetrievalTrace
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

@Singleton
class KnowledgePassageSearchService @Inject constructor(
    private val store: KnowledgePassageStore,
    private val contentLoader: KnowledgeBookContentLoader,
) {
    suspend fun search(
        bookId: String,
        query: String,
        maxVisibleChapterIndex: Int,
        limit: Int = 8,
    ): KnowledgePassageSearchResult {
        val started = System.nanoTime()
        if (query.isBlank()) {
            return result(emptyList(), started, 0, maxVisibleChapterIndex)
        }
        val stored = try {
            store.search(bookId, query, maxVisibleChapterIndex, limit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return KnowledgePassageSearchResult(
                emptyList(),
                trace(started, 0, 0, maxVisibleChapterIndex, degraded = true, reason = e.message),
            )
        }
        if (stored.isEmpty()) return result(emptyList(), started, 0, maxVisibleChapterIndex)
        val chapters = try {
            contentLoader.load(bookId).associateBy { it.index }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return KnowledgePassageSearchResult(
                emptyList(),
                trace(started, stored.size, 0, maxVisibleChapterIndex, degraded = true, reason = e.message),
            )
        }
        val hits = stored.mapNotNull { passage ->
            val chapter = chapters[passage.chapterIndex] ?: return@mapNotNull null
            if (passage.charStart < 0 || passage.charEnd > chapter.text.length || passage.charEnd <= passage.charStart) {
                return@mapNotNull null
            }
            KnowledgePassageHit(
                passageId = passage.passageId,
                bookId = passage.bookId,
                stableChapterId = passage.stableChapterId,
                chapterIndex = passage.chapterIndex,
                chapterTitle = passage.chapterTitle,
                sourceKind = passage.sourceKind,
                sourceHref = passage.sourceHref,
                charStart = passage.charStart,
                charEnd = passage.charEnd,
                quote = chapter.text.substring(passage.charStart, passage.charEnd),
                score = passage.score,
            )
        }
        return result(hits, started, stored.size, maxVisibleChapterIndex)
    }

    private fun result(
        hits: List<KnowledgePassageHit>,
        started: Long,
        candidates: Int,
        maxVisibleChapterIndex: Int,
    ) = KnowledgePassageSearchResult(
        hits = hits,
        trace = trace(started, candidates, hits.size, maxVisibleChapterIndex),
    )

    private fun trace(
        started: Long,
        candidates: Int,
        returned: Int,
        maxVisibleChapterIndex: Int,
        degraded: Boolean = false,
        reason: String? = null,
    ) = KnowledgeRetrievalTrace(
        mode = "fts",
        elapsedMs = (System.nanoTime() - started) / 1_000_000,
        ftsCandidates = candidates,
        returned = returned,
        maxVisibleChapterIndex = maxVisibleChapterIndex,
        degraded = degraded,
        degradedReason = reason,
    )
}
