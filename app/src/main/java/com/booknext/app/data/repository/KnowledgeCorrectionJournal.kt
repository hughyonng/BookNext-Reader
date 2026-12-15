package com.booknext.app.data.repository

import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID

/** Room 的同一写事务内只记录实际变化的行。撤销时逐行对照操作后的内容，冲突则整体回滚。 */
internal class KnowledgeCorrectionJournal(private val db: SupportSQLiteDatabase) {
    private val tables = listOf("canonical_entities", "entity_aliases", "chapter_entity_mentions",
        "entity_attributes", "entity_suspected_links", "chapter_facts", "knowledge_events",
        "event_participants", "knowledge_dependencies", "knowledge_blocks", "knowledge_evidence", "kb_held_participant",
        "knowledge_alias_resolutions")

    init {
        db.execSQL("""CREATE TABLE IF NOT EXISTS kb_held_participant(
            link INTEGER PRIMARY KEY, book TEXT, event TEXT, originalEntity TEXT, proof TEXT, oldRole TEXT)""")
        db.execSQL("CREATE TABLE IF NOT EXISTS kb_edits(seq INTEGER PRIMARY KEY, op TEXT UNIQUE, book TEXT)")
    }

    private fun columns(table: String) = db.query("PRAGMA table_info($table)").use { c ->
        buildList { while (c.moveToNext()) add(c.getString(1)) }
    }

    suspend fun record(book: String, action: suspend () -> Unit) {
        val op = UUID.randomUUID().toString()
        db.execSQL("INSERT INTO kb_edits(op,book) VALUES(?,?)", arrayOf(op, book))
        for (table in tables) {
            val cols = columns(table)
            db.execSQL("CREATE TABLE IF NOT EXISTS kb_old_$table AS SELECT '' op, 0 rid, 0 present, * FROM $table WHERE 0")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS kb_key_$table ON kb_old_$table(op,rid)")
            db.execSQL("CREATE TABLE IF NOT EXISTS kb_new_$table AS SELECT * FROM kb_old_$table WHERE 0")
            for (verb in listOf("INSERT", "UPDATE", "DELETE")) {
                val insert = verb == "INSERT"
                val row = if (insert) "NEW" else "OLD"
                val fields = cols.joinToString(",") { if (insert) "NULL" else "OLD.$it" }
                // 取第一次修改前的快照，避免外层 UPDATE 的冲突策略覆盖触发器。
                val timing = if (insert) "AFTER" else "BEFORE"
                db.execSQL("CREATE TEMP TRIGGER kb_${table}_$verb $timing $verb ON main.$table " +
                    "WHEN NOT EXISTS(SELECT 1 FROM kb_old_$table WHERE op='$op' AND rid=$row.rowid) BEGIN " +
                    "INSERT INTO kb_old_$table VALUES('$op',$row.rowid,${if (insert) 0 else 1},$fields); END")
            }
        }
        action()
        for (table in tables) {
            for (verb in listOf("INSERT", "UPDATE", "DELETE")) db.execSQL("DROP TRIGGER temp.kb_${table}_$verb")
            db.execSQL("INSERT INTO kb_new_$table SELECT b.op,b.rid,t.rowid IS NOT NULL,t.* " +
                "FROM kb_old_$table b LEFT JOIN $table t ON t.rowid=b.rid WHERE b.op=?", arrayOf(op))
        }
    }

    fun clear(book: String) {
        db.execSQL("DELETE FROM kb_held_participant WHERE book=?", arrayOf(book))
        for (table in tables) {
            for (version in listOf("old", "new")) {
                val name = "kb_${version}_$table"
                if (db.query("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(name)).use { it.moveToFirst() }) {
                    db.execSQL("DELETE FROM $name WHERE op IN (SELECT op FROM kb_edits WHERE book=?)", arrayOf(book))
                }
            }
        }
        db.execSQL("DELETE FROM kb_edits WHERE book=?", arrayOf(book))
    }

    fun undo(book: String): Set<Int> {
        val op = db.query("SELECT op FROM kb_edits WHERE book=? ORDER BY seq DESC LIMIT 1", arrayOf(book)).use {
            check(it.moveToFirst()) { "没有可撤销的知识库修改" }
            it.getString(0)
        }
        val chapters = mutableSetOf<Int>()
        for (version in listOf("old", "new")) {
            val prefix = "kb_${version}_"
            for (sql in listOf(
                "SELECT s.chapterIndex FROM ${prefix}event_participants p JOIN event_sources s ON p.eventId=s.eventId WHERE p.op=?",
                "SELECT chapterIndex FROM ${prefix}chapter_facts WHERE op=?",
                "SELECT chapterIndex FROM ${prefix}chapter_entity_mentions WHERE op=?",
                "SELECT endChapter FROM ${prefix}knowledge_blocks WHERE op=?",
                "SELECT s.chapterIndex FROM event_sources s JOIN ${prefix}knowledge_events e ON s.eventId=e.eventId WHERE e.op=?")) {
                db.query(sql, arrayOf(op)).use { c ->
                    while (c.moveToNext()) if (!c.isNull(0)) chapters += c.getInt(0)
                }
            }
        }
        for (table in tables.asReversed()) {
            val cols = columns(table)
            if (!db.query(
                    "SELECT 1 FROM sqlite_master WHERE name='kb_new_$table'").use { it.moveToFirst() }) continue
            val mismatch = cols.joinToString(" OR ") { "t.$it IS NOT b.$it" }
            db.query("SELECT 1 FROM kb_new_$table b LEFT JOIN $table t ON t.rowid=b.rid " +
                "WHERE b.op=? AND (b.present != (t.rowid IS NOT NULL) OR $mismatch) LIMIT 1", arrayOf(op)).use {
                check(!it.moveToFirst()) { "这些记录已有后续修改，撤销已取消，请重新核对" }
            }
            db.execSQL("DELETE FROM $table WHERE rowid IN (SELECT rid FROM kb_old_$table WHERE op=?)", arrayOf(op))
            val names = cols.joinToString(",")
            db.execSQL("INSERT INTO $table(rowid,$names) SELECT rid,$names FROM kb_old_$table WHERE op=? AND present=1", arrayOf(op))
            for (version in listOf("old", "new")) {
                db.execSQL("DELETE FROM kb_${version}_$table WHERE op=?", arrayOf(op))
            }
        }
        db.execSQL("DELETE FROM kb_edits WHERE op=?", arrayOf(op))
        return chapters
    }
}
