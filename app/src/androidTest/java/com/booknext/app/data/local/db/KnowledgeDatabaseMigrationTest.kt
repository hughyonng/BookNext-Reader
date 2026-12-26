package com.booknext.app.data.local.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KnowledgeDatabaseMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    @Test
    fun migrate15To16KeepsDatabaseOpenWithOptionalFts() {
        helper.createDatabase(TEST_DB, 15).close()
        val db = helper.runMigrationsAndValidate(
            TEST_DB,
            16,
            true,
            AppDatabase.MIGRATION_15_16,
        )
        val ftsExists = db.query(
            "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name=?",
            arrayOf(KnowledgeSearchSchema.TABLE),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0) > 0
        }
        if (ftsExists) {
            db.execSQL(
                "INSERT INTO `${KnowledgeSearchSchema.TABLE}` " +
                    "(docId, bookId, chapterIndex, title, body) VALUES (?, ?, ?, ?, ?)",
                arrayOf<Any?>("doc-1", "book-1", 3, "人物", "林风 青云宗 外门 弟子"),
            )
            val matched = db.query(
                "SELECT COUNT(*) FROM `${KnowledgeSearchSchema.TABLE}` WHERE `${KnowledgeSearchSchema.TABLE}` MATCH ?",
                arrayOf("\"林风\" OR \"青云宗\""),
            ).use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }
            assertEquals(1, matched)
        } else {
            // Android 系统 SQLite 可以不编译 FTS 扩展；生产代码会回退到快照内检索。
            assertEquals(0, db.query("SELECT COUNT(*) FROM sqlite_master WHERE name=?", arrayOf(KnowledgeSearchSchema.TABLE)).use {
                it.moveToFirst()
                it.getInt(0)
            })
        }
        db.close()
    }

    @Test
    fun migrate16To17AddsLocalPassCheckpointWithoutTouchingKnowledge() {
        helper.createDatabase(TEST_DB_16_17, 16).close()
        val db = helper.runMigrationsAndValidate(
            TEST_DB_16_17,
            17,
            true,
            AppDatabase.MIGRATION_16_17,
        )
        db.execSQL(
            "INSERT INTO knowledge_local_passes " +
                "(bookId, stableChapterId, chapterIndex, passIndex, contentHash, rawOutput, model, promptVersion, updatedAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "book-1",
                "chapter-1",
                0,
                1,
                "hash-1",
                "<CH id=\"1\"><SUMMARY>摘要</SUMMARY></CH>",
                "本机模型 · Test",
                1,
                1L,
            ),
        )
        val count = db.query(
            "SELECT COUNT(*) FROM knowledge_local_passes WHERE bookId=?",
            arrayOf("book-1"),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }
        assertEquals(1, count)
        db.close()
    }

    @Test
    fun migrate17To18AddsExtractionAttemptAudit() {
        helper.createDatabase(TEST_DB_17_18, 17).close()
        val db = helper.runMigrationsAndValidate(
            TEST_DB_17_18,
            18,
            true,
            AppDatabase.MIGRATION_17_18,
        )
        db.execSQL(
            "INSERT INTO knowledge_extraction_attempts " +
                "(bookId, stableChapterId, chapterIndex, mode, passIndex, status, finishReason, " +
                "validationState, promptVersion, schemaVersion, model, errorCode, startedAt, updatedAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "book-1",
                "chapter-1",
                0,
                KnowledgeExtractionAttemptMode.DIRECT,
                0,
                "PARTIAL",
                "length",
                "partial",
                1,
                1,
                "online-model",
                "OUTPUT_TRUNCATED",
                1L,
                2L,
            ),
        )
        val row = db.query(
            "SELECT status, finishReason FROM knowledge_extraction_attempts WHERE bookId=?",
            arrayOf("book-1"),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0) to cursor.getString(1)
        }
        assertEquals("PARTIAL" to "length", row)
        db.close()
    }

    @Test
    fun migrate18To19AddsChapterSourceMeta() {
        helper.createDatabase(TEST_DB_18_19, 18).close()
        val db = helper.runMigrationsAndValidate(
            TEST_DB_18_19,
            19,
            true,
            AppDatabase.MIGRATION_18_19,
        )
        db.execSQL(
            "INSERT INTO chapter_source_meta " +
                "(bookId, stableChapterId, chapterIndex, sourceKind, confidence, reason, updatedAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "book-1",
                "chapter-1",
                0,
                "COPYRIGHT",
                "high",
                "版权页",
                1L,
            ),
        )
        val source = db.query(
            "SELECT sourceKind FROM chapter_source_meta WHERE bookId=? AND chapterIndex=?",
            arrayOf<Any?>("book-1", 0),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0)
        }
        assertEquals("COPYRIGHT", source)
        db.close()
    }

    @Test
    fun migrate19To20AddsParticipantResolutionFieldsAndUniqueIndex() {
        helper.createDatabase(TEST_DB_19_20, 19).close()
        val db = helper.runMigrationsAndValidate(
            TEST_DB_19_20,
            20,
            true,
            AppDatabase.MIGRATION_19_20,
        )
        db.execSQL(
            "INSERT INTO event_participants " +
                "(eventId, entityId, role, evidenceId, confidence, resolutionMethod) " +
                "VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>("event-1", "person-1", "actor", "evidence-1", "HIGH", "evidence_name"),
        )
        val row = db.query(
            "SELECT confidence, resolutionMethod FROM event_participants WHERE eventId=?",
            arrayOf("event-1"),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0) to cursor.getString(1)
        }
        assertEquals("HIGH" to "evidence_name", row)
        val unique = db.query(
            "SELECT sql FROM sqlite_master WHERE type='index' AND name=?",
            arrayOf("index_event_participants_eventId_entityId"),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0).contains("UNIQUE", ignoreCase = true)
        }
        assertTrue(unique)
        db.close()
    }

    @Test
    fun migrate20To21AddsEventCompletenessToChapterStatus() {
        helper.createDatabase(TEST_DB_20_21, 20).close()
        val db = helper.runMigrationsAndValidate(
            TEST_DB_20_21,
            21,
            true,
            AppDatabase.MIGRATION_20_21,
        )
        db.execSQL(
            "INSERT INTO chapter_knowledge_status " +
                "(bookId, chapterIndex, promptVersion, schemaVersion, model, summaryStatus, " +
                "characterStatus, attemptCount, lastError, updatedAt, eventStatus) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "book-1",
                0,
                1,
                1,
                "model",
                "done",
                "done",
                1,
                null,
                1L,
                "empty_confirmed",
            ),
        )
        val eventStatus = db.query(
            "SELECT eventStatus FROM chapter_knowledge_status WHERE bookId=? AND chapterIndex=?",
            arrayOf<Any?>("book-1", 0),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0)
        }
        assertEquals("empty_confirmed", eventStatus)
        db.close()
    }

    @Test
    fun migrate21To22SeparatesSourceMissingFromFailedChapters() {
        helper.createDatabase(TEST_DB_21_22, 21).close()
        val db = helper.runMigrationsAndValidate(
            TEST_DB_21_22,
            22,
            true,
            AppDatabase.MIGRATION_21_22,
        )
        db.execSQL(
            "INSERT INTO book_knowledge_state " +
                "(bookId, status, phase, currentChapterIndex, currentBlockStart, currentBlockEnd, " +
                "doneChapters, failedChapters, totalChapters, l1DoneBlocks, l1TotalBlocks, " +
                "l2DoneChapters, l3GeneratedChapters, continuousCoverageEnd, activeModel, " +
                "startedAt, updatedAt, completedAt, sourceMissingChapters) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "book-1", "running", "l1", 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, "model",
                1L, 2L, 0L, 3,
            ),
        )
        val sourceMissing = db.query(
            "SELECT sourceMissingChapters FROM book_knowledge_state WHERE bookId=?",
            arrayOf("book-1"),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }
        assertEquals(3, sourceMissing)
        db.close()
    }

    @Test
    fun migrate22To23AddsEntityAttributesForItemQuality() {
        helper.createDatabase(TEST_DB_22_23, 22).close()
        val db = helper.runMigrationsAndValidate(
            TEST_DB_22_23,
            23,
            true,
            AppDatabase.MIGRATION_22_23,
        )
        db.execSQL(
            "INSERT INTO entity_attributes " +
                "(bookId, entityId, key, value, confidence, evidenceId, updatedAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "book-1", "entity-1", EntityAttributeKey.QUALITY_STATUS,
                EntityQualityStatus.FILTERED_QUALITY, "HIGH", "evidence-1", 1L,
            ),
        )
        val row = db.query(
            "SELECT key, value FROM entity_attributes WHERE bookId=?",
            arrayOf("book-1"),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0) to cursor.getString(1)
        }
        assertEquals(
            EntityAttributeKey.QUALITY_STATUS to EntityQualityStatus.FILTERED_QUALITY,
            row,
        )
        db.close()
    }

    @Test
    fun migrate23To24MarksLegacyEvidenceOffsetsForBackfill() {
        val before = helper.createDatabase(TEST_DB_23_24, 23)
        before.execSQL(
            "INSERT INTO knowledge_evidence " +
                "(evidenceId, bookId, stableChapterId, chapterIndex, formatType, locatorType, " +
                "locatorData, quoteText, normalizedText, beforeText, afterText, contentHash, createdAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "evidence-1",
                "book-1",
                "chapter-1",
                0,
                "EPUB",
                "chapter_quote",
                "chapter-1.xhtml",
                "原文证据",
                "原文证据",
                "",
                "",
                "quote-hash",
                1L,
            ),
        )
        before.close()

        val db = helper.runMigrationsAndValidate(
            TEST_DB_23_24,
            24,
            true,
            AppDatabase.MIGRATION_23_24,
        )
        val row = db.query(
            "SELECT charStart, charEnd, sourceContentHash, offsetBasis, offsetSource " +
                "FROM knowledge_evidence WHERE evidenceId=?",
            arrayOf("evidence-1"),
        ).use { cursor ->
            cursor.moveToFirst()
            EvidenceOffsetSnapshot(
                start = cursor.getLong(0),
                end = cursor.getLong(1),
                sourceHash = cursor.getString(2),
                basis = cursor.getString(3),
                source = cursor.getString(4),
            )
        }
        assertEquals(
            EvidenceOffsetSnapshot(
                start = 0L,
                end = 0L,
                sourceHash = "",
                basis = KnowledgeEvidenceOffsetBasis.UNKNOWN,
                source = KnowledgeEvidenceOffsetSource.LEGACY_MISSING,
            ),
            row,
        )
        db.close()
    }

    @Test
    fun migrate24To25AddsAliasResolutionTableWithoutTouchingOtherData() {
        helper.createDatabase(TEST_DB_24_25, 24).close()
        val db = helper.runMigrationsAndValidate(
            TEST_DB_24_25,
            25,
            true,
            AppDatabase.MIGRATION_24_25,
        )
        val exists = db.query(
            "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='knowledge_alias_resolutions'",
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }
        assertEquals(1, exists)
        db.execSQL(
            "INSERT INTO knowledge_alias_resolutions " +
                "(bookId, normalizedAlias, firstEntityId, secondEntityId, resolution, reason, resolver, evidenceId, resolvedAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "book-1",
                "少林派",
                "entity-a",
                "entity-b",
                KnowledgeAliasResolutionValues.CONFIRMED_DISTINCT,
                "同名异义",
                KnowledgeAliasResolutionValues.MANUAL,
                null,
                1L,
            ),
        )
        val count = db.query(
            "SELECT COUNT(*) FROM knowledge_alias_resolutions WHERE bookId=? AND normalizedAlias=?",
            arrayOf("book-1", "少林派"),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }
        assertEquals(1, count)
        db.close()
    }

    @Test
    fun migrate25To26AddsVocabEntriesTable() {
        helper.createDatabase(TEST_DB_25_26, 25).close()
        val db = helper.runMigrationsAndValidate(
            TEST_DB_25_26,
            26,
            true,
            AppDatabase.MIGRATION_25_26,
        )
        db.execSQL(
            "INSERT INTO vocab_entries " +
                "(word, kind, phonetic, pos, translation, bookId, bookTitle, chapterIndex, tags, masteryLevel, createdAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "abandon", "en", "/eabaendaen/", "v.", "give up", "book-1", "Test Book", 0, "cet4 cet6", 0, 1L,
            ),
        )
        val row = db.query(
            "SELECT word, tags FROM vocab_entries WHERE bookId=?",
            arrayOf("book-1"),
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getString(0) to cursor.getString(1)
        }
        assertEquals("abandon" to "cet4 cet6", row)
        db.close()
    }

    private data class EvidenceOffsetSnapshot(
        val start: Long,
        val end: Long,
        val sourceHash: String,
        val basis: String,
        val source: String,
    )

    private companion object {
        const val TEST_DB = "knowledge-migration-test"
        const val TEST_DB_16_17 = "knowledge-migration-test-16-17"
        const val TEST_DB_17_18 = "knowledge-migration-test-17-18"
        const val TEST_DB_18_19 = "knowledge-migration-test-18-19"
        const val TEST_DB_19_20 = "knowledge-migration-test-19-20"
        const val TEST_DB_20_21 = "knowledge-migration-test-20-21"
        const val TEST_DB_21_22 = "knowledge-migration-test-21-22"
        const val TEST_DB_22_23 = "knowledge-migration-test-22-23"
        const val TEST_DB_23_24 = "knowledge-migration-test-23-24"
        const val TEST_DB_24_25 = "knowledge-migration-test-24-25"
        const val TEST_DB_25_26 = "knowledge-migration-test-25-26"
    }
}
