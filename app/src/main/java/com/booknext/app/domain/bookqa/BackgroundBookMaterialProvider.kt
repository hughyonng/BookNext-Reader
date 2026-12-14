package com.booknext.app.domain.bookqa

import com.booknext.app.ai.KnowledgeCite
import com.booknext.app.ai.Passage
import com.booknext.app.ai.ReadPrompts
import com.booknext.app.data.repository.KnowledgeAccessScope
import com.booknext.app.data.repository.KnowledgePassageSearchService
import com.booknext.app.data.repository.KnowledgeReadRepository
import com.booknext.app.data.repository.KnowledgeSearchHit
import com.booknext.app.data.repository.KnowledgeSearchService
import com.booknext.app.data.repository.KnowledgeStatusService
import javax.inject.Inject
import javax.inject.Singleton

class BackgroundKnowledgeUnavailableException(message: String) : IllegalStateException(message)

/**
 * Knowledge-only question path for the App-level assistant.
 *
 * This provider never opens the EPUB/TXT/PDF and never calls
 * KnowledgeBookContentLoader. It relies on the spoiler-scoped Room snapshot,
 * saved passage offsets/previews, and the saved reading position supplied by the
 * caller.
 */
@Singleton
class BackgroundBookMaterialProvider @Inject constructor(
    private val knowledgeRead: KnowledgeReadRepository,
    private val knowledgeSearch: KnowledgeSearchService,
    private val passageSearch: KnowledgePassageSearchService,
    private val knowledgeStatus: KnowledgeStatusService,
) : BackgroundBookMaterialSource {
    override suspend fun ask(
        bookId: String,
        title: String,
        author: String,
        question: String,
        guard: Boolean,
        maxVisibleChapterIndex: Int,
        history: List<Pair<String, String>>,
        searchHint: String,
    ): AskMaterial {
        val status = knowledgeStatus.status(bookId)
        val total = status?.totalChapters?.takeIf { it > 0 } ?: 1
        val done = status?.doneChapters?.coerceIn(0, total) ?: 0
        val hasKnowledge = done > 0
        val maxChapter = if (guard) {
            maxVisibleChapterIndex.coerceAtMost(total - 1)
        } else {
            total - 1
        }
        if (maxChapter < 0) {
            throw BackgroundKnowledgeUnavailableException("防剧透已开启，但这本书还没有阅读进度")
        }
        val scope = KnowledgeAccessScope(
            bookId = bookId,
            maxVisibleChapterIndex = maxChapter,
            guardEnabled = guard,
        )
        val snapshot = if (hasKnowledge) knowledgeRead.snapshot(scope) else null
        val graphHits = if (snapshot != null) {
            knowledgeSearch.search(snapshot, searchHint, limit = 5)
        } else {
            emptyList()
        }
        val passageHits = if (hasKnowledge) {
            passageSearch.searchKnowledgeOnly(
                bookId = bookId,
                query = searchHint,
                maxVisibleChapterIndex = scope.maxVisibleChapterIndex,
                limit = 5,
            ).hits
        } else {
            emptyList()
        }
        val fallbackSummaries = if (snapshot != null && graphHits.isEmpty()) {
            snapshot.facts.asSequence()
                .filter { it.factType == "SUMMARY" && it.objectText.isNotBlank() }
                .sortedByDescending { it.chapterIndex }
                .take(4)
                .toList()
        } else {
            emptyList()
        }
        val knowledgeContext = buildList {
            graphHits.forEach { hit ->
                add(knowledgeLine(hit))
            }
            fallbackSummaries.forEach { fact ->
                add("第${fact.chapterIndex + 1}章摘要：${fact.objectText}")
            }
        }
        val excerpts = graphHits.mapIndexedNotNull { index, hit ->
            val text = hit.quote.ifBlank { hit.text }.trim().take(600)
            if (text.isBlank()) return@mapIndexedNotNull null
            Passage(
                id = index + 1,
                chapter = hit.startChapter,
                title = chapterLabel(hit.startChapter, hit.endChapter),
                start = 0,
                text = text,
                chapterLength = text.length,
            )
        }.distinctBy { listOf(it.chapter, it.text.take(100)) }
        val knowledgeCites = buildList {
            addAll(graphHits.map(KnowledgeSearchHit::toCite))
            passageHits.forEach { hit ->
                add(
                    KnowledgeCite(
                        id = "passage:${hit.passageId}",
                        kind = "passage-index",
                        startChapter = hit.chapterIndex,
                        endChapter = hit.chapterIndex,
                    ),
                )
            }
        }.distinctBy { it.id }
        val coveredTo = graphHits.maxOfOrNull { it.endChapter }
            ?: passageHits.maxOfOrNull { it.chapterIndex }
            ?: fallbackSummaries.maxOfOrNull { it.chapterIndex }
        val evidenceCount = graphHits.size + passageHits.size + fallbackSummaries.size
        val answerCoverage = KnowledgeAnswerCoveragePolicy.evaluate(
            doneChapters = done,
            totalChapters = total,
            retrievedEvidenceCount = evidenceCount,
        )
        val coverageNote = buildString {
            if (!hasKnowledge) {
                append("这本书还没有可用知识库")
            } else {
                append("知识库已完成 $done/$total 章，")
                append("本次只使用到第 ${maxChapter + 1} 章，")
                if (coveredTo == null) {
                    append("本次没有检索到可用知识库证据")
                } else {
                    append("检索证据覆盖到第 ${coveredTo + 1} 章")
                }
            }
            if (answerCoverage.allowModelSupplement) {
                append("；未覆盖部分允许用当前模型补充，必须标明非知识库")
            }
        }
        val displayScope = "后台知识库 · $coverageNote · passage命中 ${passageHits.size} 条" +
            if (answerCoverage.allowModelSupplement) " · 允许模型补充" else " · 仅知识库"
        return AskMaterial(
            messages = ReadPrompts.askBookMessages(
                title = title,
                author = author,
                question = question,
                excerpts = excerpts,
                history = history,
                spoilerGuard = guard,
                knowledgeContext = knowledgeContext,
                knowledgeCoverageNote = coverageNote,
                allowModelSupplement = answerCoverage.allowModelSupplement,
            ),
            excerpts = excerpts,
            overviewInsufficient = false,
            knowledgeCites = knowledgeCites,
            scope = displayScope,
            knowledgeComplete = answerCoverage.knowledgeComplete,
            allowModelSupplement = answerCoverage.allowModelSupplement,
        )
    }

    private fun knowledgeLine(hit: KnowledgeSearchHit): String {
        val chapter = chapterLabel(hit.startChapter, hit.endChapter)
        val body = hit.text.trim().ifBlank { hit.quote.trim() }
        return "[知识库·$chapter·${hit.kind}] $body"
    }

    private fun chapterLabel(start: Int, end: Int): String =
        if (start == end) {
            "第${start + 1}章"
        } else {
            "第${start + 1}~${end + 1}章"
        }
}
