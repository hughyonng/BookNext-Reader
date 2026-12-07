package com.booknext.app.ui.reader

import com.booknext.app.ai.AiCorpus
import com.booknext.app.ai.AskIntent
import com.booknext.app.ai.BookCorpus
import com.booknext.app.ai.BookScale
import com.booknext.app.ai.CharacterCard
import com.booknext.app.ai.KnowledgeCoverage
import com.booknext.app.ai.KnowledgeCite
import com.booknext.app.ai.ReadPrompts
import com.booknext.app.data.repository.ChapterKnowledgeRepository
import com.booknext.app.data.repository.KnowledgeAccessScope
import com.booknext.app.data.repository.KnowledgeReadRepository
import com.booknext.app.data.repository.KnowledgeSearchService
import javax.inject.Inject

/** 只负责为书籍问答和三个快捷问题准备材料、提示词和缓存范围，不碰界面。 */
class AiBookMaterialProvider @Inject constructor(
    private val chapterKnowledge: ChapterKnowledgeRepository,
    private val knowledgeRead: KnowledgeReadRepository,
    private val knowledgeSearch: KnowledgeSearchService,
) {
    suspend fun ask(
        question: String,
        snap: AiCorpus.Snapshot,
        title: String,
        author: String,
        guard: Boolean,
        history: List<Pair<String, String>>,
        bookKey: String,
        searchHint: String = question,
    ): AskMaterial {
        var knowledgeContext: List<String> = emptyList()
        var coverageNote = ""
        var overviewInsufficient = false
        val knowledgeCites = mutableListOf<KnowledgeCite>()
        val excerpts = when (val route = AskIntent.route(question)) {
            AskIntent.Route.RANGE -> {
                val rangeRef = AskIntent.rangeRef(question)
                if (rangeRef == null) {
                    searchPool(searchHint, snap, guard)
                } else {
                    val last = snap.chapters.maxOfOrNull { it.index } ?: 0
                    val anchor = (BookCorpus.findChapterIndexByNumber(snap.chapters, rangeRef.number) ?: (rangeRef.number - 1))
                        .coerceIn(0, last)
                    val readLimit = snap.pos.chapter
                    val bounds = if (rangeRef.direction == AskIntent.RangeDirection.AFTER) {
                        val start = anchor + 1
                        if (guard && start > readLimit) null
                        else start to if (guard) readLimit else last
                    } else {
                        val end = (anchor - 1).coerceAtMost(if (guard) readLimit else last)
                        0 to end
                    }
                    if (bounds == null || bounds.first > bounds.second) {
                        emptyList()
                    } else {
                        val (start, end) = bounds
                        if (bookKey.isNotBlank()) {
                            val summaries = chapterKnowledge.summariesFor(bookKey)
                                .filter { it.chapterIndex in start..end }
                                .sortedBy { it.chapterIndex }
                            if (summaries.isNotEmpty()) {
                                knowledgeContext = summaries.map { it.summary }
                                coverageNote = "基于第${start + 1}~${end + 1}章范围内已整理的材料，范围内未整理章节不代表没有内容"
                                knowledgeCites += KnowledgeCite(
                                    id = "legacy:$bookKey:$start:$end",
                                    kind = "legacy-summary",
                                    startChapter = start,
                                    endChapter = end,
                                )
                            }
                        }
                        val pool = (if (guard) BookCorpus.readOnly(snap.passages, snap.pos) else snap.passages)
                            .filter { it.chapter in start..end }
                        BookCorpus.search(searchHint, pool, 6).ifEmpty { BookCorpus.sampleEvenly(pool, 2400) }
                    }
                }
            }
            AskIntent.Route.POSITIONAL -> {
                val number = AskIntent.explicitChapterNumber(question)
                val explicit = number?.let { BookCorpus.findChapterIndexByNumber(snap.chapters, it) ?: (it - 1) }
                val wantsOpening = AskIntent.wantsOpening(question)
                val wantsEnding = AskIntent.wantsEnding(question)
                val target = explicit ?: when {
                    wantsOpening -> 0
                    wantsEnding -> if (guard) snap.pos.chapter else snap.chapters.size - 1
                    else -> null
                }
                if (target == null || (guard && target > snap.pos.chapter)) {
                    emptyList()
                } else {
                    val direction = when {
                        explicit != null -> BookCorpus.RetreatDirection.DECREASING_THEN_INCREASING
                        wantsEnding -> BookCorpus.RetreatDirection.DECREASING_ONLY
                        else -> BookCorpus.RetreatDirection.INCREASING_ONLY
                    }
                    BookCorpus.chapterMaterialWithFallback(
                        snap.passages, snap.chapters, target, direction, if (guard) snap.pos.chapter else null, 4000,
                    ).orEmpty()
                }
            }
            else -> {
                if (route == AskIntent.Route.OVERVIEW && bookKey.isNotBlank()) {
                    val completed = chapterKnowledge.summaryCompletedChapterIndices(bookKey)
                    val verdict = KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.SUMMARY, completed, snap.pos.chapter)
                    if (verdict.ok) {
                        knowledgeContext = chapterKnowledge.recapMaterial(
                            bookKey, if (guard) snap.pos.chapter else snap.chapters.size - 1,
                        )
                        coverageNote = verdict.note
                        val upper = if (guard) snap.pos.chapter else (snap.chapters.maxOfOrNull { it.index } ?: snap.pos.chapter)
                        val visibleCompleted = completed.filter { it <= upper }
                        if (visibleCompleted.isNotEmpty()) {
                            knowledgeCites += KnowledgeCite(
                                id = "legacy:$bookKey:overview",
                                kind = "legacy-summary",
                                startChapter = visibleCompleted.min(),
                                endChapter = visibleCompleted.max(),
                            )
                        }
                    } else {
                        overviewInsufficient = true
                    }
                }
                val pool = if (guard) BookCorpus.readOnly(snap.passages, snap.pos) else snap.passages
                var found = BookCorpus.search(searchHint, pool, 6)
                if (found.isEmpty() && history.isNotEmpty()) {
                    found = BookCorpus.search(history.last().first + " " + searchHint, pool, 6)
                }
                if (found.isEmpty()) found = BookCorpus.nearPosition(snap.passages, if (guard) snap.pos else null, 6)
                found
            }
        }
        val graphHits = runCatching {
            val max = if (guard) snap.pos.chapter else (snap.chapters.maxOfOrNull { it.index } ?: snap.pos.chapter)
            val graph = knowledgeRead.snapshot(KnowledgeAccessScope(bookKey, max, guard))
            knowledgeSearch.search(graph, searchHint, limit = 4)
        }.getOrDefault(emptyList())
        if (graphHits.isNotEmpty()) {
            knowledgeCites += graphHits.map { it.toCite() }
            val graphLines = graphHits.map { hit ->
                val chapterLabel = if (hit.startChapter == hit.endChapter) {
                    "第${hit.startChapter + 1}章"
                } else {
                    "第${hit.startChapter + 1}~${hit.endChapter + 1}章"
                }
                "[知识库归纳·$chapterLabel·${hit.kind}] ${hit.text}"
            }
            knowledgeContext = knowledgeContext + graphLines
            if (coverageNote.isBlank()) coverageNote = "新版结构知识仅覆盖当前可见章节"
        }
        return AskMaterial(
            messages = ReadPrompts.askBookMessages(
                title, author, question, excerpts, history, guard, knowledgeContext, coverageNote, overviewInsufficient,
            ),
            excerpts = excerpts,
            overviewInsufficient = overviewInsufficient,
            knowledgeCites = knowledgeCites.distinctBy { it.id },
        )
    }

    suspend fun tool(
        tool: ReadPrompts.Tool,
        snap: AiCorpus.Snapshot,
        title: String,
        author: String,
        guard: Boolean,
        bookKey: String,
    ): ToolMaterial? {
        val pos = snap.pos
        val chapterTitle = snap.chapterTitle(pos.chapter)
        val scope = when (tool) {
            ReadPrompts.Tool.POINTS -> chapterTitle.ifBlank { "本节" }
            else -> {
                val wholeBook = tool == ReadPrompts.Tool.PEOPLE ||
                    tool == ReadPrompts.Tool.TIMELINE ||
                    tool == ReadPrompts.Tool.MYSTERY
                if (wholeBook && !guard) "全书" else "读到「${chapterTitle.ifBlank { "第 ${pos.chapter + 1} 节" }}」为止"
            }
        }
        var peopleViews: List<CharacterCard.View> = emptyList()
        var coverageNote = ""
        var usedKnowledge = false
        val messages = when (tool) {
            ReadPrompts.Tool.POINTS -> {
                val material = BookCorpus.chapterMaterial(snap.passages, pos.chapter, if (guard) pos else null, 6000)
                material.takeIf { it.isNotEmpty() }?.let {
                    ReadPrompts.toolMessages(tool, title, author, chapterTitle, it)
                }
            }
            ReadPrompts.Tool.RECAP, ReadPrompts.Tool.TIMELINE, ReadPrompts.Tool.MYSTERY -> {
                val coverageTool = when (tool) {
                    ReadPrompts.Tool.TIMELINE -> KnowledgeCoverage.Tool.TIMELINE
                    ReadPrompts.Tool.MYSTERY -> KnowledgeCoverage.Tool.MYSTERY
                    else -> KnowledgeCoverage.Tool.RECAP
                }
                val verdict = if (bookKey.isBlank()) {
                    KnowledgeCoverage.Verdict(false, -1)
                } else {
                    KnowledgeCoverage.evaluate(
                        coverageTool,
                        chapterKnowledge.summaryCompletedChapterIndices(bookKey),
                        pos.chapter,
                    )
                }
                val usePartialKnowledge = tool != ReadPrompts.Tool.RECAP && verdict.coveredUpTo >= 0
                val summaries = if (verdict.ok || usePartialKnowledge) {
                    chapterKnowledge.recapMaterial(bookKey, pos.chapter)
                } else emptyList()
                coverageNote = verdict.note
                if (summaries.isNotEmpty()) {
                    usedKnowledge = true
                    if (tool == ReadPrompts.Tool.RECAP) ReadPrompts.recapMessages(title, author, summaries)
                    else ReadPrompts.summaryToolMessages(tool, title, author, summaries, verdict.note)
                }
                else {
                    coverageNote = "知识库尚未覆盖足够章节，本次使用原文抽样"
                    BookCorpus.recapMaterial(BookCorpus.readOnly(snap.passages, pos), 7000)
                        .takeIf { it.isNotEmpty() }
                        ?.let { ReadPrompts.toolMessages(tool, title, author, chapterTitle, it) }
                }
            }
            ReadPrompts.Tool.PEOPLE -> {
                val upper = if (guard) pos.chapter else (snap.chapters.maxOfOrNull { it.index } ?: pos.chapter)
                val covered = bookKey.isNotBlank() && KnowledgeCoverage.evaluate(
                    KnowledgeCoverage.Tool.PEOPLE, chapterKnowledge.characterCompletedChapterIndices(bookKey), upper,
                ).ok
                val people = if (!covered) emptyList()
                else if (guard) chapterKnowledge.mergedCharactersUpTo(bookKey, pos.chapter)
                else chapterKnowledge.mergedCharacters(bookKey)
                peopleViews = people.map { CharacterCard.build(it, people) }
                if (people.isNotEmpty()) {
                    usedKnowledge = true
                    ReadPrompts.peopleMessages(title, author, people)
                }
                else BookCorpus.sampleEvenly(if (guard) BookCorpus.readOnly(snap.passages, pos) else snap.passages, 7000)
                    .takeIf { it.isNotEmpty() }
                    ?.let { ReadPrompts.toolMessages(tool, title, author, chapterTitle, it) }
            }
        } ?: return null
        val cachePart = if (tool != ReadPrompts.Tool.POINTS) {
            if (bookKey.isBlank()) "0" else chapterKnowledge.revisionFor(bookKey).toString()
        } else {
            ((pos.progression * 10).toInt()).toString()
        }
        val finalScope = if (coverageNote.isBlank()) scope else "$scope · $coverageNote"
        val knowledgeCites = if (usedKnowledge && bookKey.isNotBlank()) {
            listOf(
                KnowledgeCite(
                    id = "legacy:$bookKey:${tool.key}:${pos.chapter}",
                    kind = "legacy-${tool.key}",
                    startChapter = 0,
                    endChapter = pos.chapter,
                ),
            )
        } else emptyList()
        return ToolMaterial(messages, finalScope, peopleViews, cachePart, knowledgeCites)
    }

    private fun searchPool(question: String, snap: AiCorpus.Snapshot, guard: Boolean): List<com.booknext.app.ai.Passage> {
        val pool = if (guard) BookCorpus.readOnly(snap.passages, snap.pos) else snap.passages
        return BookCorpus.search(question, pool, 6).ifEmpty {
            BookCorpus.nearPosition(snap.passages, if (guard) snap.pos else null, 6)
        }
    }
}
