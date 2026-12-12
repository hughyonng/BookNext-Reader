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
)

private data class PlannedPassageChapter(
    val identity: ChapterIdentityEntity,
    val signature: String,
    val passages: List<KnowledgePassage>,
)

private data class StoredPassageChapter(
    val signature: String,
    val passageCount: Int,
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
                passages = KnowledgePassageChunker.split(chapter, identity, source.kind),
            )
        }
        if (planned.isEmpty()) return@withContext 0
        val signature = KnowledgePassageChunker.sha256(
            planned.joinToString("\u0000") { chapter ->
                "${chapter.identity.stableChapterId}:${chapter.identity.chapterIndex}:${chapter.signature}"
            },
        )
        val expectedCount = planned.sumOf { it.passages.size }
        try {
            return@withContext withConnection { c ->
                val existing = loadChapterStates(c, bookId)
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

    suspend fun search(
        bookId: String,
        query: String,
        maxVisibleChapterIndex: Int,
        limit: Int = 8,
    ): List<KnowledgePassageStoredHit> = withContext(Dispatchers.IO) {
        val match = KnowledgeSearchSchema.matchQuery(query) ?: return@withContext emptyList()
        withConnection { c ->
            c.prepare(
                "SELECT passageId,bookId,stableChapterId,chapterIndex,chapterTitle,sourceKind,sourceHref," +
                    "charStart,charEnd,substr(body,1,320) AS quotePreview," +
                    "(-bm25(`${KnowledgeSearchSchema.PASSAGE_TABLE}`)) AS score " +
                    "FROM `${KnowledgeSearchSchema.PASSAGE_TABLE}` " +
                    "WHERE `${KnowledgeSearchSchema.PASSAGE_TABLE}` MATCH ? " +
                    "AND bookId=? " +
                    "AND CAST(chapterIndex AS INTEGER)<=? " +
                    "AND sourceKind IN (?,?) " +
                    "ORDER BY bm25(`${KnowledgeSearchSchema.PASSAGE_TABLE}`) LIMIT ?",
            ).use { statement ->
                statement.bindText(1, match)
                statement.bindText(2, bookId)
                statement.bindLong(3, maxVisibleChapterIndex.toLong())
                statement.bindText(4, KnowledgeChapterSourceKind.BODY.name)
                statement.bindText(5, KnowledgeChapterSourceKind.UNKNOWN.name)
                statement.bindLong(6, limit.toLong())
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

    private fun deleteBookPassages(c: SQLiteConnection, bookId: String) {
        c.prepare("DELETE FROM `${KnowledgeSearchSchema.PASSAGE_TABLE}` WHERE bookId=?").use {
            it.bindText(1, bookId)
            it.step()
        }
    }

    private fun deleteChapterPassages(c: SQLiteConnection, bookId: String, stableChapterId: String) {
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
        c.prepare(KnowledgeSearchSchema.CREATE_PASSAGES).use { it.step() }
        c.prepare(KnowledgeSearchSchema.CREATE_PASSAGE_BOOKS).use { it.step() }
        c.prepare(KnowledgeSearchSchema.CREATE_PASSAGE_CHAPTERS).use { it.step() }
        c.prepare(KnowledgeSearchSchema.CREATE_PASSAGE_CHAPTERS_INDEX).use { it.step() }
    }
}
