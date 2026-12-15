package com.booknext.app.domain.bookqa

import com.booknext.app.ai.AiCorpus
import com.booknext.app.ai.AskIntent
import com.booknext.app.ai.BookCorpus
import com.booknext.app.ai.BookScale
import com.booknext.app.ai.CharacterCard
import com.booknext.app.ai.CharacterMerger
import com.booknext.app.ai.KnowledgeCoverage
import com.booknext.app.ai.KnowledgeCite
import com.booknext.app.ai.KnowledgePassageHit
import com.booknext.app.ai.ReadPrompts
import com.booknext.app.data.repository.ChapterKnowledgeRepository
import com.booknext.app.data.repository.KnowledgeAccessScope
import com.booknext.app.data.repository.KnowledgeReadRepository
import com.booknext.app.data.repository.KnowledgeSearchService
import com.booknext.app.data.repository.KnowledgeSnapshot
import javax.inject.Inject
import com.booknext.app.data.repository.KnowledgeConditions

/** 只负责为书籍问答和三个快捷问题准备材料、提示词和缓存范围，不碰界面。 */
class AiBookMaterialProvider @Inject constructor(
    private val chapterKnowledge: ChapterKnowledgeRepository,
    private val knowledgeRead: KnowledgeReadRepository,
    private val knowledgeSearch: KnowledgeSearchService,
) : BookQaMaterialSource {
    override suspend fun ask(
        question: String,
        snap: AiCorpus.Snapshot,
        title: String,
        author: String,
        guard: Boolean,
        history: List<Pair<String, String>>,
        bookKey: String,
        searchHint: String,
    ): AskMaterial {
        require(bookKey.isBlank() || snap.bookKey == bookKey) { "阅读内容已切换，请重新提问" }
        val graph = graphSnapshot(bookKey, snap, guard)
        val visibleSummaries = graph?.let(::v2SummaryFacts).orEmpty()
        val body = snap.chapters.filter { com.booknext.app.ai.ChapterSourcePolicy.isKnowledgeIndexable(
            com.booknext.app.ai.ChapterSourceClassifier.classify(it).kind) }
        val bodyIds = body.mapTo(hashSetOf()) { it.index }
        val bodyPassages = snap.passages.filter { it.chapter in bodyIds }
        val summarized = visibleSummaries.mapTo(hashSetOf()) { it.chapterIndex }
        val complete = body.isNotEmpty() && bodyIds.all { it in summarized }
        var knowledgeContext: List<String> = emptyList()
        var coverageNote = ""
        var overviewInsufficient = false
        val knowledgeCites = mutableListOf<KnowledgeCite>()
        val intentRoute = AskIntent.route(question)
        val passageHits = if (graph != null && bookKey.isNotBlank() &&
            intentRoute != AskIntent.Route.RANGE &&
            intentRoute != AskIntent.Route.POSITIONAL
        ) {
            try {
                knowledgeSearch.searchPassages(
                    snapshot = graph,
                    query = searchHint,
                    limit = 8,
                    expandAliases = true,
                    chapters = snap.chapters,
                ).hits
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
        val excerpts = when (intentRoute) {
            AskIntent.Route.RANGE -> {
                val rangeRef = AskIntent.rangeRef(question)
                if (rangeRef == null) {
                    searchPool(searchHint, snap, guard)
                } else {
                    val last = snap.chapters.maxOfOrNull { it.index } ?: 0
                    val anchor = BookCorpus.findChapterIndexByNumber(body, rangeRef.number)
                        ?: body.getOrNull(rangeRef.number - 1)?.index
                        ?: throw BackgroundKnowledgeUnavailableException("未找到指定正文章节")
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
                        val v2Range = visibleSummaries.filter { it.chapterIndex in start..end }
                        if (v2Range.isNotEmpty()) {
                            knowledgeContext = v2Range.map { it.objectText }
                            coverageNote = "基于新版知识库第${v2Range.first().chapterIndex + 1}~${v2Range.last().chapterIndex + 1}章"
                        } else if (!guard && bookKey.isNotBlank()) {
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
                        val pool = (if (guard) BookCorpus.readOnly(bodyPassages, snap.pos) else bodyPassages)
                            .filter { it.chapter in start..end }
                        BookCorpus.search(searchHint, pool, 6).ifEmpty { BookCorpus.sampleEvenly(pool, 2400) }
                    }
                }
            }
            AskIntent.Route.POSITIONAL -> {
                val number = AskIntent.explicitChapterNumber(question)
                val explicit = number?.let { BookCorpus.findChapterIndexByNumber(body, it) ?: body.getOrNull(it - 1)?.index }
                val wantsOpening = AskIntent.wantsOpening(question)
                val wantsEnding = AskIntent.wantsEnding(question)
                val target = explicit ?: when {
                    wantsOpening -> body.firstOrNull()?.index
                    wantsEnding -> if (guard) snap.pos.chapter else snap.chapters.maxOfOrNull { it.index } ?: -1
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
                        bodyPassages, body, target, direction, if (guard) snap.pos.chapter else null, 4000,
                    ).orEmpty()
                }
            }
            else -> {
                if (intentRoute == AskIntent.Route.OVERVIEW && bookKey.isNotBlank()) {
                    if (visibleSummaries.isNotEmpty()) {
                        knowledgeContext = visibleSummaries.map { it.objectText }
                        val first = visibleSummaries.first().chapterIndex
                        val last = visibleSummaries.last().chapterIndex
                        coverageNote = "新版结构知识覆盖第${first + 1}~${last + 1}章"
                        knowledgeCites += KnowledgeCite(
                            id = "v2:$bookKey:overview:$first:$last",
                            kind = "v2-summary",
                            startChapter = first,
                            endChapter = last,
                        )
                    } else if (!guard) {
                        val completed = chapterKnowledge.summaryCompletedChapterIndices(bookKey)
                        val verdict = KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.SUMMARY, completed, snap.pos.chapter)
                        if (verdict.ok) {
                        knowledgeContext = chapterKnowledge.recapMaterial(
                            bookKey, if (guard) snap.pos.chapter else snap.chapters.maxOfOrNull { it.index } ?: -1,
                        )
                        coverageNote = verdict.note
                        val upper = if (guard) snap.pos.chapter else (snap.chapters.maxOfOrNull { it.index } ?: snap.pos.chapter)
                        val visibleCompleted = completed.filter { it <= upper }
                        if (visibleCompleted.isNotEmpty()) {
                            knowledgeCites += KnowledgeCite(
                                id = "legacy:$bookKey:overview",
                                kind = "legacy-summary",
                                startChapter = visibleCompleted.minOrNull()!!,
                                endChapter = visibleCompleted.maxOrNull()!!,
                            )
                        }
                        } else {
                            overviewInsufficient = true
                        }
                    }
                }
                // 已有正文命中时只补当前未读完的章节，避免逐问重新分词整本书。
                val fallback = when {
                    passageHits.isEmpty() -> bodyPassages
                    guard && snap.pos.progression < 1.0 -> bodyPassages.filter { it.chapter == snap.pos.chapter }
                    else -> emptyList()
                }
                val pool = BookCorpus.readOnly(fallback, snap.pos.takeIf { guard })
                var found = BookCorpus.search(searchHint, pool, 6)
                if (!guard && found.isEmpty() && history.isNotEmpty()) {
                    found = BookCorpus.search(history.last().first + " " + searchHint, pool, 6)
                }
                if (found.isEmpty() && intentRoute == AskIntent.Route.OVERVIEW)
                    found = BookCorpus.nearPosition(pool, if (guard) snap.pos else null, 6)
                found
            }
        }
        val graphHits = if (graph != null && intentRoute != AskIntent.Route.RANGE &&
            intentRoute != AskIntent.Route.POSITIONAL) try {
            knowledgeSearch.search(graph, searchHint, limit = 4)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        } else emptyList()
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
        val byEvidence = graph?.evidence.orEmpty().associateBy { it.evidenceId }
        val linked = graphHits.mapIndexedNotNull { index, hit ->
            val row = byEvidence[hit.evidenceId] ?: return@mapIndexedNotNull null
            val chapter = snap.chapters.firstOrNull { it.index == row.chapterIndex } ?: return@mapIndexedNotNull null
            if (row.bookId != bookKey || row.charStart < 0 || row.charEnd > chapter.text.length ||
                row.charEnd <= row.charStart || row.quoteText.length !in 6..600 ||
                chapter.text.substring(row.charStart.toInt(), row.charEnd.toInt()) != row.quoteText ||
                com.booknext.app.ai.ChapterIdentityPlanner.sha256(chapter.text) != row.sourceContentHash
            ) return@mapIndexedNotNull null
            com.booknext.app.ai.Passage(2_000_000 + index, chapter.index, chapter.title,
                row.charStart.toInt(), row.quoteText, chapter.text.length, row.stableChapterId,
                com.booknext.app.ai.ChapterIdentityPlanner.run { sha256(normalizeForIdentity(chapter.text)) }, row.evidenceId)
        }
        val merged = mergePassageExcerpts(excerpts, passageHits, snap)
        val combined = (merged.take(5) + linked.filterNot { proof ->
            merged.take(5).any { it.chapter == proof.chapter && it.start <= proof.start &&
                it.start + it.text.length >= proof.start + proof.text.length }
        }.take(2) + merged.drop(5)).distinctBy { it.chapter to it.start }
        val visibleExcerpts = BookCorpus.readOnly(combined, snap.pos.takeIf { guard })
            .filter { passage -> snap.chapters.firstOrNull { it.index == passage.chapter }?.let {
                com.booknext.app.ai.ChapterSourceClassifier.classify(it).kind in setOf(
                    com.booknext.app.ai.KnowledgeChapterSourceKind.BODY, com.booknext.app.ai.KnowledgeChapterSourceKind.UNKNOWN)
            } == true }
        val finalExcerpts = KnowledgeConditions.select(KnowledgeConditions.parts(question), visibleExcerpts, 8) { it.text }
        if (knowledgeContext.sumOf { it.length } > 6000) {
            val entries = knowledgeContext
            knowledgeContext = (0 until 12).map { slot ->
                entries[(slot * (entries.size - 1)) / 11].take(490)
            }.distinct()
            coverageNote += " · 摘要仅抽样提供"
            overviewInsufficient = true
        }
        val note = KnowledgeConditions.notice(question, knowledgeContext + finalExcerpts.map { it.text })
        if (note.isNotBlank()) knowledgeContext = knowledgeContext + note
        val allowSupplement = !guard && (!complete || finalExcerpts.isEmpty() || overviewInsufficient) &&
            intentRoute != AskIntent.Route.RANGE && intentRoute != AskIntent.Route.POSITIONAL
        return AskMaterial(
            lastWholeChapter = snap.pos.chapter - if (snap.pos.progression >= 1.0) 0 else 1,
            allowModelSupplement = allowSupplement,
            knowledgeComplete = complete,
            messages = ReadPrompts.askBookMessages(
                title, author, question, finalExcerpts, history, guard, knowledgeContext, coverageNote, overviewInsufficient, allowSupplement,
            ),
            excerpts = finalExcerpts,
            overviewInsufficient = overviewInsufficient,
            knowledgeCites = knowledgeCites.distinctBy { it.id },
        )
    }

    override suspend fun tool(
        tool: ReadPrompts.Tool,
        snap: AiCorpus.Snapshot,
        title: String,
        author: String,
        guard: Boolean,
        bookKey: String,
    ): ToolMaterial? {
        require(bookKey.isBlank() || snap.bookKey == bookKey) { "阅读内容已切换，请重新提问" }
        val graph = graphSnapshot(bookKey, snap, guard)
        val allowed = snap.chapters.filter { com.booknext.app.ai.ChapterSourcePolicy.isKnowledgeIndexable(
            com.booknext.app.ai.ChapterSourceClassifier.classify(it).kind) }.mapTo(hashSetOf()) { it.index }
        val toolPassages = snap.passages.filter { it.chapter in allowed }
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
                val material = BookCorpus.chapterMaterial(toolPassages, pos.chapter, if (guard) pos else null, 6000)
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
                val v2Summaries = graph?.let(::v2SummaryFacts).orEmpty()
                val v2Material = when (tool) {
                    ReadPrompts.Tool.TIMELINE -> graph?.let(::v2TimelineMaterial).orEmpty()
                    ReadPrompts.Tool.MYSTERY -> graph?.let(::v2MysteryMaterial).orEmpty()
                    else -> v2Summaries.map { it.objectText }
                }
                val summaries = if (v2Material.isNotEmpty()) {
                    v2Material
                } else if (!guard && (verdict.ok || usePartialKnowledge)) {
                    chapterKnowledge.recapMaterial(bookKey, pos.chapter)
                } else emptyList()
                coverageNote = if (v2Material.isNotEmpty()) {
                    "新版结构知识覆盖到第${pos.chapter + 1}章"
                } else {
                    verdict.note
                }
                if (summaries.isNotEmpty()) {
                    usedKnowledge = true
                    if (tool == ReadPrompts.Tool.RECAP) ReadPrompts.recapMessages(title, author, summaries)
                    else ReadPrompts.summaryToolMessages(tool, title, author, summaries, verdict.note)
                }
                else {
                    coverageNote = "知识库尚未覆盖足够章节，本次使用原文抽样"
                    BookCorpus.recapMaterial(BookCorpus.readOnly(toolPassages, pos), 7000)
                        .takeIf { it.isNotEmpty() }
                        ?.let { ReadPrompts.toolMessages(tool, title, author, chapterTitle, it) }
                }
            }
            ReadPrompts.Tool.PEOPLE -> {
                val v2People = graph?.let(::v2People).orEmpty()
                val upper = if (guard) pos.chapter else (snap.chapters.maxOfOrNull { it.index } ?: pos.chapter)
                val covered = v2People.isNotEmpty() || (
                    bookKey.isNotBlank() && KnowledgeCoverage.evaluate(
                        KnowledgeCoverage.Tool.PEOPLE,
                        chapterKnowledge.characterCompletedChapterIndices(bookKey),
                        upper,
                    ).ok
                    )
                val people = if (v2People.isNotEmpty()) v2People
                else if (!covered) emptyList()
                else if (guard) emptyList()
                else chapterKnowledge.mergedCharacters(bookKey)
                peopleViews = people.map { CharacterCard.build(it, people) }
                if (people.isNotEmpty()) {
                    usedKnowledge = true
                    ReadPrompts.peopleMessages(title, author, people)
                }
                else BookCorpus.sampleEvenly(if (guard) BookCorpus.readOnly(toolPassages, pos) else toolPassages, 7000)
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
        return ToolMaterial(messages, finalScope, peopleViews, if (guard) "$cachePart:${pos.chapter}:${pos.progression}" else cachePart, knowledgeCites)
    }

    private fun searchPool(question: String, snap: AiCorpus.Snapshot, guard: Boolean): List<com.booknext.app.ai.Passage> {
        val pool = if (guard) BookCorpus.readOnly(snap.passages, snap.pos) else snap.passages
        return BookCorpus.search(question, pool, 6).ifEmpty {
            BookCorpus.nearPosition(snap.passages, if (guard) snap.pos else null, 6)
        }
    }

    /**
     * 保留原有内存 BM25 的排序，同时补入持久化 passage 的精确命中。
     *
     * 持久化 passage 负责跨章节、跨重启的原文召回；内存检索负责当前阅读快照和
     * 已读范围的快速回退。两者都在 [snap] 的可见章节范围内，命中文本再用
     * chapterIndex + charStart/charEnd 映射回当前正文，避免旧索引文本直接作为引用。
     */
    private fun mergePassageExcerpts(
        base: List<com.booknext.app.ai.Passage>,
        hits: List<KnowledgePassageHit>,
        snap: AiCorpus.Snapshot,
    ): List<com.booknext.app.ai.Passage> {
        if (hits.isEmpty()) return base
        val extra = hits.mapIndexedNotNull { index, hit ->
            val chapter = snap.chapters.firstOrNull { it.index == hit.chapterIndex }
                ?: return@mapIndexedNotNull null
            if (hit.quote.isBlank() || hit.charStart < 0 || hit.charEnd <= hit.charStart ||
                hit.charEnd > chapter.text.length
            ) {
                return@mapIndexedNotNull null
            }
            com.booknext.app.ai.Passage(
                id = 1_000_000 + index,
                chapter = hit.chapterIndex,
                title = hit.chapterTitle.ifBlank { chapter.title },
                start = hit.charStart,
                text = hit.quote,
                chapterLength = chapter.text.length,
                stableChapterId = hit.stableChapterId, chapterHash = hit.chapterHash, sourceId = hit.passageId,
            )
        }
        return (0 until maxOf(base.size, extra.size)).flatMap { listOfNotNull(extra.getOrNull(it), base.getOrNull(it)) }
            .distinctBy { listOf(it.chapter, it.start, it.text.trim().take(80)) }
    }

    private suspend fun graphSnapshot(
        bookKey: String,
        snap: AiCorpus.Snapshot,
        guard: Boolean,
    ): KnowledgeSnapshot? {
        if (bookKey.isBlank()) return null
        val max = if (guard) snap.pos.chapter - (if (snap.pos.progression == 1.0) 0 else 1) else (snap.chapters.maxOfOrNull { it.index } ?: snap.pos.chapter)
        if (max < 0) return null
        return try {
            knowledgeRead.snapshot(KnowledgeAccessScope(bookKey, max, guard))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun v2SummaryFacts(graph: KnowledgeSnapshot) =
        graph.facts.asSequence()
            .filter { it.factType == "SUMMARY" && it.objectText.isNotBlank() }
            .sortedBy { it.chapterIndex }
            .toList()

    private fun v2TimelineMaterial(graph: KnowledgeSnapshot): List<String> =
        graph.events.asSequence()
            .mapNotNull { event ->
                val chapter = graph.eventSources
                    .filter { it.eventId == event.eventId }
                    .minOfOrNull { it.chapterIndex } ?: return@mapNotNull null
                "第${chapter + 1}章：${event.title.ifBlank { event.description }}"
            }
            .distinct()
            .toList()

    private fun v2MysteryMaterial(graph: KnowledgeSnapshot): List<String> =
        v2SummaryFacts(graph).map { fact ->
            "第${fact.chapterIndex + 1}章：${fact.objectText}"
        }

    private fun v2People(graph: KnowledgeSnapshot): List<CharacterMerger.MergedCharacter> =
        graph.entities.asSequence()
            .filter { it.entityType == "PERSON" }
            .map { entity ->
                val mentions = graph.mentions
                    .filter { it.entityId == entity.entityId }
                    .sortedBy { it.chapterIndex }
                val notes = mentions
                    .filter { it.roleInChapter.isNotBlank() }
                    .map { CharacterMerger.IndexedNote(it.chapterIndex, it.roleInChapter.trim()) }
                    .distinctBy { it.chapterIndex to it.note }
                CharacterMerger.MergedCharacter(
                    name = entity.canonicalName,
                    appearances = mentions.map { it.chapterIndex }.distinct().size,
                    firstChapter = mentions.minOfOrNull { it.chapterIndex } ?: entity.firstSeenChapterIndex,
                    lastChapter = mentions.maxOfOrNull { it.chapterIndex } ?: entity.lastSeenChapterIndex,
                    notes = notes,
                )
            }
            .filter { it.appearances > 0 || it.notes.isNotEmpty() }
            .sortedWith(compareByDescending<CharacterMerger.MergedCharacter> { it.appearances }.thenBy { it.firstChapter })
            .toList()
}
