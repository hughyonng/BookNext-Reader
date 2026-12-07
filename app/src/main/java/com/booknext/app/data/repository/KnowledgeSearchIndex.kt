package com.booknext.app.data.repository

import android.content.Context
import android.util.Log
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.booknext.app.data.local.db.KnowledgeBlockEntity
import com.booknext.app.data.local.db.KnowledgeEventEntity
import com.booknext.app.data.local.db.KnowledgeFactEntity
import com.booknext.app.data.local.db.KnowledgeSearchSchema
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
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

    suspend fun replaceFacts(facts: List<KnowledgeFactEntity>) = replaceAll(
        facts.map {
            Document(it.factId, it.bookId, it.chapterIndex, it.predicate, it.objectText)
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
        val count = runCatching {
            withConnection { c ->
                c.prepare("SELECT COUNT(*) FROM `${KnowledgeSearchSchema.TABLE}` WHERE bookId=?").use { statement ->
                    statement.bindText(1, snapshot.scope.bookId)
                    if (statement.step()) statement.getInt(0) else 0
                }
            }
        }.getOrDefault(0)
        if (count > 0) return
        replaceFacts(snapshot.facts)
        val chapters = snapshot.eventSources.groupBy { it.eventId }
            .mapValues { (_, sources) -> sources.minOf { it.chapterIndex } }
        replaceEvents(snapshot.events, chapters)
        replaceAll(snapshot.blocks.map {
            Document(
                docId = it.blockId,
                bookId = it.bookId,
                chapterIndex = it.endChapter,
                title = "第${it.startChapter + 1}~${it.endChapter + 1}章",
                body = it.summary,
            )
        })
    }

    suspend fun searchIds(
        bookId: String,
        maxVisibleChapterIndex: Int,
        query: String,
        limit: Int,
    ): List<String> = withContext(Dispatchers.IO) {
        val match = KnowledgeSearchSchema.matchQuery(query) ?: return@withContext emptyList()
        runCatching {
            withConnection { c ->
                c.prepare(
                    "SELECT docId FROM `${KnowledgeSearchSchema.TABLE}` " +
                        "WHERE `${KnowledgeSearchSchema.TABLE}` MATCH ? AND bookId=? " +
                        "AND CAST(chapterIndex AS INTEGER)<=? " +
                        "ORDER BY bm25(`${KnowledgeSearchSchema.TABLE}`) LIMIT ?",
                ).use { statement ->
                    statement.bindText(1, match)
                    statement.bindText(2, bookId)
                    statement.bindLong(3, maxVisibleChapterIndex.toLong())
                    statement.bindLong(4, limit.toLong())
                    buildList {
                        while (statement.step()) add(statement.getText(0))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private suspend fun replaceAll(documents: List<Document>): Unit = withContext(Dispatchers.IO) {
        val indexed = documents.mapNotNull { document ->
            val body = KnowledgeSearchSchema.pretokenize("${document.title} ${document.body}")
            document.takeIf { body.isNotBlank() }?.copy(body = body)
        }
        if (indexed.isEmpty()) return@withContext
        runCatching {
            withConnection { c ->
                c.prepare("BEGIN IMMEDIATE").use { it.step() }
                try {
                    indexed.forEach { document ->
                        c.prepare("DELETE FROM `${KnowledgeSearchSchema.TABLE}` WHERE docId=?").use {
                            it.bindText(1, document.docId)
                            it.step()
                        }
                        c.prepare(
                            "INSERT INTO `${KnowledgeSearchSchema.TABLE}` " +
                                "(docId, bookId, chapterIndex, title, body) VALUES (?, ?, ?, ?, ?)",
                        ).use {
                            it.bindText(1, document.docId)
                            it.bindText(2, document.bookId)
                            it.bindLong(3, document.chapterIndex.toLong())
                            it.bindText(4, document.title)
                            it.bindText(5, document.body)
                            it.step()
                        }
                    }
                    c.prepare("COMMIT").use { it.step() }
                } catch (t: Throwable) {
                    runCatching { c.prepare("ROLLBACK").use { it.step() } }
                    throw t
                }
            }
        }.onFailure {
            Log.e("BookNext", "知识 FTS5 索引写入失败，将回退内存检索", it)
        }
    }

    private suspend fun <T> withConnection(block: (SQLiteConnection) -> T): T = mutex.withLock {
        val c = connection ?: BundledSQLiteDriver().open(databaseFile.absolutePath).also { opened ->
            ensureFtsSchema(opened)
            connection = opened
        }
        block(c)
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
}
