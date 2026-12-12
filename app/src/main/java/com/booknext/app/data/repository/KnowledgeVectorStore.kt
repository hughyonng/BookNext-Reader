package com.booknext.app.data.repository

import android.content.Context
import android.util.Log
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.booknext.app.data.local.db.KnowledgeSearchSchema
import com.booknext.app.data.local.db.SqliteVecNative
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class KnowledgeVectorRecord(
    val vectorId: String,
    val passageId: String,
    val stableChapterId: String,
    val chapterIndex: Int,
    val modelId: String,
    val dimensions: Int,
    val contentHash: String,
    val charStart: Int,
    val charEnd: Int,
    val tokenCount: Int,
    val embedding: FloatArray,
)

data class KnowledgeVectorChapterChunk(
    val vectorId: String,
    val contentHash: String,
    val charStart: Int,
    val charEnd: Int,
)

data class KnowledgeVectorHit(
    val passageId: String,
    val bookId: String,
    val stableChapterId: String,
    val chapterIndex: Int,
    val distance: Double,
)

/**
 * `knowledge_search.db` 中的 vec0 索引。
 *
 * vec0 只保存向量和 rowid；passageId、章节来源和模型身份在普通元数据表中维护，
 * 以便删书、章节重建和模型切换时能精确清理。
 */
