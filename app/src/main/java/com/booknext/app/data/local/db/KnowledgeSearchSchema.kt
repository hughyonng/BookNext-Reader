package com.booknext.app.data.local.db

import androidx.room.RoomDatabase
import androidx.room.Transactor
import androidx.room.useWriterConnection

object KnowledgeSearchSchema {
    const val TABLE = "knowledge_search_fts"
    const val PASSAGE_TABLE = "knowledge_passages"
    const val PASSAGE_BOOKS = "knowledge_passage_books"
    const val PASSAGE_CHAPTERS = "knowledge_passage_chapters"
    const val VECTOR_META_TABLE = "knowledge_vector_meta"
    const val VECTOR_CHUNK_META_TABLE = "knowledge_vector_chunks"
    const val VECTOR_TABLE_PREFIX = "knowledge_vectors_"
    const val PASSAGE_SCHEMA_VERSION = 1
    const val PASSAGE_CHUNKER_VERSION = 2

    const val CREATE_FTS5 =
        "CREATE VIRTUAL TABLE IF NOT EXISTS `$TABLE` USING fts5(" +
            "docId UNINDEXED, bookId UNINDEXED, chapterIndex UNINDEXED, title, body, tokenize='unicode61')"

    const val CREATE_FTS4 =
        "CREATE VIRTUAL TABLE IF NOT EXISTS `$TABLE` USING fts4(" +
            "docId, bookId, chapterIndex, title, body, tokenize=unicode61)"

    const val CREATE_FTS4_PLAIN =
        "CREATE VIRTUAL TABLE IF NOT EXISTS `$TABLE` USING fts4(" +
            "docId, bookId, chapterIndex, title, body)"

    const val CREATE_PASSAGES =
        "CREATE VIRTUAL TABLE IF NOT EXISTS `$PASSAGE_TABLE` USING fts5(" +
            "passageId UNINDEXED, bookId UNINDEXED, stableChapterId UNINDEXED, chapterIndex UNINDEXED, " +
            "chapterTitle UNINDEXED, sourceKind UNINDEXED, sourceHref UNINDEXED, passageIndex UNINDEXED, " +
            "charStart UNINDEXED, charEnd UNINDEXED, contentHash UNINDEXED, body, " +
            "tokenize='unicode61', detail=none, columnsize=0)"

    const val CREATE_PASSAGE_BOOKS =
        "CREATE TABLE IF NOT EXISTS `$PASSAGE_BOOKS` (" +
            "`bookId` TEXT NOT NULL PRIMARY KEY, `signature` TEXT NOT NULL, " +
            "`chunkerVersion` INTEGER NOT NULL, `passageCount` INTEGER NOT NULL, " +
            "`updatedAt` INTEGER NOT NULL)"

    const val CREATE_PASSAGE_CHAPTERS =
        "CREATE TABLE IF NOT EXISTS `$PASSAGE_CHAPTERS` (" +
            "`bookId` TEXT NOT NULL, `stableChapterId` TEXT NOT NULL, `chapterIndex` INTEGER NOT NULL, " +
            "`signature` TEXT NOT NULL, `passageCount` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`bookId`,`stableChapterId`))"

    const val CREATE_PASSAGE_CHAPTERS_INDEX =
        "CREATE INDEX IF NOT EXISTS `index_knowledge_passage_chapters_book_chapter` " +
            "ON `$PASSAGE_CHAPTERS` (`bookId`,`chapterIndex`)"

    const val CREATE_VECTOR_META =
        "CREATE TABLE IF NOT EXISTS `$VECTOR_META_TABLE` (" +
            "`passageId` TEXT NOT NULL, `bookId` TEXT NOT NULL, `stableChapterId` TEXT NOT NULL, " +
            "`chapterIndex` INTEGER NOT NULL, `modelId` TEXT NOT NULL, `dimensions` INTEGER NOT NULL, " +
            "`contentHash` TEXT NOT NULL, `vectorRowId` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`passageId`))"

    const val CREATE_VECTOR_META_BOOK_INDEX =
        "CREATE INDEX IF NOT EXISTS `index_knowledge_vector_meta_book_chapter` " +
            "ON `$VECTOR_META_TABLE` (`bookId`,`chapterIndex`)"

    const val CREATE_VECTOR_CHUNK_META =
        "CREATE TABLE IF NOT EXISTS `$VECTOR_CHUNK_META_TABLE` (" +
            "`vectorId` TEXT NOT NULL PRIMARY KEY, `passageId` TEXT NOT NULL, `bookId` TEXT NOT NULL, " +
            "`stableChapterId` TEXT NOT NULL, `chapterIndex` INTEGER NOT NULL, `modelId` TEXT NOT NULL, " +
            "`dimensions` INTEGER NOT NULL, `contentHash` TEXT NOT NULL, `charStart` INTEGER NOT NULL, " +
            "`charEnd` INTEGER NOT NULL, `tokenCount` INTEGER NOT NULL, `vectorRowId` INTEGER NOT NULL, " +
            "`updatedAt` INTEGER NOT NULL)"

    const val CREATE_VECTOR_CHUNK_META_BOOK_INDEX =
        "CREATE INDEX IF NOT EXISTS `index_knowledge_vector_chunks_book_model_chapter` " +
            "ON `$VECTOR_CHUNK_META_TABLE` (`bookId`,`modelId`,`dimensions`,`chapterIndex`)"

    fun vectorTable(dimensions: Int): String =
        "$VECTOR_TABLE_PREFIX${dimensions.coerceAtLeast(1)}"

    fun createVectorTable(dimensions: Int): String =
        "CREATE VIRTUAL TABLE IF NOT EXISTS `${vectorTable(dimensions)}` USING vec0(" +
            "embedding float[${dimensions.coerceAtLeast(1)}] distance_metric=cosine)"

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
        KnowledgeTokenizer.tokens(text).distinct().joinToString(" ")

    fun matchQuery(query: String, maxTokens: Int = 24): String? {
        val tokens = KnowledgeTokenizer.tokens(query).distinct().take(maxTokens)
        if (tokens.isEmpty()) return null
        return tokens.joinToString(" OR ") { "\"${it.replace("\"", "\"\"")}\"" }
    }
}
