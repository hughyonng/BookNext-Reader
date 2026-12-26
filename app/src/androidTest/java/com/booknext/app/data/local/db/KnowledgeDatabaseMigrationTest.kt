package com.booknext.app.data.local.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.booknext.app.ai.KnowledgeBuildTier
import com.booknext.app.ai.KnowledgeCapabilities
import com.booknext.app.data.repository.KnowledgeCorrectionJournal
import kotlinx.coroutines.runBlocking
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
    fun migrate25To26DefaultsLegacyCauseAndResultToUncheckedAndKeepsSourceRole() {
        helper.createDatabase(TEST_DB_25_26, 25).close()
        val db = helper.runMigrationsAndValidate(
            TEST_DB_25_26,
            26,
            true,
            AppDatabase.MIGRATION_25_26,
        )
        db.execSQL(
            "INSERT INTO knowledge_events " +
                "(eventId, bookId, eventType, title, description, cause, result, storyTime, " +
                "knowledgeType, confidence, promptVersion, schemaVersion, knowledgeRevision, updatedAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "event-1", "book-1", "ACTION", "林风下山", "林风下山", "", "", "",
                "EXPLICIT", "HIGH", 1, 1, 0L, 1L,
            ),
        )
        db.execSQL(
            "INSERT INTO event_sources " +
                "(eventId, bookId, evidenceId, stableChapterId, chapterIndex, sequence) " +
                "VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>("event-1", "book-1", "evidence-1", "chapter-1", 0, 0),
        )

        val statuses = db.query(
            "SELECT causeStatus, resultStatus FROM knowledge_events WHERE eventId=?",
            arrayOf("event-1"),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0) to cursor.getString(1)
        }
        val role = db.query(
            "SELECT role FROM event_sources WHERE eventId=?",
            arrayOf("event-1"),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0)
        }

        assertEquals("UNCHECKED" to "UNCHECKED", statuses)
        assertEquals("EVENT", role)
        db.close()
    }

    @Test
    fun migrate26To27AddsCommonContractAndBackfillsDeterministicValues() {
        val before = helper.createDatabase(TEST_DB_26_27, 26)
        before.execSQL(
            "INSERT INTO chapter_knowledge_status " +
                "(bookId, chapterIndex, promptVersion, schemaVersion, model, summaryStatus, " +
                "characterStatus, attemptCount, lastError, updatedAt, eventStatus) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "book-1", 2, 13, 9, "model", "done", "empty_confirmed", 1, null, 100L, "empty_confirmed",
            ),
        )
        before.execSQL(
            "INSERT INTO knowledge_events " +
                "(eventId, bookId, eventType, title, description, cause, result, causeStatus, resultStatus, storyTime, " +
                "knowledgeType, confidence, promptVersion, schemaVersion, knowledgeRevision, updatedAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "event-1", "book-1", "ACTION", "林风下山", "林风下山", "", "",
                "UNCHECKED", "UNCHECKED", "",
                "EXPLICIT", "HIGH", 13, 9, 0L, 200L,
            ),
        )
        before.execSQL(
            "INSERT INTO event_sources " +
                "(eventId, bookId, evidenceId, stableChapterId, chapterIndex, sequence, role) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>("event-1", "book-1", "evidence-1", "chapter-2", 2, 0, "EVENT"),
        )
        before.execSQL(
            "INSERT INTO chapter_facts " +
                "(factId, bookId, stableChapterId, chapterIndex, factType, predicate, objectText, " +
                "state, knowledgeType, confidence, promptVersion, schemaVersion, knowledgeRevision, updatedAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "fact-1", "book-1", "chapter-2", 2, "RELATION", "PARENT_OF", "钟灵",
                "", "EXPLICIT", "HIGH", 13, 9, 0L, 300L,
            ),
        )
        before.close()
        val db = helper.runMigrationsAndValidate(
            TEST_DB_26_27,
            27,
            true,
            AppDatabase.MIGRATION_26_27,
        )

        val maxEvidenceChapter = db.query(
            "SELECT maxEvidenceChapterIndex, coreActionStatus FROM knowledge_events WHERE eventId=?",
            arrayOf("event-1"),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0) to cursor.getString(1)
        }
        val lifecycle = db.query(
            "SELECT lifecycleStatus, firstAvailableAt, completedAt FROM chapter_knowledge_status " +
                "WHERE bookId=? AND chapterIndex=?",
            arrayOf<Any?>("book-1", 2),
        ).use { cursor ->
            cursor.moveToFirst()
            Triple(cursor.getString(0), cursor.getLong(1), cursor.getLong(2))
        }
        val factDefaults = db.query(
            "SELECT effectiveChapterIndex, invalidatedChapterIndex, fieldStatus " +
                "FROM chapter_facts WHERE factId=?",
            arrayOf("fact-1"),
        ).use { cursor ->
            cursor.moveToFirst()
            Triple(cursor.getInt(0), cursor.getInt(1), cursor.getString(2))
        }

        assertEquals(2 to "UNCHECKED", maxEvidenceChapter)
        assertEquals(
            Triple(ChapterKnowledgeLifecycleStatus.EMPTY_CONFIRMED, 100L, 100L),
            lifecycle,
        )
        assertEquals("UNCHECKED", factDefaults.third)
        assertEquals(true, factDefaults.first == 0 && factDefaults.second == 0)
        db.close()
    }

    @Test
    fun migrate15To27FullKnowledgeChainRemainsValid() {
        helper.createDatabase(TEST_DB_15_27, 15).close()
        val db = helper.runMigrationsAndValidate(
            TEST_DB_15_27,
            27,
            true,
            AppDatabase.MIGRATION_15_16,
            AppDatabase.MIGRATION_16_17,
            AppDatabase.MIGRATION_17_18,
            AppDatabase.MIGRATION_18_19,
            AppDatabase.MIGRATION_19_20,
            AppDatabase.MIGRATION_20_21,
            AppDatabase.MIGRATION_21_22,
            AppDatabase.MIGRATION_22_23,
            AppDatabase.MIGRATION_23_24,
            AppDatabase.MIGRATION_24_25,
            AppDatabase.MIGRATION_25_26,
            AppDatabase.MIGRATION_26_27,
        )
        db.close()
    }

    @Test
    fun migrate27To28DefaultsExistingChaptersToFullCapabilities() {
        val before = helper.createDatabase(TEST_DB_27_28, 27)
        before.execSQL(
            "INSERT INTO chapter_knowledge_status " +
                "(bookId, chapterIndex, promptVersion, schemaVersion, model, summaryStatus, characterStatus, " +
                "attemptCount, lastError, updatedAt, eventStatus, lifecycleStatus, lifecycleReason, " +
                "firstAvailableAt, completedAt, inputCharCount, lastDurationMs) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "book-1", 0, 17, 13, "model", "done", "done",
                1, null, 100L, "done", "VALID", null,
                100L, 100L, 1000, 50L,
            ),
        )
        before.close()

        val db = helper.runMigrationsAndValidate(
            TEST_DB_27_28,
            28,
            true,
            AppDatabase.MIGRATION_27_28,
        )
        val row = db.query(
            "SELECT tier, capabilityMask FROM chapter_knowledge_status " +
                "WHERE bookId=? AND chapterIndex=?",
            arrayOf<Any?>("book-1", 0),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0) to cursor.getInt(1)
        }

        assertEquals(KnowledgeBuildTier.FULL.name, row.first)
        assertEquals(KnowledgeCapabilities.FULL_MASK, row.second)
        db.close()
    }

    @Test
    fun migrate28To29AddsRelationLedgerWithoutResettingExistingRevision() {
        val before = helper.createDatabase(TEST_DB_28_29, 28)
        before.execSQL(
            "INSERT INTO book_knowledge_revision (bookId, revision) VALUES (?, ?)",
            arrayOf<Any?>("book-1", 7L),
        )
        before.close()

        val db = helper.runMigrationsAndValidate(
            TEST_DB_28_29,
            29,
            true,
            AppDatabase.MIGRATION_28_29,
        )
        val revisionState = db.query(
            "SELECT revision, relationLedgerGeneration, builtForKnowledgeRevision " +
                "FROM book_knowledge_revision WHERE bookId=?",
            arrayOf("book-1"),
        ).use { cursor ->
            cursor.moveToFirst()
            Triple(cursor.getLong(0), cursor.getString(1), cursor.getLong(2))
        }
        assertEquals(Triple(7L, "", -1L), revisionState)

        db.execSQL(
            "INSERT INTO knowledge_relation_generations " +
                "(bookId, generation, sourceKnowledgeRevision, contentHash, state, " +
                "relationCount, eventCount, promptVersion, schemaVersion, ruleVersion, " +
                "createdAt, completedAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "book-1", "gen-1", 7L, "hash-1", "COMPLETE",
                1, 1, 1, 1, "r1", 1L, 2L,
            ),
        )
        db.execSQL(
            "INSERT INTO knowledge_relation_edges " +
                "(bookId, generation, relationId, subjectEntityId, predicateFamily, " +
                "predicate, objectEntityId, knowledgeRevision, promptVersion, " +
                "schemaVersion, ruleVersion, updatedAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "book-1", "gen-1", "rel-1", "e1", "KINSHIP",
                "PARENT_OF", "e2", 7L, 1, 1, "r1", 2L,
            ),
        )
        db.execSQL(
            "INSERT INTO knowledge_relation_events " +
                "(eventId, bookId, relationId, chapterIndex, role, assertionSource, " +
                "evidenceId, qualifier, sequence, generation, knowledgeRevision, " +
                "promptVersion, schemaVersion, ruleVersion, updatedAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "evt-1", "book-1", "rel-1", 1, "START", "NARRATOR",
                "evidence-1", null, 0, "gen-1", 7L, 1, 1, "r1", 2L,
            ),
        )

        val counts = db.query(
            "SELECT " +
                "(SELECT COUNT(*) FROM knowledge_relation_generations), " +
                "(SELECT COUNT(*) FROM knowledge_relation_edges), " +
                "(SELECT COUNT(*) FROM knowledge_relation_events)",
        ).use { cursor ->
            cursor.moveToFirst()
            Triple(cursor.getInt(0), cursor.getInt(1), cursor.getInt(2))
        }
        assertEquals(Triple(1, 1, 1), counts)
        db.close()
    }

    @Test
    fun correctionJournalRebuildsStaleShadowTablesAfterSchemaExpansion() {
        val db = helper.createDatabase(TEST_DB_JOURNAL, 27)
        db.execSQL(
            "CREATE TABLE kb_old_entity_aliases(" +
                "op TEXT,rid INTEGER,present INTEGER,id INTEGER,bookId TEXT,entityId TEXT," +
                "aliasText TEXT,normalizedAlias TEXT,firstSeenChapterIndex INTEGER,confidence TEXT," +
                "evidenceId TEXT,updatedAt INTEGER)",
        )
        db.execSQL("CREATE UNIQUE INDEX kb_key_entity_aliases ON kb_old_entity_aliases(op,rid)")
        db.execSQL("CREATE TABLE kb_new_entity_aliases AS SELECT * FROM kb_old_entity_aliases WHERE 0")
        db.execSQL(
            "INSERT INTO canonical_entities " +
                "(entityId,bookId,entityType,canonicalName,firstSeenChapterIndex,lastSeenChapterIndex," +
                "firstSeenStableChapterId,knowledgeRevision,updatedAt) VALUES(?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>("entity-1", "book-1", "PERSON", "林风", 0, 0, "chapter-1", 1L, 1L),
        )
        db.execSQL(
            "INSERT INTO entity_aliases " +
                "(bookId,entityId,aliasText,normalizedAlias,firstSeenChapterIndex,confidence,updatedAt,sourceType) " +
                "VALUES(?,?,?,?,?,?,?,?)",
            arrayOf<Any?>("book-1", "entity-1", "林风", "林风", 0, "AUTO", 1L, "LEGACY"),
        )

        runBlocking {
            KnowledgeCorrectionJournal(db).record("book-1") {
                db.execSQL(
                    "UPDATE entity_aliases SET confidence='MANUAL' WHERE bookId=? AND entityId=?",
                    arrayOf<Any?>("book-1", "entity-1"),
                )
            }
        }

        val confidence = db.query(
            "SELECT confidence FROM entity_aliases WHERE bookId=? AND entityId=?",
            arrayOf<Any?>("book-1", "entity-1"),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0)
        }
        val shadowColumns = db.query("PRAGMA table_info(kb_old_entity_aliases)").use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
        }
        assertEquals("MANUAL", confidence)
        assertEquals(14, shadowColumns.size)
        db.close()
    }

    @Test
    fun migrate29To30AddsMergeProvenanceWithoutTouchingExistingData() {
        val before = helper.createDatabase(TEST_DB_29_30, 29)
        before.execSQL(
            "INSERT INTO book_knowledge_revision " +
                "(bookId, revision, relationLedgerGeneration, builtForKnowledgeRevision) " +
                "VALUES (?, ?, ?, ?)",
            arrayOf<Any?>("book-1", 9L, "", -1L),
        )
        before.close()

        val db = helper.runMigrationsAndValidate(
            TEST_DB_29_30,
            30,
            true,
            AppDatabase.MIGRATION_29_30,
        )
        val revision = db.query(
            "SELECT revision FROM book_knowledge_revision WHERE bookId=?",
            arrayOf("book-1"),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getLong(0)
        }
        assertEquals(9L, revision)
        db.execSQL(
            "INSERT INTO knowledge_entity_merge_provenance " +
                "(mergeId, bookId, sourceEntityId, targetEntityId, triggeringAliasText, " +
                "triggeringNormalizedAlias, triggeringEvidenceId, movedMentionIds, movedAliasIds, " +
                "movedEventParticipants, sourceCanonicalSnapshot, targetCanonicalSnapshot, " +
                "mergedAt, reversedAt) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(
                "merge-1", "book-1", "azhu", "abi", "阿朱", "阿朱", "ev-1",
                "[1,2]", "[3]", "[]", "{}", "{}", 100L, null,
            ),
        )
        val row = db.query(
            "SELECT mergeId, sourceEntityId, targetEntityId, reversedAt " +
                "FROM knowledge_entity_merge_provenance WHERE bookId=?",
            arrayOf("book-1"),
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            listOf(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.isNull(3))
        }
        assertEquals(listOf("merge-1", "azhu", "abi", true), row)
        db.close()
    }

    @Test
    fun migrate30To31AddsVocabEntriesTable() {
        helper.createDatabase(TEST_DB_30_31, 30).close()
        val db = helper.runMigrationsAndValidate(
            TEST_DB_30_31,
            31,
            true,
            AppDatabase.MIGRATION_30_31,
        )
        db.execSQL(
            "INSERT INTO vocab_entries " +
                "(word, kind, phonetic, pos, translation, bookId, bookTitle, chapterIndex, tags, masteryLevel, createdAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "abandon", "en", "/e'b\u00e6nd\u0259n/", "v.", "\u629b\u5f03\uff1b\u653e\u5f03", "book-1", "\u6d4b\u8bd5\u4e66", 0, "cet4 cet6", 0, 1L,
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
        const val TEST_DB_26_27 = "knowledge-migration-test-26-27"
        const val TEST_DB_27_28 = "knowledge-migration-test-27-28"
        const val TEST_DB_28_29 = "knowledge-migration-test-28-29"
        const val TEST_DB_29_30 = "knowledge-migration-test-29-30"
        const val TEST_DB_30_31 = "knowledge-migration-test-30-31"
        const val TEST_DB_15_27 = "knowledge-migration-test-15-27"
        const val TEST_DB_JOURNAL = "knowledge-migration-test-journal"
    }
}
