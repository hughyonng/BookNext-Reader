package com.booknext.app.data.repository

import android.content.Context
import android.util.Log
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.ChapterSourceClassifier
import com.booknext.app.ai.KnowledgeChapterSourceKind
import com.booknext.app.ai.KnowledgePassage
import com.booknext.app.ai.KnowledgePassageChunker
import com.booknext.app.data.local.db.ChapterIdentityEntity
import com.booknext.app.data.local.db.KnowledgeSearchSchema
import com.booknext.app.data.local.db.SqliteVecNative
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class KnowledgePassageStoredHit(
    val passageId: String,
    val bookId: String,
    val stableChapterId: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val sourceKind: KnowledgeChapterSourceKind,
    val sourceHref: String,
    val charStart: Int,
    val charEnd: Int,
    val score: Double,
    /** FTS 索引里的安全预览；后台问答不能依赖这里还原原文。 */
    val quotePreview: String = "",
    val original: String = "",
    val chapterLength: Int = 0,
    val chapterHash: String = "",

)

data class KnowledgePassageIndexState(
    val bookId: String,
    val exists: Boolean,
    val signature: String?,
    val chunkerVersion: Int?,
    val metadataPassageCount: Int?,
    val actualPassageCount: Int,
    val chapterCount: Int,
    val sourceCount: Int,
)

private data class PlannedPassageChapter(
    val identity: ChapterIdentityEntity,
    val signature: String,
    val length: Int,
    val passages: List<KnowledgePassage>,
)

private data class StoredPassageChapter(
    val signature: String,
    val passageCount: Int,
)

private data class SourceAttachment(
    val original: String,
    val chapterLength: Int,
    val chapterHash: String,
)

/**
 * 独立 knowledge_search.db 中的 passage 索引。
 *
 * FTS 表保存规范化检索副本；检索命中后用 chapterIndex + charStart/charEnd 从书籍源回读，
 * 因此引用始终指向当前正文，而不是索引里可能过期的副本。
 */
