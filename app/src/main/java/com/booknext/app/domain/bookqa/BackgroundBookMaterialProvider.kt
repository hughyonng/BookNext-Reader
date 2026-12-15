package com.booknext.app.domain.bookqa

import com.booknext.app.ai.AskIntent
import com.booknext.app.ai.BookCorpus
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.ChapterNumbering
import com.booknext.app.ai.ChapterSourceClassifier
import com.booknext.app.ai.KnowledgeChapterSourceKind
import com.booknext.app.ai.ReadPos
import com.booknext.app.data.local.db.BookDao
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.ai.Passage
import com.booknext.app.ai.ReadPrompts
import com.booknext.app.data.repository.KnowledgeAccessScope
import com.booknext.app.data.repository.KnowledgePassageSearchService
import com.booknext.app.data.repository.KnowledgeReadRepository
import com.booknext.app.data.repository.KnowledgeSearchHit
import com.booknext.app.data.repository.KnowledgeSearchService
import com.booknext.app.data.repository.KnowledgeStatusService
import javax.inject.Inject
import com.booknext.app.data.repository.KnowledgeConditions
import com.booknext.app.data.repository.KnowledgeFtsMode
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
    private val books: BookDao,
    private val sources: com.booknext.app.data.local.db.ChapterSourceMetaDao,
    private val state: KnowledgeBuildStateDao,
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
        val allIds = state.identitiesFor(bookId)
        val ids = com.booknext.app.data.repository.bodyIdentities(allIds, sources.forBook(bookId))
        val last = ids.keys.maxOrNull() ?: maxVisibleChapterIndex
        val book = books.getById(bookId)
        val pos = if (guard && book?.isFinished != true) {
            BackgroundReadingScope.position(book?.progress.orEmpty(), allIds)
                ?: throw BackgroundKnowledgeUnavailableException("无法确认这本书的已读范围")
        } else ReadPos(last, 1.0)
        val maxChapter = minOf(last, maxVisibleChapterIndex, pos.chapter)
        if (maxChapter < 0) throw BackgroundKnowledgeUnavailableException("没有可见正文")
        val ordered = ids.values.sortedBy { it.chapterIndex }.map { BookChapter(it.chapterIndex, it.title, "") }
        fun anchor(number: Int) = BookCorpus.findChapterIndexByNumber(ordered, number)
            ?: ordered.getOrNull(number - 1)?.index
        val chapterNumberIndex = ChapterNumbering.resolve(ordered).indexByNumber
        val range = AskIntent.rangeRef(question)
        val explicitChapterNumbers = Regex("""第\s*[0-9〇一二三四五六七八九十百千万零两]+\s*[章节回]""")
            .findAll(question)
            .mapNotNull { BookCorpus.parseChapterTitleNumber(it.value) }
            .distinct()
            .toList()
        val specific = explicitChapterNumbers.singleOrNull()
        val requested = when {
            range != null -> anchor(range.number)?.let {
                if (range.direction == AskIntent.RangeDirection.AFTER) (it + 1)..maxChapter
                else 0..minOf(it - 1, maxChapter)
            } ?: IntRange.EMPTY
            specific != null -> anchor(specific)?.let { it..minOf(it, maxChapter) } ?: IntRange.EMPTY
            else -> 0..maxChapter
        }
        if (requested.isEmpty()) throw BackgroundKnowledgeUnavailableException("指定章节不在可用正文范围内")
        val upper = requested.last
        val whole = if (upper == pos.chapter && pos.progression < 1.0) upper - 1 else upper
        val snapshot = if (whole >= 0) knowledgeRead.snapshot(KnowledgeAccessScope(bookId, whole, guard)) else null
        val result = passageSearch.searchKnowledgeOnly(bookId, searchHint, upper, limit = 8,
            minChapter = requested.first, progress = if (upper == pos.chapter) pos.progression else 1.0,
            mode = if (snapshot == null) KnowledgeFtsMode.PURE else KnowledgeFtsMode.ALIAS,
            aliasSnapshot = snapshot,
            chapterNumberIndex = chapterNumberIndex)
        val graphHits = snapshot?.let { knowledgeSearch.search(it, searchHint, limit = 5,
            chapterRange = requested) }.orEmpty()
        val passageHits = result.hits
        val raw = passageHits.mapNotNull { hit ->
            if (hit.chapterIndex !in requested) return@mapNotNull null
            val identity = ids[hit.chapterIndex] ?: return@mapNotNull null
            if (identity.stableChapterId != hit.stableChapterId || hit.bookId != bookId ||
                identity.normalizedContentHash != hit.chapterHash || hit.quote.isBlank()) return@mapNotNull null
            val source = BookChapter(hit.chapterIndex, identity.title, hit.quote, identity.sourceHref)
            if (ChapterSourceClassifier.classify(source).kind !in
                setOf(KnowledgeChapterSourceKind.BODY, KnowledgeChapterSourceKind.UNKNOWN)) return@mapNotNull null
            val part = Passage(hit.rank, source.index, source.title, hit.charStart, hit.quote, hit.chapterLength,
                hit.stableChapterId, hit.chapterHash, hit.passageId)
            BookCorpus.visiblePart(part, pos)
        }.distinctBy { it.chapter to it.start }
        val excerpts = KnowledgeConditions.select(KnowledgeConditions.parts(question), raw, 8) { it.text }
        val graphLines = graphHits.map(::knowledgeLine)
        val note = KnowledgeConditions.notice(question, graphLines + excerpts.map { it.text })
        val knowledgeContext = graphLines + listOf(note).filter { it.isNotBlank() }
        val knowledgeCites = graphHits.map { it.toCite() }
        val coveredTo = listOfNotNull(graphHits.maxOfOrNull { it.endChapter }, excerpts.maxOfOrNull { it.chapter }).maxOrNull()
        val evidenceCount = excerpts.size
        val hasKnowledge = done > 0 || coveredTo != null
        val policy = KnowledgeAnswerCoveragePolicy.evaluate(
            doneChapters = done,
            totalChapters = total,
            retrievedEvidenceCount = evidenceCount,
        )
        val answerCoverage = policy.copy(allowModelSupplement = !guard && policy.allowModelSupplement)
        val coverageNote = buildString {
            if (!hasKnowledge) {
                append("这本书还没有可用知识库")
            } else {
                append("知识库已完成 $done/$total 章，")
                append("本次只使用到第 ${upper + 1} 章，")
                if (coveredTo == null) {
                    append("本次没有检索到可用知识库证据")
                } else {
                    append("检索证据覆盖到第 ${coveredTo + 1} 章")
                }
            }
            if (result.trace.degraded) append("，段落检索降级")
            if (passageHits.size > excerpts.size) append("，仅定位或未采用的候选不计入引文")
            if (answerCoverage.allowModelSupplement) {
                append("；未覆盖部分允许用当前模型补充，必须标明非知识库")
            }
        }
        val displayScope = "后台知识库 · $coverageNote · 实发原文 ${excerpts.size} 条" +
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
            lastWholeChapter = whole,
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
