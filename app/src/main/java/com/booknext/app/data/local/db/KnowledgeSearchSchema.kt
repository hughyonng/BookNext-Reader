package com.booknext.app.data.local.db

import androidx.room.RoomDatabase
import androidx.room.Transactor
import androidx.room.useWriterConnection

object KnowledgeSearchSchema {
    const val TABLE = "knowledge_search_fts"

    const val CREATE_FTS5 =
        "CREATE VIRTUAL TABLE IF NOT EXISTS `$TABLE` USING fts5(" +
            "docId UNINDEXED, bookId UNINDEXED, chapterIndex UNINDEXED, title, body, tokenize='unicode61')"

    const val CREATE_FTS4 =
        "CREATE VIRTUAL TABLE IF NOT EXISTS `$TABLE` USING fts4(" +
            "docId, bookId, chapterIndex, title, body, tokenize=unicode61)"

    const val CREATE_FTS4_PLAIN =
        "CREATE VIRTUAL TABLE IF NOT EXISTS `$TABLE` USING fts4(" +
            "docId, bookId, chapterIndex, title, body)"

    const val DROP = "DROP TABLE IF EXISTS `$TABLE`"

    /** 返回 null 表示至少一种 FTS 后端可用；否则返回最后一次异常。 */
    fun create(db: androidx.sqlite.db.SupportSQLiteDatabase): Throwable? {
        var last: Throwable? = null
        for (sql in listOf(CREATE_FTS5, CREATE_FTS4, CREATE_FTS4_PLAIN)) {
            val result = runCatching { db.execSQL(sql) }
            if (result.isSuccess) return null
            last = result.exceptionOrNull()
        }
        return last
    }

    suspend fun create(tx: Transactor): Throwable? {
        var last: Throwable? = null
        for (sql in listOf(CREATE_FTS5, CREATE_FTS4, CREATE_FTS4_PLAIN)) {
            val result = runCatching { tx.usePrepared(sql) { it.step() } }
            if (result.isSuccess) return null
            last = result.exceptionOrNull()
        }
        return last
    }

    suspend fun create(database: RoomDatabase): Throwable? =
        runCatching { database.useWriterConnection { tx -> create(tx) } }
            .getOrElse { it }

    fun pretokenize(text: String): String =
        com.booknext.app.ai.BookCorpus.tokens(text).distinct().joinToString(" ")

    fun matchQuery(query: String, maxTokens: Int = 24): String? {
        val tokens = com.booknext.app.ai.BookCorpus.tokens(query).distinct().take(maxTokens)
        if (tokens.isEmpty()) return null
        return tokens.joinToString(" OR ") { "\"${it.replace("\"", "\"\"")}\"" }
    }
}
