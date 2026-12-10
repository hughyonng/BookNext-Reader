package com.booknext.app.data.repository

import com.booknext.app.ai.BookChapter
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
        chapters: List<BookChapter>? = null,
    ): KnowledgePassageSearchResult {
        val started = System.nanoTime()
        if (query.isBlank()) {
            return result(emptyList(), started, 0, maxVisibleChapterIndex, limit)
        }
        val stored = try {
            store.search(bookId, query, maxVisibleChapterIndex, limit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return KnowledgePassageSearchResult(
                emptyList(),
                trace(started, 0, 0, maxVisibleChapterIndex, limit, degraded = true, reason = e.message),
            )
        }
        if (stored.isEmpty()) return result(emptyList(), started, 0, maxVisibleChapterIndex, limit)
        val chapterMap = try {
            chapters?.takeIf { it.isNotEmpty() }?.associateBy { it.index }
                ?: contentLoader.load(bookId).associateBy { it.index }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return KnowledgePassageSearchResult(
                emptyList(),
                trace(started, stored.size, 0, maxVisibleChapterIndex, limit, degraded = true, reason = e.message),
            )
        }
        val hits = stored.mapIndexedNotNull { index, passage ->
            val chapter = chapterMap[passage.chapterIndex] ?: return@mapIndexedNotNull null
            if (passage.charStart < 0 || passage.charEnd > chapter.text.length || passage.charEnd <= passage.charStart) {
                return@mapIndexedNotNull null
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
                rank = index + 1,
            )
        }
        val dropped = stored.size - hits.size
        return result(
            hits = hits,
            started = started,
            candidates = stored.size,
            maxVisibleChapterIndex = maxVisibleChapterIndex,
            limit = limit,
            degraded = dropped > 0,
            reason = if (dropped > 0) "段落索引位置与当前正文不一致，已丢弃 $dropped 条候选" else null,
        )
    }

    private fun result(
        hits: List<KnowledgePassageHit>,
        started: Long,
        candidates: Int,
        maxVisibleChapterIndex: Int,
        limit: Int,
        degraded: Boolean = false,
        reason: String? = null,
    ) = KnowledgePassageSearchResult(
        hits = hits,
        trace = trace(started, candidates, hits.size, maxVisibleChapterIndex, limit, degraded, reason),
    )

    private fun trace(
        started: Long,
        candidates: Int,
        returned: Int,
        maxVisibleChapterIndex: Int,
        limit: Int,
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
        candidateDepth = limit,
        itemsTruncated = candidates >= limit,
    )
}