@Singleton
class KnowledgePassageStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val databaseFile = File(context.filesDir, "knowledge_search.db")
    private val mutex = Mutex()
    private var connection: SQLiteConnection? = null

    suspend fun backfillOnOpen(bookId: String, chapters: List<BookChapter>, identities: List<ChapterIdentityEntity>) =
        withContext(Dispatchers.IO) {
            if (identities.isEmpty()) return@withContext
            val byIndex = chapters.associateBy { it.index }
            val missing = withConnection { c ->
                val saved = c.prepare("SELECT chunkerVersion,passageCount FROM " + KnowledgeSearchSchema.PASSAGE_BOOKS + " WHERE bookId=?").use {
                    it.bindText(1, bookId)
                    if (it.step() && it.getInt(0) == KnowledgeSearchSchema.PASSAGE_CHUNKER_VERSION) it.getInt(1) else -1
                }
                val states = loadChapterStates(c, bookId)
                val expected = identities.mapNotNull { id ->
                    val ch = byIndex[id.chapterIndex] ?: return@mapNotNull null
                    val kind = ChapterSourceClassifier.classify(ch).kind
                    if (kind != KnowledgeChapterSourceKind.BODY && kind != KnowledgeChapterSourceKind.UNKNOWN)
                        return@mapNotNull null
                    id.stableChapterId to chapterSignature(id, ch, kind)
                }.toMap()
                states.keys != expected.keys || expected.any { (id, value) -> states[id]?.signature != value } ||
                    saved < 0 || saved != countPassages(c, bookId) ||
                    c.prepare("SELECT COUNT(*) FROM passage_source WHERE book=?").use {
                        it.bindText(1, bookId)
                        it.step()
                        it.getInt(0) != saved
                    }
            }
            if (!missing) return@withContext
            val current = identities.all { id ->
                val chapter = byIndex[id.chapterIndex] ?: return@all false
                com.booknext.app.ai.ChapterIdentityPlanner.run {
                    sha256(normalizeForIdentity(chapter.text)) == id.normalizedContentHash
                }
            }
            if (current) indexBook(bookId, chapters, identities)
        }

    suspend fun indexBook(
        bookId: String,
        chapters: List<BookChapter>,
        identities: List<ChapterIdentityEntity>,
    ): Int = withContext(Dispatchers.IO) {
        if (bookId.isBlank() || chapters.isEmpty()) return@withContext 0
        val identityByIndex = identities.associateBy { it.chapterIndex }
        val planned = chapters.sortedBy { it.index }.mapNotNull { chapter ->
            val identity = identityByIndex[chapter.index] ?: return@mapNotNull null
            val source = ChapterSourceClassifier.classify(chapter)
            if (source.kind != KnowledgeChapterSourceKind.BODY &&
                source.kind != KnowledgeChapterSourceKind.UNKNOWN
            ) {
                return@mapNotNull null
            }
            val signature = chapterSignature(identity, chapter, source.kind)
            PlannedPassageChapter(
                identity = identity,
                signature = signature,
                length = chapter.text.length,
                passages = KnowledgePassageChunker.split(chapter, identity, source.kind),
            )
        }

        val signature = KnowledgePassageChunker.sha256(
            planned.joinToString("\u0000") { chapter ->
                "${chapter.identity.stableChapterId}:${chapter.identity.chapterIndex}:${chapter.signature}"
            },
        )
        val expectedCount = planned.sumOf { it.passages.size }
        try {
            return@withContext withConnection { c ->
                val existing = loadChapterStates(c, bookId).toMutableMap()
                c.prepare("SELECT chapter,COUNT(*) FROM passage_source WHERE book=? GROUP BY chapter").use {
                    it.bindText(1, bookId)
                    val counts = mutableMapOf<String, Int>()
                    while (it.step()) counts[it.getText(0)] = it.getInt(1)
                    existing.keys.toList().forEach { key ->
                        val info = existing.getValue(key)
                        if (info.passageCount != (counts[key] ?: 0)) existing[key] = info.copy(signature = "")
                    }
                }
                val actualCount = countPassages(c, bookId)
                val allCurrent = bookSignature(c, bookId) == signature &&
                    existing.size == planned.size &&
                    actualCount == expectedCount &&
                    planned.all { chapter ->
                        existing[chapter.identity.stableChapterId]?.let { state ->
                            state.signature == chapter.signature && state.passageCount == chapter.passages.size
                        } == true
                    }
                if (allCurrent) return@withConnection 0

                val metadataCount = existing.values.sumOf { it.passageCount }
                val canIncrement = bookSignature(c, bookId) != null &&
                    existing.isNotEmpty() &&
                    actualCount == metadataCount
                val fullRebuild = !canIncrement
                val wantedIds = planned.map { it.identity.stableChapterId }.toSet()
                val changed = planned.filter { chapter ->
                    existing[chapter.identity.stableChapterId]?.let { state ->
                        state.signature != chapter.signature || state.passageCount != chapter.passages.size
                    } ?: true
                }
                val toInsert = if (fullRebuild) planned else changed
                val toDelete = if (fullRebuild) {
                    emptyList()
                } else {
                    (existing.keys - wantedIds) + changed.map { it.identity.stableChapterId }
                }.distinct()
                c.prepare("BEGIN IMMEDIATE").use { it.step() }
                try {
                    if (fullRebuild) {
                        deleteBookPassages(c, bookId)
                        c.prepare(
                            "DELETE FROM `${KnowledgeSearchSchema.PASSAGE_CHAPTERS}` WHERE bookId=?",
                        ).use {
                            it.bindText(1, bookId)
                            it.step()
                        }
                    } else {
                        toDelete.forEach { stableChapterId ->
                            deleteChapterPassages(c, bookId, stableChapterId)
                            c.prepare(
                                "DELETE FROM `${KnowledgeSearchSchema.PASSAGE_CHAPTERS}` " +
                                    "WHERE bookId=? AND stableChapterId=?",
                            ).use {
                                it.bindText(1, bookId)
                                it.bindText(2, stableChapterId)
                                it.step()
                            }
                        }
                    }
                    toInsert.forEach { chapter ->
                        insertPassages(c, chapter.passages)
                        saveSources(c, chapter)
                        c.prepare(
                            "INSERT OR REPLACE INTO `${KnowledgeSearchSchema.PASSAGE_CHAPTERS}` " +
                                "(bookId,stableChapterId,chapterIndex,signature,passageCount,updatedAt) " +
                                "VALUES(?,?,?,?,?,?)",
                        ).use {
                            it.bindText(1, bookId)
                            it.bindText(2, chapter.identity.stableChapterId)
                            it.bindLong(3, chapter.identity.chapterIndex.toLong())
                            it.bindText(4, chapter.signature)
                            it.bindLong(5, chapter.passages.size.toLong())
                            it.bindLong(6, System.currentTimeMillis())
                            it.step()
                        }
                    }
                    c.prepare(
                        "INSERT OR REPLACE INTO `${KnowledgeSearchSchema.PASSAGE_BOOKS}` " +
                            "(bookId,signature,chunkerVersion,passageCount,updatedAt) VALUES(?,?,?,?,?)",
                    ).use {
                        it.bindText(1, bookId)
                        it.bindText(2, signature)
                        it.bindLong(3, KnowledgeSearchSchema.PASSAGE_CHUNKER_VERSION.toLong())
                        it.bindLong(4, expectedCount.toLong())
                        it.bindLong(5, System.currentTimeMillis())
                        it.step()
                    }
                    c.prepare("COMMIT").use { it.step() }
                } catch (t: Throwable) {
                    runCatching { c.prepare("ROLLBACK").use { it.step() } }
                    throw t
                }
                toInsert.sumOf { it.passages.size }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e("BookNext", "段落搜索索引写入失败", e)
            throw e
        }
    }

    suspend fun ranked(
        bookId: String, query: String, maxChapter: Int, depth: Int = 32, minChapter: Int = 0,
        progress: Double = 1.0, expanded: String = query,
    ): List<KnowledgePassageStoredHit> {
        if (depth <= 0 || maxChapter < minChapter || !progress.isFinite()) return emptyList()
        return rankedWithDiagnostics(
            bookId = bookId,
            query = query,
            maxChapter = maxChapter,
            depth = depth,
            minChapter = minChapter,
            progress = progress,
            mode = if (expanded != query) KnowledgeFtsMode.ALIAS else KnowledgeFtsMode.PURE,
            aliasPlan = legacyAliasPlan(query, expanded),
        ).hits
    }

    /**
     * 纯 FTS 的计划、分支、合并入口。生产服务与验收测试必须共用该入口。
     */
    suspend fun rankedWithDiagnostics(
        bookId: String,
        query: String,
        maxChapter: Int,
        depth: Int = 32,
        minChapter: Int = 0,
        progress: Double = 1.0,
        mode: KnowledgeFtsMode = KnowledgeFtsMode.PURE,
        aliasPlan: KnowledgeAliasQueryPlan? = null,
        includeBranchCandidates: Boolean = false,
        chapterNumberIndex: Map<Int, Int> = emptyMap(),
        planOverride: KnowledgeFtsQueryPlan? = null,
        supplementalBranchHits: List<KnowledgeFtsBranchHit> = emptyList(),
    ): KnowledgeFtsRankedResult {
        val planStarted = System.nanoTime()
        val plan = planOverride ?: KnowledgeFtsQueryPlanner.plan(
            query = query,
            depth = depth,
            resultLimit = KnowledgeRetrievalProfiles.PRODUCTION.resultLimit,
            mode = mode,
            aliasPlan = aliasPlan,
            chapterNumberIndex = chapterNumberIndex,
        )
        val planMs = (System.nanoTime() - planStarted) / 1_000_000.0
        if (depth <= 0 || maxChapter < minChapter || !progress.isFinite()) {
            return emptyRankedResult(plan)
        }
        if (plan.branches.isEmpty()) return emptyRankedResult(plan)
        return withContext(Dispatchers.IO) {
            withConnection { c ->
                c.prepare("BEGIN").use { it.step() }
                try {
                    val sqlStarted = System.nanoTime()
                    val rawBranches = plan.branches.map { branch ->
                        val started = System.nanoTime()
                        val hits = searchExpression(
                            c = c,
                            bookId = bookId,
                            match = branch.matchExpression,
                            maxVisibleChapterIndex = branch.fixedChapterIndex?.let { minOf(it, maxChapter) } ?: maxChapter,
                            limit = branch.limit,
                            minChapter = branch.fixedChapterIndex?.let { maxOf(it, minChapter) } ?: minChapter,
                            progress = progress,
                        )
                        Triple(branch, hits, (System.nanoTime() - started) / 1_000_000.0)
                    }
                    val sqlMs = (System.nanoTime() - sqlStarted) / 1_000_000.0
                    val sourceLoadStarted = System.nanoTime()
                    val attachments = loadSourceAttachments(
                        c = c,
                        bookId = bookId,
                        hits = rawBranches.flatMap { it.second },
                    )
                    val sourceLoadMs = (System.nanoTime() - sourceLoadStarted) / 1_000_000.0
                    val attachStarted = System.nanoTime()
                    val branchHits = rawBranches.map { (branch, raw, elapsedMs) ->
                        val hits = raw.mapNotNull { rawHit ->
                            clipToProgress(attachSource(rawHit, attachments), maxChapter, progress)
                        }
                        KnowledgeFtsBranchHit(branch, hits, elapsedMs)
                    }
                    val attachMs = (System.nanoTime() - attachStarted) / 1_000_000.0
                    val stageBeforeMerge = KnowledgeFtsStageTimings(
                        planMs = planMs,
                        sqlMs = sqlMs,
                        sourceLoadMs = sourceLoadMs,
                        attachMs = attachMs,
                    )
                    val mergeStarted = System.nanoTime()
                    val merged = KnowledgeFtsCoverageMerger.merge(
                        plan = plan,
                        branchHits = branchHits + supplementalBranchHits,
                        includeBranchCandidates = includeBranchCandidates,
                        stageTimings = stageBeforeMerge,
                    )
                    val mergeMs = (System.nanoTime() - mergeStarted) / 1_000_000.0
                    c.prepare("COMMIT").use { it.step() }
                    KnowledgeFtsRankedResult(
                        hits = merged.candidates,
                        plan = plan,
                        diagnostics = merged.diagnostics.copy(
                            stageTimings = stageBeforeMerge.copy(mergeMs = mergeMs),
                        ),
                    )
                } catch (t: Throwable) {
                    runCatching { c.prepare("ROLLBACK").use { it.step() } }
                    throw t
                }
            }
        }
    }

    private fun emptyRankedResult(plan: KnowledgeFtsQueryPlan) = KnowledgeFtsRankedResult(
        hits = emptyList(),
        plan = plan,
        diagnostics = KnowledgeFtsRunDiagnostics(
            planKind = plan.kind,
            conditionCount = plan.conditions.size,
            branches = emptyList(),
            rawCandidateCount = 0,
            uniqueCandidateCount = 0,
            candidateCount = 0,
            duplicateOccurrences = 0,
            nearDuplicatesDropped = 0,
            cutoffDropped = 0,
            conditions = plan.conditions.map {
                KnowledgeFtsConditionSelection(it.index, null, null, false)
            },
            expanded = plan.expanded,
            acceptedAliases = plan.aliasPlan?.acceptedAliases.orEmpty(),
            rejectedAliasCounts = plan.aliasPlan?.rejectionCounts.orEmpty(),
            relaxed = plan.relaxed,
        ),
    )

    suspend fun search(
        bookId: String,
        query: String,
        maxVisibleChapterIndex: Int,
        limit: Int = 8,
        minChapter: Int = 0,
        progress: Double = 1.0,
    ): List<KnowledgePassageStoredHit> = withContext(Dispatchers.IO) {
        if (limit <= 0 || !progress.isFinite()) return@withContext emptyList()
        val match = KnowledgeLexicalPlan.match(query) ?: return@withContext emptyList()
        withConnection { c ->
            val raw = searchExpression(c, bookId, match, maxVisibleChapterIndex, limit, minChapter, progress)
            val attachments = loadSourceAttachments(c, bookId, raw)
            raw.map { attachSource(it, attachments) }
        }
    }

    private fun searchExpression(
        c: SQLiteConnection,
        bookId: String,
        match: String,
        maxVisibleChapterIndex: Int,
        limit: Int,
        minChapter: Int,
        progress: Double,
    ): List<KnowledgePassageStoredHit> {
        val partialProgress = progress < 1.0
        val progressClause = if (partialProgress) {
            "AND (CAST(chapterIndex AS INTEGER) < ? OR CAST(charStart AS INTEGER) < " +
                "(SELECT CAST(len * ? AS INTEGER) FROM passage_source WHERE id=passageId AND book=bookId)) "
        } else {
            ""
        }
        val sql = "SELECT passageId,bookId,stableChapterId,chapterIndex,chapterTitle,sourceKind,sourceHref," +
            "charStart,charEnd,substr(body,1,320) AS quotePreview," +
            "(-bm25(`${KnowledgeSearchSchema.PASSAGE_TABLE}`)) AS score " +
            "FROM `${KnowledgeSearchSchema.PASSAGE_TABLE}` " +
            "WHERE `${KnowledgeSearchSchema.PASSAGE_TABLE}` MATCH ? " +
            "AND bookId=? " +
            "AND CAST(chapterIndex AS INTEGER)<=? AND CAST(chapterIndex AS INTEGER)>=? " +
            "AND sourceKind IN (?,?) " +
            progressClause +
            "ORDER BY bm25(`${KnowledgeSearchSchema.PASSAGE_TABLE}`), passageId LIMIT ?"
        return c.prepare(sql).use { statement ->
            statement.bindText(1, match)
            statement.bindText(2, bookId)
            statement.bindLong(3, maxVisibleChapterIndex.toLong())
            statement.bindLong(4, minChapter.toLong())
            statement.bindText(5, KnowledgeChapterSourceKind.BODY.name)
            statement.bindText(6, KnowledgeChapterSourceKind.UNKNOWN.name)
            var limitIndex = 7
            if (partialProgress) {
                statement.bindLong(7, maxVisibleChapterIndex.toLong())
                statement.bindDouble(8, progress.coerceIn(0.0, 1.0))
                limitIndex = 9
            }
            statement.bindLong(limitIndex, limit.toLong())
            buildList {
                while (statement.step()) {
                    val kind = runCatching {
                        KnowledgeChapterSourceKind.valueOf(statement.getText(5))
                    }.getOrDefault(KnowledgeChapterSourceKind.UNKNOWN)
                    add(
                        KnowledgePassageStoredHit(
                            passageId = statement.getText(0),
                            bookId = statement.getText(1),
                            stableChapterId = statement.getText(2),
                            chapterIndex = statement.getInt(3),
                            chapterTitle = statement.getText(4),
                            sourceKind = kind,
                            sourceHref = statement.getText(6),
                            charStart = statement.getInt(7),
                            charEnd = statement.getInt(8),
                            score = statement.getDouble(10),
                            quotePreview = statement.getText(9),
                        ),
                    )
                }
            }
        }
    }

    private fun clipToProgress(
        hit: KnowledgePassageStoredHit,
        maxChapter: Int,
        progress: Double,
    ): KnowledgePassageStoredHit? {
        if (hit.original.isBlank() || hit.chapterLength <= 0) return null
        if (hit.chapterIndex != maxChapter || progress >= 1.0) return hit
        val end = (hit.chapterLength * progress.coerceIn(0.0, 1.0)).toInt()
        var size = (end - hit.charStart).coerceAtMost(hit.original.length)
        if (size <= 0) return null
        if (hit.original[size - 1].isHighSurrogate()) size--
        val prefix = hit.original.take(size)
        return if (prefix.isBlank()) null else hit.copy(
            original = prefix,
            charEnd = hit.charStart + size,
            quotePreview = "",
        )
    }

    private fun legacyAliasPlan(query: String, expanded: String): KnowledgeAliasQueryPlan? {
        if (expanded == query) return null
        val additions = expanded.removePrefix(query).trim().split(" ")
            .map { it.trim() }
            .filter { it.length >= 2 }
            .distinct()
        if (additions.isEmpty()) return null
        val branches = additions.take(2).map { addition ->
            KnowledgeAliasBranch(
                queryText = "$query $addition",
                replacementName = addition,
                matchedName = "",
                entityId = "",
            )
        }
        return KnowledgeAliasQueryPlan(
            original = query,
            branches = branches,
            matchedEntityIds = emptySet(),
            acceptedAliases = additions,
            rejections = emptyList(),
        )
    }

    suspend fun findById(bookId: String, passageId: String): KnowledgePassageStoredHit? =
        withContext(Dispatchers.IO) {
            if (bookId.isBlank() || passageId.isBlank()) return@withContext null
            withConnection { c ->
                c.prepare(
                    "SELECT passageId,bookId,stableChapterId,chapterIndex,chapterTitle,sourceKind,sourceHref," +
                        "charStart,charEnd,substr(body,1,320) FROM `${KnowledgeSearchSchema.PASSAGE_TABLE}` " +
                        "WHERE bookId=? AND passageId=? LIMIT 1",
                ).use { statement ->
                    statement.bindText(1, bookId)
                    statement.bindText(2, passageId)
                    if (!statement.step()) return@use null
                    val kind = runCatching {
                        KnowledgeChapterSourceKind.valueOf(statement.getText(5))
                    }.getOrDefault(KnowledgeChapterSourceKind.UNKNOWN)
                    KnowledgePassageStoredHit(
                        passageId = statement.getText(0),
                        bookId = statement.getText(1),
                        stableChapterId = statement.getText(2),
                        chapterIndex = statement.getInt(3),
                        chapterTitle = statement.getText(4),
                        sourceKind = kind,
                        sourceHref = statement.getText(6),
                        charStart = statement.getInt(7),
                        charEnd = statement.getInt(8),
                        score = 0.0,
                        quotePreview = statement.getText(9),
                    )
                }
            }
        }

    internal suspend fun passagesCoveringEvidence(
        bookId: String,
        spans: List<KnowledgeEventEvidenceSpan>,
        maxVisibleChapterIndex: Int,
        minChapter: Int = 0,
        progress: Double = 1.0,
    ): List<KnowledgePassageStoredHit> = withContext(Dispatchers.IO) {
        if (bookId.isBlank() || spans.isEmpty() || maxVisibleChapterIndex < minChapter) {
            return@withContext emptyList()
        }
        withConnection { c ->
            val rowsByChapter = mutableMapOf<Int, List<KnowledgePassageStoredHit>>()
            for (chapter in spans.map { it.chapterIndex }.distinct()) {
                if (chapter < minChapter || chapter > maxVisibleChapterIndex) continue
                val rows = mutableListOf<KnowledgePassageStoredHit>()
                c.prepare(
                    "SELECT passageId,bookId,stableChapterId,chapterIndex,chapterTitle,sourceKind,sourceHref," +
                        "charStart,charEnd,substr(body,1,320) FROM `${KnowledgeSearchSchema.PASSAGE_TABLE}` " +
                        "WHERE bookId=? AND CAST(chapterIndex AS INTEGER)=? " +
                        "ORDER BY CAST(charStart AS INTEGER)",
                ).use { statement ->
                    statement.bindText(1, bookId)
                    statement.bindLong(2, chapter.toLong())
                    while (statement.step()) {
                        val kind = runCatching {
                            KnowledgeChapterSourceKind.valueOf(statement.getText(5))
                        }.getOrDefault(KnowledgeChapterSourceKind.UNKNOWN)
                        rows += KnowledgePassageStoredHit(
                            passageId = statement.getText(0),
                            bookId = statement.getText(1),
                            stableChapterId = statement.getText(2),
                            chapterIndex = statement.getInt(3),
                            chapterTitle = statement.getText(4),
                            sourceKind = kind,
                            sourceHref = statement.getText(6),
                            charStart = statement.getInt(7),
                            charEnd = statement.getInt(8),
                            score = 0.0,
                            quotePreview = statement.getText(9),
                        )
                    }
                }
                rowsByChapter[chapter] = rows
            }
            val ordered = linkedMapOf<String, KnowledgePassageStoredHit>()
            for (span in spans) {
                val rows = rowsByChapter[span.chapterIndex] ?: continue
                val best = rows
                    .asSequence()
                    .filter { it.charStart <= span.charStart && it.charEnd >= span.charEnd }
                    .minByOrNull { it.charEnd - it.charStart }
                    ?: continue
                ordered.putIfAbsent(best.passageId, best)
            }
            val unique = ordered.values.toList()
            val attachments = loadSourceAttachments(c, bookId, unique)
            unique.mapNotNull { hit ->
                clipToProgress(attachSource(hit, attachments), maxVisibleChapterIndex, progress)
            }
        }
    }

    /** 用于隔离库生命周期测试和诊断的只读元数据，不修改索引。 */
    suspend fun indexState(bookId: String): KnowledgePassageIndexState = withContext(Dispatchers.IO) {
        withConnection { c ->
            val meta = c.prepare(
                "SELECT signature,chunkerVersion,passageCount FROM `${KnowledgeSearchSchema.PASSAGE_BOOKS}` " +
                    "WHERE bookId=? LIMIT 1",
            ).use { statement ->
                statement.bindText(1, bookId)
                if (statement.step()) {
                    Triple(statement.getText(0), statement.getInt(1), statement.getInt(2))
                } else {
                    null
                }
            }
            val sources = c.prepare("SELECT COUNT(*) FROM passage_source WHERE book=?").use { statement ->
                statement.bindText(1, bookId)
                if (statement.step()) statement.getInt(0) else 0
            }
            KnowledgePassageIndexState(
                bookId = bookId,
                exists = meta != null,
                signature = meta?.first,
                chunkerVersion = meta?.second,
                metadataPassageCount = meta?.third,
                actualPassageCount = countPassages(c, bookId),
                chapterCount = loadChapterStates(c, bookId).size,
                sourceCount = sources,
            )
        }
    }

    suspend fun deleteBook(bookId: String) = withContext(Dispatchers.IO) {
        withConnection { c ->
            c.prepare("BEGIN IMMEDIATE").use { it.step() }
            try {
                deleteBookPassages(c, bookId)
                c.prepare("DELETE FROM `${KnowledgeSearchSchema.PASSAGE_BOOKS}` WHERE bookId=?").use {
                    it.bindText(1, bookId)
                    it.step()
                }
                c.prepare("DELETE FROM `${KnowledgeSearchSchema.PASSAGE_CHAPTERS}` WHERE bookId=?").use {
                    it.bindText(1, bookId)
                    it.step()
                }
                c.prepare("COMMIT").use { it.step() }
            } catch (t: Throwable) {
                runCatching { c.prepare("ROLLBACK").use { it.step() } }
                throw t
            }
        }
    }

    private fun chapterSignature(
        identity: ChapterIdentityEntity,
        chapter: BookChapter,
        sourceKind: KnowledgeChapterSourceKind,
    ): String = KnowledgePassageChunker.sha256(
        listOf(
            "source-v1", KnowledgePassageChunker.sha256(chapter.text),
            identity.stableChapterId,
            identity.chapterIndex.toString(),
            identity.title,
            identity.normalizedContentHash,
            chapter.title,
            chapter.href,
            sourceKind.name,
            KnowledgeSearchSchema.PASSAGE_CHUNKER_VERSION.toString(),
        ).joinToString("\u0000"),
    )

    private fun bookSignature(
        c: SQLiteConnection,
        bookId: String,
    ): String? = c.prepare(
        "SELECT signature FROM `${KnowledgeSearchSchema.PASSAGE_BOOKS}` " +
            "WHERE bookId=? AND chunkerVersion=? LIMIT 1",
    ).use { statement ->
        statement.bindText(1, bookId)
        statement.bindLong(2, KnowledgeSearchSchema.PASSAGE_CHUNKER_VERSION.toLong())
        if (statement.step()) statement.getText(0) else null
    }

    private fun loadChapterStates(
        c: SQLiteConnection,
        bookId: String,
    ): Map<String, StoredPassageChapter> = c.prepare(
        "SELECT stableChapterId,signature,passageCount FROM `${KnowledgeSearchSchema.PASSAGE_CHAPTERS}` WHERE bookId=?",
    ).use { statement ->
        statement.bindText(1, bookId)
        buildMap {
            while (statement.step()) {
                put(
                    statement.getText(0),
                    StoredPassageChapter(statement.getText(1), statement.getInt(2)),
                )
            }
        }
    }

    private fun countPassages(c: SQLiteConnection, bookId: String): Int = c.prepare(
        "SELECT COUNT(*) FROM `${KnowledgeSearchSchema.PASSAGE_TABLE}` WHERE bookId=?",
    ).use { statement ->
        statement.bindText(1, bookId)
        if (statement.step()) statement.getInt(0) else 0
    }

    private fun saveSources(c: SQLiteConnection, chapter: PlannedPassageChapter) {
        c.prepare("INSERT OR REPLACE INTO passage_source VALUES(?,?,?,?,?,?)").use { stmt ->
            for (row in chapter.passages) {
                val out = java.io.ByteArrayOutputStream()
                java.util.zip.GZIPOutputStream(out).use { it.write(row.text.toByteArray()) }
                stmt.bindText(1, row.passageId)
                stmt.bindText(2, row.bookId)
                stmt.bindText(3, row.stableChapterId)
                stmt.bindText(4, chapter.identity.normalizedContentHash)
                stmt.bindLong(5, chapter.length.toLong())
                stmt.bindBlob(6, out.toByteArray())
                stmt.step()
                stmt.reset()
            }
        }
    }

    private fun loadSourceAttachments(
        c: SQLiteConnection,
        bookId: String,
        hits: List<KnowledgePassageStoredHit>,
    ): Map<String, SourceAttachment> {
        val ids = hits.map { it.passageId }.distinct()
        if (ids.isEmpty()) return emptyMap()
        val placeholders = ids.joinToString(",") { "?" }
        val result = linkedMapOf<String, SourceAttachment>()
        c.prepare(
            "SELECT id,hash,len,body FROM passage_source WHERE book=? AND id IN ($placeholders)",
        ).use { statement ->
            statement.bindText(1, bookId)
            ids.forEachIndexed { index, id -> statement.bindText(index + 2, id) }
            while (statement.step()) {
                val raw = try {
                    java.util.zip.GZIPInputStream(statement.getBlob(3).inputStream()).bufferedReader().use { reader ->
                        reader.readText()
                    }
                } catch (_: java.io.IOException) {
                    continue
                }
                result[statement.getText(0)] = SourceAttachment(
                    original = raw,
                    chapterLength = statement.getInt(2),
                    chapterHash = statement.getText(1),
                )
            }
        }
        return result
    }

    private fun attachSource(
        hit: KnowledgePassageStoredHit,
        attachments: Map<String, SourceAttachment>,
    ): KnowledgePassageStoredHit {
        val source = attachments[hit.passageId] ?: return hit
        return if (hit.charEnd > source.chapterLength ||
            !hit.matchesSource(source.chapterHash, source.original)
        ) {
            hit
        } else {
            hit.copy(
                original = source.original,
                chapterLength = source.chapterLength,
                chapterHash = source.chapterHash,
            )
        }
    }

    private fun deleteBookPassages(c: SQLiteConnection, bookId: String) {
        c.prepare("DELETE FROM passage_source WHERE book=?").use { it.bindText(1, bookId); it.step() }
        c.prepare("DELETE FROM `${KnowledgeSearchSchema.PASSAGE_TABLE}` WHERE bookId=?").use {
            it.bindText(1, bookId)
            it.step()
        }
    }

    private fun deleteChapterPassages(c: SQLiteConnection, bookId: String, stableChapterId: String) {
        c.prepare("DELETE FROM passage_source WHERE book=? AND chapter=?").use {
            it.bindText(1, bookId)
            it.bindText(2, stableChapterId)
            it.step()
        }
        c.prepare(
            "DELETE FROM `${KnowledgeSearchSchema.PASSAGE_TABLE}` " +
                "WHERE bookId=? AND stableChapterId=?",
        ).use {
            it.bindText(1, bookId)
            it.bindText(2, stableChapterId)
            it.step()
        }
    }

    private fun insertPassages(c: SQLiteConnection, passages: List<KnowledgePassage>) {
        c.prepare(
            "INSERT INTO `${KnowledgeSearchSchema.PASSAGE_TABLE}` (" +
                "passageId,bookId,stableChapterId,chapterIndex,chapterTitle,sourceKind,sourceHref," +
                "passageIndex,charStart,charEnd,contentHash,body) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
        ).use { insert ->
            passages.forEach { passage ->
                insert.bindText(1, passage.passageId)
                insert.bindText(2, passage.bookId)
                insert.bindText(3, passage.stableChapterId)
                insert.bindLong(4, passage.chapterIndex.toLong())
                insert.bindText(5, passage.chapterTitle)
                insert.bindText(6, passage.sourceKind.name)
                insert.bindText(7, passage.sourceHref)
                insert.bindLong(8, passage.passageIndex.toLong())
                insert.bindLong(9, passage.charStart.toLong())
                insert.bindLong(10, passage.charEnd.toLong())
                insert.bindText(11, passage.contentHash)
                insert.bindText(
                    12,
                    KnowledgeSearchSchema.pretokenize(passage.chapterTitle + " " + passage.text),
                )
                insert.step()
                insert.reset()
            }
        }
    }

    private suspend fun <T> withConnection(block: (SQLiteConnection) -> T): T = mutex.withLock {
        SqliteVecNative.ensureRegistered()
        val c = connection ?: BundledSQLiteDriver().open(databaseFile.absolutePath).also { opened ->
            try {
                ensureSchema(opened)
                connection = opened
            } catch (t: Throwable) {
                runCatching { opened.close() }
                throw t
            }
        }
        try {
            block(c)
        } catch (t: Throwable) {
            runCatching {
                c.close()
                connection = null
            }
            throw t
        }
    }

    private fun ensureSchema(c: SQLiteConnection) {
        val currentVersion = c.prepare("PRAGMA user_version").use { statement ->
            if (statement.step()) statement.getInt(0) else 0
        }
        if (currentVersion < KnowledgeSearchSchema.PASSAGE_SCHEMA_VERSION) {
            c.prepare(KnowledgeSearchSchema.DROP_PASSAGES).use { it.step() }
            c.prepare("DROP TABLE IF EXISTS `${KnowledgeSearchSchema.PASSAGE_BOOKS}`").use { it.step() }
            c.prepare("DROP TABLE IF EXISTS `${KnowledgeSearchSchema.PASSAGE_CHAPTERS}`").use { it.step() }
            c.prepare(
                "PRAGMA user_version = ${KnowledgeSearchSchema.PASSAGE_SCHEMA_VERSION}",
            ).use { it.step() }
        }
        c.prepare("CREATE TABLE IF NOT EXISTS passage_source(id TEXT PRIMARY KEY, book TEXT, chapter TEXT, hash TEXT, len INTEGER, body BLOB)").use { it.step() }
        c.prepare("CREATE INDEX IF NOT EXISTS passage_source_book ON passage_source(book,chapter)").use { it.step() }
        c.prepare(KnowledgeSearchSchema.CREATE_PASSAGES).use { it.step() }
        c.prepare(KnowledgeSearchSchema.CREATE_PASSAGE_BOOKS).use { it.step() }
        c.prepare(KnowledgeSearchSchema.CREATE_PASSAGE_CHAPTERS).use { it.step() }
        c.prepare(KnowledgeSearchSchema.CREATE_PASSAGE_CHAPTERS_INDEX).use { it.step() }
    }
}

internal fun KnowledgePassageStoredHit.matchesSource(hash: String, raw: String): Boolean {
    if (charStart < 0 || raw.isBlank() || raw.length != charEnd - charStart) return false
    val content = KnowledgePassageChunker.sha256("$hash\u0000$charStart\u0000$charEnd\u0000$raw")
    return passageId == KnowledgePassageChunker.sha256("$bookId\u0000$stableChapterId\u0000$content")
}
