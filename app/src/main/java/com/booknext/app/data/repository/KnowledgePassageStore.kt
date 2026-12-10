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
)

/**
 * 独立 knowledge_search.db 中的 passage 索引。
 *
 * 原文不存进 FTS 表；检索命中后用 chapterIndex + charStart/charEnd 从书籍源回读。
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
        val passages = ArrayList<KnowledgePassage>()
        val signatureParts = ArrayList<String>()
        chapters.sortedBy { it.index }.forEach { chapter ->
            val identity = identityByIndex[chapter.index] ?: return@forEach
            val source = ChapterSourceClassifier.classify(chapter)
            signatureParts += "${identity.stableChapterId}:${identity.normalizedContentHash}:${source.kind.name}"
            passages += KnowledgePassageChunker.split(chapter, identity, source.kind)
        }
        val signature = KnowledgePassageChunker.sha256(signatureParts.joinToString("\u0000"))
        try {
            return@withContext withConnection { c ->
                if (isCurrent(c, bookId, signature, passages.size)) return@withConnection 0
                c.prepare("BEGIN IMMEDIATE").use { it.step() }
                try {
                    c.prepare("DELETE FROM `${KnowledgeSearchSchema.PASSAGE_TABLE}` WHERE bookId=?").use {
                        it.bindText(1, bookId)
                        it.step()
                    }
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
                    c.prepare(
                        "INSERT OR REPLACE INTO `${KnowledgeSearchSchema.PASSAGE_BOOKS}` " +
                            "(bookId,signature,chunkerVersion,passageCount,updatedAt) VALUES(?,?,?,?,?)",
                    ).use {
                        it.bindText(1, bookId)
                        it.bindText(2, signature)
                        it.bindLong(3, KnowledgeSearchSchema.PASSAGE_CHUNKER_VERSION.toLong())
                        it.bindLong(4, passages.size.toLong())
                        it.bindLong(5, System.currentTimeMillis())
                        it.step()
                    }
                    c.prepare("COMMIT").use { it.step() }
                } catch (t: Throwable) {
                    runCatching { c.prepare("ROLLBACK").use { it.step() } }
                    throw t
                }
                passages.size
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
                    "charStart,charEnd,(-bm25(`${KnowledgeSearchSchema.PASSAGE_TABLE}`)) AS score " +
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
                                score = statement.getDouble(9),
                            ),
                        )
                    }
                }
            }
        }
    }

    suspend fun deleteBook(bookId: String) = withContext(Dispatchers.IO) {
        withConnection { c ->
            c.prepare("BEGIN IMMEDIATE").use { it.step() }
            try {
                c.prepare("DELETE FROM `${KnowledgeSearchSchema.PASSAGE_TABLE}` WHERE bookId=?").use {
                    it.bindText(1, bookId)
                    it.step()
                }
                c.prepare("DELETE FROM `${KnowledgeSearchSchema.PASSAGE_BOOKS}` WHERE bookId=?").use {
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

    private fun isCurrent(
        c: SQLiteConnection,
        bookId: String,
        signature: String,
        passageCount: Int,
    ): Boolean = c.prepare(
        "SELECT signature,chunkerVersion,passageCount FROM `${KnowledgeSearchSchema.PASSAGE_BOOKS}` WHERE bookId=?",
    ).use { statement ->
        statement.bindText(1, bookId)
        statement.step() &&
            statement.getText(0) == signature &&
            statement.getInt(1) == KnowledgeSearchSchema.PASSAGE_CHUNKER_VERSION &&
            statement.getInt(2) == passageCount
    }

    private suspend fun <T> withConnection(block: (SQLiteConnection) -> T): T = mutex.withLock {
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
        c.prepare(KnowledgeSearchSchema.CREATE_PASSAGES).use { it.step() }
        c.prepare(KnowledgeSearchSchema.CREATE_PASSAGE_BOOKS).use { it.step() }
    }
}