@Singleton
class KnowledgeVectorStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val databaseFile = File(context.filesDir, "knowledge_search.db")
    private val mutex = Mutex()
    private var connection: SQLiteConnection? = null

    suspend fun indexBook(
        bookId: String,
        records: List<KnowledgeVectorRecord>,
    ): Int = withContext(Dispatchers.IO) {
        if (bookId.isBlank()) return@withContext 0
        if (!SqliteVecNative.ensureRegistered()) {
            throw IllegalStateException("当前安装包没有注册 sqlite-vec")
        }
        val byDimension = records.groupBy { it.dimensions }
        try {
            withConnection { c ->
                c.prepare("BEGIN IMMEDIATE").use { it.step() }
                try {
                    deleteBookRows(c, bookId)
                    byDimension.forEach { (dimensions, rows) ->
                        if (rows.isEmpty()) return@forEach
                        ensureVectorSchema(c, dimensions)
                        val table = KnowledgeSearchSchema.vectorTable(dimensions)
                        val now = System.currentTimeMillis()
                        c.prepare(
                            "INSERT INTO `$table`(embedding) VALUES(?)",
                        ).use { insert ->
                            c.prepare("SELECT last_insert_rowid()").use { rowIdQuery ->
                                c.prepare(
                                    "INSERT INTO `${KnowledgeSearchSchema.VECTOR_CHUNK_META_TABLE}` " +
                                        "(vectorId,passageId,bookId,stableChapterId,chapterIndex,modelId,dimensions," +
                                        "contentHash,charStart,charEnd,tokenCount,vectorRowId,updatedAt) " +
                                        "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
                                ).use { meta ->
                                    rows.forEach { row ->
                                        insert.bindText(1, vectorJson(row.embedding))
                                        insert.step()
                                        insert.reset()
                                        rowIdQuery.step()
                                        val vectorRowId = rowIdQuery.getInt(0)
                                        rowIdQuery.reset()
                                        meta.bindText(1, row.vectorId)
                                        meta.bindText(2, row.passageId)
                                        meta.bindText(3, bookId)
                                        meta.bindText(4, row.stableChapterId)
                                        meta.bindLong(5, row.chapterIndex.toLong())
                                        meta.bindText(6, row.modelId)
                                        meta.bindLong(7, row.dimensions.toLong())
                                        meta.bindText(8, row.contentHash)
                                        meta.bindLong(9, row.charStart.toLong())
                                        meta.bindLong(10, row.charEnd.toLong())
                                        meta.bindLong(11, row.tokenCount.toLong())
                                        meta.bindLong(12, vectorRowId.toLong())
                                        meta.bindLong(13, now)
                                        meta.step()
                                        meta.reset()
                                    }
                                }
                            }
                        }
                    }
                    c.prepare("COMMIT").use { it.step() }
                } catch (t: Throwable) {
                    runCatching { c.prepare("ROLLBACK").use { it.step() } }
                    throw t
                }
            }
            records.size
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e("BookNext", "向量索引写入失败", e)
            throw e
        }
    }

    suspend fun search(
        bookId: String,
        modelId: String,
        dimensions: Int,
        query: FloatArray,
        maxVisibleChapterIndex: Int,
        limit: Int = 8,
        candidateDepth: Int = 64,
    ): List<KnowledgeVectorHit> = withContext(Dispatchers.IO) {
        if (query.isEmpty() || dimensions <= 0) return@withContext emptyList()
        if (!SqliteVecNative.ensureRegistered()) return@withContext emptyList()
        withConnection { c ->
            ensureVectorSchema(c, dimensions)
            val metadata = c.prepare(
                "SELECT passageId,stableChapterId,chapterIndex,vectorRowId " +
                    "FROM `${KnowledgeSearchSchema.VECTOR_CHUNK_META_TABLE}` " +
                    "WHERE bookId=? AND modelId=? AND dimensions=? AND chapterIndex<=?",
            ).use { statement ->
                statement.bindText(1, bookId)
                statement.bindText(2, modelId)
                statement.bindLong(3, dimensions.toLong())
                statement.bindLong(4, maxVisibleChapterIndex.toLong())
                buildMap {
                    while (statement.step()) {
                        put(
                            statement.getInt(3),
                            Triple(statement.getText(0), statement.getText(1), statement.getInt(2)),
                        )
                    }
                }
            }
            val table = KnowledgeSearchSchema.vectorTable(dimensions)
            if (metadata.isEmpty()) return@withConnection emptyList()
            val rowIdFilter = metadata.keys.joinToString(",")
            c.prepare(
                "SELECT rowid,distance FROM `$table` " +
                    "WHERE embedding MATCH ? AND rowid IN ($rowIdFilter) ORDER BY distance LIMIT ?",
            ).use { statement ->
                statement.bindText(1, vectorJson(query))
                statement.bindLong(2, candidateDepth.coerceAtLeast(limit).toLong())
                val hits = LinkedHashMap<String, KnowledgeVectorHit>()
                while (statement.step() && hits.size < limit) {
                    val rowId = statement.getInt(0)
                    val meta = metadata[rowId] ?: continue
                    if (meta.first in hits) continue
                    hits[meta.first] = KnowledgeVectorHit(
                        passageId = meta.first,
                        bookId = bookId,
                        stableChapterId = meta.second,
                        chapterIndex = meta.third,
                        distance = statement.getDouble(1),
                    )
                }
                hits.values.toList()
            }
        }
    }

    suspend fun isCurrent(
        bookId: String,
        modelId: String,
        dimensions: Int,
        passageIds: Set<String>,
    ): Boolean = withContext(Dispatchers.IO) {
        if (bookId.isBlank() || passageIds.isEmpty()) return@withContext false
        if (!SqliteVecNative.ensureRegistered()) return@withContext false
        withConnection { c ->
            ensureMetaSchema(c)
            c.prepare(
                "SELECT DISTINCT passageId FROM `${KnowledgeSearchSchema.VECTOR_CHUNK_META_TABLE}` " +
                    "WHERE bookId=? AND modelId=? AND dimensions=?",
            ).use { statement ->
                statement.bindText(1, bookId)
                statement.bindText(2, modelId)
                statement.bindLong(3, dimensions.toLong())
                val stored = HashSet<String>()
                while (statement.step()) stored += statement.getText(0)
                stored == passageIds
            }
        }
    }

    suspend fun chapterChunks(
        bookId: String,
        modelId: String,
        dimensions: Int,
    ): Map<String, Set<KnowledgeVectorChapterChunk>> = withContext(Dispatchers.IO) {
        if (!SqliteVecNative.ensureRegistered()) return@withContext emptyMap()
        withConnection { c ->
            ensureMetaSchema(c)
            c.prepare(
                "SELECT stableChapterId,vectorId,contentHash,charStart,charEnd " +
                    "FROM `${KnowledgeSearchSchema.VECTOR_CHUNK_META_TABLE}` " +
                    "WHERE bookId=? AND modelId=? AND dimensions=?",
            ).use { statement ->
                statement.bindText(1, bookId)
                statement.bindText(2, modelId)
                statement.bindLong(3, dimensions.toLong())
                buildMap<String, MutableSet<KnowledgeVectorChapterChunk>> {
                    while (statement.step()) {
                        val chapterId = statement.getText(0)
                        getOrPut(chapterId) { LinkedHashSet() } += KnowledgeVectorChapterChunk(
                            vectorId = statement.getText(1),
                            contentHash = statement.getText(2),
                            charStart = statement.getInt(3),
                            charEnd = statement.getInt(4),
                        )
                    }
                }
            }
        }
    }

    suspend fun replaceChapters(
        bookId: String,
        modelId: String,
        dimensions: Int,
        stableChapterIds: Set<String>,
        records: List<KnowledgeVectorRecord>,
        purgeOtherModels: Boolean = true,
    ): Int = withContext(Dispatchers.IO) {
        if (
            bookId.isBlank() ||
            modelId.isBlank() ||
            dimensions <= 0 ||
            stableChapterIds.isEmpty()
        ) {
            return@withContext 0
        }
        if (!SqliteVecNative.ensureRegistered()) {
            throw IllegalStateException("当前安装包没有注册 sqlite-vec")
        }
        val rowsByDimension = records.groupBy { it.dimensions }
        try {
            withConnection { c ->
                c.prepare("BEGIN IMMEDIATE").use { it.step() }
                try {
                    val obsoleteRows = buildList {
                        listOf(
                            KnowledgeSearchSchema.VECTOR_META_TABLE,
                            KnowledgeSearchSchema.VECTOR_CHUNK_META_TABLE,
                        ).forEach { table ->
                            c.prepare(
                                "SELECT dimensions,vectorRowId,modelId,stableChapterId " +
                                    "FROM `$table` WHERE bookId=?",
                            ).use { statement ->
                                statement.bindText(1, bookId)
                                while (statement.step()) {
                                    val rowDimension = statement.getInt(0)
                                    val rowId = statement.getInt(1)
                                    val rowModel = statement.getText(2)
                                    val stableChapterId = statement.getText(3)
                                    if (
                                        stableChapterId in stableChapterIds ||
                                        (purgeOtherModels && rowModel != modelId)
                                    ) {
                                        add(rowDimension to rowId)
                                    }
                                }
                            }
                        }
                    }.distinct()
                    obsoleteRows.groupBy({ it.first }, { it.second }).forEach { (rowDimension, rowIds) ->
                        ensureVectorSchema(c, rowDimension)
                        val table = KnowledgeSearchSchema.vectorTable(rowDimension)
                        c.prepare("DELETE FROM `$table` WHERE rowid=?").use { delete ->
                            rowIds.forEach {
                                delete.bindLong(1, it.toLong())
                                delete.step()
                                delete.reset()
                            }
                        }
                    }
                    val deleteMetadataSql = buildString {
                        append("DELETE FROM `")
                        append(KnowledgeSearchSchema.VECTOR_CHUNK_META_TABLE)
                        append("` WHERE bookId=? AND (stableChapterId IN (")
                        append(stableChapterIds.joinToString(",") { "?" })
                        append(")")
                        if (purgeOtherModels) append(" OR modelId<>?")
                        append(")")
                    }
                    c.prepare(deleteMetadataSql).use { delete ->
                        var index = 1
                        delete.bindText(index++, bookId)
                        stableChapterIds.forEach { delete.bindText(index++, it) }
                        if (purgeOtherModels) delete.bindText(index, modelId)
                        delete.step()
                    }
                    val deleteLegacyMetadataSql = buildString {
                        append("DELETE FROM `")
                        append(KnowledgeSearchSchema.VECTOR_META_TABLE)
                        append("` WHERE bookId=? AND (stableChapterId IN (")
                        append(stableChapterIds.joinToString(",") { "?" })
                        append(")")
                        if (purgeOtherModels) append(" OR modelId<>?")
                        append(")")
                    }
                    c.prepare(deleteLegacyMetadataSql).use { delete ->
                        var index = 1
                        delete.bindText(index++, bookId)
                        stableChapterIds.forEach { delete.bindText(index++, it) }
                        if (purgeOtherModels) delete.bindText(index, modelId)
                        delete.step()
                    }
                    insertRecords(c, bookId, rowsByDimension)
                    c.prepare("COMMIT").use { it.step() }
                } catch (t: Throwable) {
                    runCatching { c.prepare("ROLLBACK").use { it.step() } }
                    throw t
                }
            }
            records.size
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e("BookNext", "向量章节增量索引写入失败", e)
            throw e
        }
    }

    suspend fun deleteBook(bookId: String) = withContext(Dispatchers.IO) {
        if (bookId.isBlank()) return@withContext
        withConnection { c -> deleteBookRows(c, bookId) }
    }

    private fun deleteBookRows(c: SQLiteConnection, bookId: String) {
        val rows = buildList {
            listOf(
                KnowledgeSearchSchema.VECTOR_META_TABLE,
                KnowledgeSearchSchema.VECTOR_CHUNK_META_TABLE,
            ).forEach { table ->
                c.prepare("SELECT dimensions,vectorRowId FROM `$table` WHERE bookId=?").use { statement ->
                    statement.bindText(1, bookId)
                    while (statement.step()) add(statement.getInt(0) to statement.getInt(1))
                }
            }
        }.distinct()
        rows.groupBy({ it.first }, { it.second }).forEach { (dimensions, rowIds) ->
            val table = KnowledgeSearchSchema.vectorTable(dimensions)
            ensureVectorSchema(c, dimensions)
            c.prepare("DELETE FROM `$table` WHERE rowid=?").use { delete ->
                rowIds.forEach {
                    delete.bindLong(1, it.toLong())
                    delete.step()
                    delete.reset()
                }
            }
        }
        listOf(
            KnowledgeSearchSchema.VECTOR_META_TABLE,
            KnowledgeSearchSchema.VECTOR_CHUNK_META_TABLE,
        ).forEach { table ->
            c.prepare("DELETE FROM `$table` WHERE bookId=?").use {
                it.bindText(1, bookId)
                it.step()
            }
        }
    }

    private fun insertRecords(
        c: SQLiteConnection,
        bookId: String,
        rowsByDimension: Map<Int, List<KnowledgeVectorRecord>>,
    ) {
        rowsByDimension.forEach { (dimensions, rows) ->
            if (rows.isEmpty()) return@forEach
            ensureVectorSchema(c, dimensions)
            val table = KnowledgeSearchSchema.vectorTable(dimensions)
            val now = System.currentTimeMillis()
            c.prepare("INSERT INTO `$table`(embedding) VALUES(?)").use { insert ->
                c.prepare("SELECT last_insert_rowid()").use { rowIdQuery ->
                    c.prepare(
                        "INSERT INTO `${KnowledgeSearchSchema.VECTOR_CHUNK_META_TABLE}` " +
                            "(vectorId,passageId,bookId,stableChapterId,chapterIndex,modelId,dimensions," +
                            "contentHash,charStart,charEnd,tokenCount,vectorRowId,updatedAt) " +
                            "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    ).use { meta ->
                        rows.forEach { row ->
                            insert.bindText(1, vectorJson(row.embedding))
                            insert.step()
                            insert.reset()
                            rowIdQuery.step()
                            val vectorRowId = rowIdQuery.getInt(0)
                            rowIdQuery.reset()
                            meta.bindText(1, row.vectorId)
                            meta.bindText(2, row.passageId)
                            meta.bindText(3, bookId)
                            meta.bindText(4, row.stableChapterId)
                            meta.bindLong(5, row.chapterIndex.toLong())
                            meta.bindText(6, row.modelId)
                            meta.bindLong(7, row.dimensions.toLong())
                            meta.bindText(8, row.contentHash)
                            meta.bindLong(9, row.charStart.toLong())
                            meta.bindLong(10, row.charEnd.toLong())
                            meta.bindLong(11, row.tokenCount.toLong())
                            meta.bindLong(12, vectorRowId.toLong())
                            meta.bindLong(13, now)
                            meta.step()
                            meta.reset()
                        }
                    }
                }
            }
        }
    }

    private fun ensureVectorSchema(c: SQLiteConnection, dimensions: Int) {
        ensureMetaSchema(c)
        c.prepare(KnowledgeSearchSchema.createVectorTable(dimensions)).use { it.step() }
    }

    private fun ensureMetaSchema(c: SQLiteConnection) {
        c.prepare(KnowledgeSearchSchema.CREATE_VECTOR_META).use { it.step() }
        c.prepare(KnowledgeSearchSchema.CREATE_VECTOR_META_BOOK_INDEX).use { it.step() }
        c.prepare(KnowledgeSearchSchema.CREATE_VECTOR_CHUNK_META).use { it.step() }
        c.prepare(KnowledgeSearchSchema.CREATE_VECTOR_CHUNK_META_BOOK_INDEX).use { it.step() }
        ensureColumn(
            c,
            KnowledgeSearchSchema.VECTOR_CHUNK_META_TABLE,
            "tokenCount",
            "ALTER TABLE `${KnowledgeSearchSchema.VECTOR_CHUNK_META_TABLE}` " +
                "ADD COLUMN `tokenCount` INTEGER NOT NULL DEFAULT 0",
        )
    }

    private fun ensureColumn(
        c: SQLiteConnection,
        table: String,
        column: String,
        addColumnSql: String,
    ) {
        var exists = false
        c.prepare("PRAGMA table_info(`$table`)").use { statement ->
            while (statement.step()) {
                if (statement.getText(1) == column) {
                    exists = true
                    break
                }
            }
        }
        if (!exists) c.prepare(addColumnSql).use { it.step() }
    }

    private suspend fun <T> withConnection(block: (SQLiteConnection) -> T): T = mutex.withLock {
        SqliteVecNative.ensureRegistered()
        val c = connection ?: BundledSQLiteDriver().open(databaseFile.absolutePath).also { opened ->
            try {
                ensureMetaSchema(opened)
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

    private fun vectorJson(values: FloatArray): String = buildString {
        append('[')
        values.forEachIndexed { index, value ->
            if (index > 0) append(',')
            append(String.format(Locale.ROOT, "%.8f", value))
        }
        append(']')
    }
}
