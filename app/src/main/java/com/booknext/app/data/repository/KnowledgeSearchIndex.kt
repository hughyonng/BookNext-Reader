package com.booknext.app.data.repository

import android.content.Context
import androidx.room.withTransaction
import com.booknext.app.data.local.db.AppDatabase
import android.util.Log
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.booknext.app.data.local.db.KnowledgeBlockEntity
import com.booknext.app.data.local.db.KnowledgeEventEntity
import com.booknext.app.data.local.db.KnowledgeFactEntity
import com.booknext.app.data.local.db.KnowledgeSearchSchema
import com.booknext.app.data.local.db.SqliteVecNative
import com.booknext.app.ai.KnowledgeNamePolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * FTS5 使用独立的 `knowledge_search.db`，由项目自带 SQLite 驱动管理。
 * 主数据库继续使用系统 SQLite，旧库迁移不会因 Room driver 的 Migration 接口差异而崩。
 */
@Singleton
class KnowledgeSearchIndexer @Inject constructor(
    @ApplicationContext context: Context,
) {
    private data class Document(
        val docId: String,
        val bookId: String,
        val chapterIndex: Int,
        val title: String,
        val body: String,
    )

    private val databaseFile = File(context.filesDir, "knowledge_search.db")
    private val mutex = Mutex()
    private var connection: SQLiteConnection? = null

    suspend fun replaceFacts(
        facts: List<KnowledgeFactEntity>,
        entityText: Map<String, String> = emptyMap(),
    ) = replaceAll(
        facts.map {
            Document(it.factId, it.bookId, it.chapterIndex, it.predicate, factText(it, entityText))
        },
    )

    suspend fun replaceEvents(events: List<KnowledgeEventEntity>, chapters: Map<String, Int>) = replaceAll(
        events.map {
            Document(
                docId = it.eventId,
                bookId = it.bookId,
                chapterIndex = chapters[it.eventId] ?: 0,
                title = it.title,
                body = listOf(it.description, it.cause, it.result).filter { value -> value.isNotBlank() }.joinToString(" "),
            )
        },
    )

    suspend fun replaceBlock(block: KnowledgeBlockEntity) = replaceAll(
        listOf(
            Document(
                docId = block.blockId,
                bookId = block.bookId,
                chapterIndex = block.endChapter,
                title = "第${block.startChapter + 1}~${block.endChapter + 1}章",
                body = block.summary,
            ),
        ),
    )

    suspend fun ensureSnapshotIndexed(snapshot: KnowledgeSnapshot) {
        if (snapshot.scope.guardEnabled) return
        val entityText = emptyMap<String, String>()
        val documents = buildList {
            addAll(snapshot.facts.map {
                Document(it.factId, it.bookId, it.chapterIndex, it.predicate, factText(it, entityText))
            })
            val chapters = snapshot.eventSources.groupBy { it.eventId }
                .mapValues { (_, sources) -> sources.maxOf { it.chapterIndex } }
            val participantsByEvent = snapshot.eventParticipants.groupBy { it.eventId }
            val eventsById = snapshot.events.associateBy { it.eventId }
            addAll(snapshot.events.map {
                Document(
                    docId = it.eventId,
                    bookId = it.bookId,
                    chapterIndex = chapters[it.eventId] ?: 0,
                    title = it.title,
                    body = listOf(it.description, it.cause, it.result)
                        .filter { value -> value.isNotBlank() }
                        .joinToString(" "),
                )
            })
            addAll(snapshot.blocks.map {
                Document(
                    docId = it.blockId,
                    bookId = it.bookId,
                    chapterIndex = it.endChapter,
                    title = "第${it.startChapter + 1}~${it.endChapter + 1}章",
                    body = it.summary,
                )
            })
            val sourcesByEvidence = snapshot.eventSources.groupBy { it.evidenceId }
            addAll(snapshot.evidence.map { evidence ->
                val linkedEvents = sourcesByEvidence[evidence.evidenceId]
                    .orEmpty()
                    .mapNotNull { source -> eventsById[source.eventId] }
                    .distinctBy { it.eventId }
                val eventContext = linkedEvents.flatMap { event ->
                    val participants = participantsByEvent[event.eventId]
                        .orEmpty()
                        .mapNotNull { participant -> entityText[participant.entityId] }
                    listOf(event.title, event.description, event.cause, event.result) + participants
                }
                Document(
                    docId = evidenceDocumentId(evidence.evidenceId),
                    bookId = evidence.bookId,
                    chapterIndex = evidence.chapterIndex,
                    title = evidence.quoteText,
                    body = (listOf(evidence.normalizedText) + eventContext)
                        .filter { value -> value.isNotBlank() }
                        .distinct()
                        .joinToString(" "),
                )
            })
        }.filter { document ->
            KnowledgeSearchSchema.pretokenize("${document.title} ${document.body}").isNotBlank()
        }
        val indexedDocuments = try {
            withConnection { c ->
                c.prepare("SELECT docId,title,body,chapterIndex FROM `${KnowledgeSearchSchema.TABLE}` WHERE bookId=?").use { statement ->
                    statement.bindText(1, snapshot.scope.bookId)
                    buildMap<String, String> {
                        while (statement.step()) {
                            put(
                                statement.getText(0),
                                statement.getInt(3).toString() + "\u0000" + statement.getText(1) + "\u0000" + statement.getText(2),
                            )
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            emptyMap()
        }
        val expectedDocuments = documents.associate { document ->
            document.docId to (
                document.chapterIndex.toString() + "\u0000" + document.title + "\u0000" +
                    KnowledgeSearchSchema.pretokenize("${document.title} ${document.body}")
                )
        }
        if (indexedDocuments == expectedDocuments) return
        replaceDocuments(documents.filter { expectedDocuments[it.docId] != indexedDocuments[it.docId] },
            deleteBookId = null, obsolete = indexedDocuments.keys - expectedDocuments.keys)
    }

    private fun factText(fact: KnowledgeFactEntity, entityText: Map<String, String>): String =
        buildString {
            append(fact.predicate).append(' ').append(fact.objectText)
            fact.subjectEntityId?.let(entityText::get)?.let { append(' ').append(it) }
            fact.objectEntityId?.let(entityText::get)?.let { append(' ').append(it) }
        }

    suspend fun searchIds(
        bookId: String,
        maxVisibleChapterIndex: Int,
        query: String,
        limit: Int,
    ): List<String> = withContext(Dispatchers.IO) {
        val match = KnowledgeSearchSchema.matchQuery(query) ?: return@withContext emptyList()
        try {
            withConnection { c ->
                c.prepare(
                    "SELECT docId FROM `${KnowledgeSearchSchema.TABLE}` " +
                        "WHERE `${KnowledgeSearchSchema.TABLE}` MATCH ? AND bookId=? " +
                        "AND CAST(chapterIndex AS INTEGER)<=? " +
                        "AND docId NOT LIKE ? " +
                        "ORDER BY bm25(`${KnowledgeSearchSchema.TABLE}`) LIMIT ?",
                ).use { statement ->
                    statement.bindText(1, match)
                    statement.bindText(2, bookId)
                    statement.bindLong(3, maxVisibleChapterIndex.toLong())
                    statement.bindText(4, "$EVIDENCE_DOC_PREFIX%")
                    statement.bindLong(5, limit.toLong())
                    buildList {
                        while (statement.step()) add(statement.getText(0))
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            emptyList()
        }
    }

    suspend fun searchEvidenceIds(
        bookId: String,
        maxVisibleChapterIndex: Int,
        query: String,
        limit: Int,
    ): List<String> = withContext(Dispatchers.IO) {
        val match = KnowledgeSearchSchema.matchQuery(query) ?: return@withContext emptyList()
        try {
            withConnection { c ->
                c.prepare(
                    "SELECT docId FROM `${KnowledgeSearchSchema.TABLE}` " +
                        "WHERE `${KnowledgeSearchSchema.TABLE}` MATCH ? AND bookId=? " +
                        "AND CAST(chapterIndex AS INTEGER)<=? " +
                        "AND docId LIKE ? " +
                        "ORDER BY bm25(`${KnowledgeSearchSchema.TABLE}`, 0.0, 0.0, 0.0, 5.0, 1.0) " +
                        "LIMIT ?",
                ).use { statement ->
                    statement.bindText(1, match)
                    statement.bindText(2, bookId)
                    statement.bindLong(3, maxVisibleChapterIndex.toLong())
                    statement.bindText(4, "$EVIDENCE_DOC_PREFIX%")
                    statement.bindLong(5, limit.toLong())
                    buildList {
                        while (statement.step()) {
                            add(statement.getText(0).removePrefix(EVIDENCE_DOC_PREFIX))
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w("BookNext", "evidence 检索失败", e)
            emptyList()
        }
    }

    suspend fun deleteBook(bookId: String) = withContext(Dispatchers.IO) {
        if (bookId.isBlank()) return@withContext
        try {
            withConnection { c ->
                c.prepare("DELETE FROM `${KnowledgeSearchSchema.TABLE}` WHERE bookId=?").use {
                    it.bindText(1, bookId)
                    it.step()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w("BookNext", "知识 FTS 索引清理失败", e)
        }
    }

    private val maintenance = Mutex()

    // 主库事务提交后只刷新脏章。崩溃或队列被新写入覆盖时保留待办，下次维护重新取当前值。
    internal suspend fun refreshPending(database: AppDatabase, book: String) = maintenance.withLock {
        try {
            while (true) {
                val pending = database.withTransaction {
                    val db = database.openHelper.writableDatabase
                    val task = db.query("SELECT chapter,token FROM kb_dirty WHERE book=? LIMIT 1", arrayOf(book)).use {
                        if (!it.moveToFirst()) return@withTransaction null
                        it.getInt(0) to it.getString(1)
                    }
                    val documents = mutableListOf<Document>()
                    fun load(sql: String) {
                        db.query(sql, arrayOf<Any>(book, task.first)).use { rows ->
                            while (rows.moveToNext()) documents += Document(rows.getString(0), book, task.first,
                                rows.getString(1), rows.getString(2))
                        }
                    }
                    load("SELECT factId,predicate,objectText FROM chapter_facts WHERE bookId=? AND chapterIndex=? AND knowledgeType!='CONTRADICTED'")
                    load("SELECT e.eventId,e.title,e.description||' '||e.cause||' '||e.result FROM knowledge_events e " +
                        "JOIN event_sources s ON e.eventId=s.eventId WHERE e.bookId=? AND e.knowledgeType!='CONTRADICTED' " +
                        "GROUP BY e.eventId HAVING MAX(s.chapterIndex)=?")
                    load("SELECT 'evidence:'||evidenceId,quoteText,normalizedText FROM knowledge_evidence WHERE bookId=? AND chapterIndex=?")
                    load("SELECT blockId,'阶段摘要',summary FROM knowledge_blocks WHERE bookId=? AND endChapter=? AND status='COMPLETED'")
                    task to documents
                } ?: break
                val (task, documents) = pending
                replaceDocuments(documents, null, chapter = book to task.first)
                database.withTransaction {
                    database.openHelper.writableDatabase.execSQL("DELETE FROM kb_dirty WHERE book=? AND chapter=? AND token=?",
                        arrayOf<Any>(book, task.first, task.second))
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w("BookNext", "知识索引刷新待重试，当前使用可见快照", failure)
        }
    }

    private suspend fun replaceAll(documents: List<Document>): Unit =
        replaceDocuments(documents, deleteBookId = null)

    private suspend fun replaceDocuments(
        documents: List<Document>,
        deleteBookId: String?,
        obsolete: Set<String> = emptySet(),
        chapter: Pair<String, Int>? = null,
    ): Unit = withContext(Dispatchers.IO) {
        val indexed = documents.mapNotNull { document ->
            val body = KnowledgeSearchSchema.pretokenize("${document.title} ${document.body}")
            document.takeIf { body.isNotBlank() }?.copy(body = body)
        }
        if (indexed.isEmpty() && deleteBookId == null && obsolete.isEmpty() && chapter == null) return@withContext
        try {
            withConnection { c ->
                c.prepare("BEGIN IMMEDIATE").use { it.step() }
                try {
                    if (chapter != null) {
                        c.prepare("DELETE FROM ${KnowledgeSearchSchema.TABLE} WHERE bookId=? AND CAST(chapterIndex AS INTEGER)=?").use {
                            it.bindText(1, chapter.first)
                            it.bindLong(2, chapter.second.toLong())
                            it.step()
                        }
                    }
                    if (deleteBookId != null) {
                        c.prepare("DELETE FROM `${KnowledgeSearchSchema.TABLE}` WHERE bookId=?").use {
                            it.bindText(1, deleteBookId)
                            it.step()
                        }
                    }
                    c.prepare("DELETE FROM `${KnowledgeSearchSchema.TABLE}` WHERE docId=?").use { delete ->
                        c.prepare(
                            "INSERT INTO `${KnowledgeSearchSchema.TABLE}` " +
                                "(docId, bookId, chapterIndex, title, body) VALUES (?, ?, ?, ?, ?)",
                        ).use { insert ->
                            obsolete.forEach { id ->
                                delete.bindText(1, id)
                                delete.step()
                                delete.reset()
                            }
                            indexed.forEach { document ->
                                delete.bindText(1, document.docId)
                                delete.step()
                                delete.reset()
                                insert.bindText(1, document.docId)
                                insert.bindText(2, document.bookId)
                                insert.bindLong(3, document.chapterIndex.toLong())
                                insert.bindText(4, document.title)
                                insert.bindText(5, document.body)
                                insert.step()
                                insert.reset()
                            }
                        }
                    }
                    c.prepare("COMMIT").use { it.step() }
                } catch (t: Throwable) {
                    runCatching { c.prepare("ROLLBACK").use { it.step() } }
                    throw t
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (chapter != null) throw e
            Log.e("BookNext", "知识 FTS5 索引写入失败，将回退内存检索", e)
        }
    }

    private suspend fun <T> withConnection(block: (SQLiteConnection) -> T): T = mutex.withLock {
        SqliteVecNative.ensureRegistered()
        val c = connection ?: BundledSQLiteDriver().open(databaseFile.absolutePath).also { opened ->
            try {
                ensureFtsSchema(opened)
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

    private fun ensureFtsSchema(connection: SQLiteConnection) {
        for (sql in listOf(
            KnowledgeSearchSchema.CREATE_FTS5,
            KnowledgeSearchSchema.CREATE_FTS4,
            KnowledgeSearchSchema.CREATE_FTS4_PLAIN,
        )) {
            if (runCatching { connection.prepare(sql).use { it.step() } }.isSuccess) return
        }
        error("当前 SQLite 构建没有可用的 FTS 模块")
    }

    companion object {
        private const val EVIDENCE_DOC_PREFIX = "evidence:"

        fun evidenceDocumentId(evidenceId: String): String = EVIDENCE_DOC_PREFIX + evidenceId
    }
}

internal fun AppDatabase.queueKnowledgeIndex(book: String, chapters: Collection<Int>) {
    val db = openHelper.writableDatabase
    db.execSQL("CREATE TABLE IF NOT EXISTS kb_dirty(book TEXT,chapter INTEGER,token TEXT,PRIMARY KEY(book,chapter))")
    val token = java.util.UUID.randomUUID().toString()
    chapters.distinct().forEach {
        db.execSQL("INSERT OR REPLACE INTO kb_dirty VALUES(?,?,?)", arrayOf<Any>(book, it, token))
    }
}
