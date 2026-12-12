package com.booknext.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.booknext.app.data.local.db.AnnotationEntity
import com.booknext.app.data.local.db.AppDatabase
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.data.local.db.ChapterIdentityEntity
import com.booknext.app.data.local.db.ChapterEntityMentionEntity
import com.booknext.app.data.local.db.ChapterKnowledgeStatus
import com.booknext.app.data.local.db.ChapterKnowledgeStatusEntity
import com.booknext.app.data.local.db.ChapterSourceMetaEntity
import com.booknext.app.data.local.db.ChapterSummaryEntity
import com.booknext.app.data.local.db.EntityAliasEntity
import com.booknext.app.data.local.db.EntityAttributeEntity
import com.booknext.app.data.local.db.EntitySuspectedLinkEntity
import com.booknext.app.data.local.db.EventLinkEntity
import com.booknext.app.data.local.db.EventParticipantEntity
import com.booknext.app.data.local.db.EventSourceEntity
import com.booknext.app.data.local.db.KnowledgeBlockEntity
import com.booknext.app.data.local.db.KnowledgeBuildStateEntity
import com.booknext.app.data.local.db.KnowledgeDependencyEntity
import com.booknext.app.data.local.db.KnowledgeEventEntity
import com.booknext.app.data.local.db.KnowledgeEvidenceEntity
import com.booknext.app.data.local.db.KnowledgeExtractionAttemptEntity
import com.booknext.app.data.local.db.KnowledgeFactEntity
import com.booknext.app.data.local.db.KnowledgeLocalPassEntity
import com.booknext.app.data.local.db.KnowledgeRunEventEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KnowledgeDerivedDataCleanerTest {
    private lateinit var context: Context
    private lateinit var database: AppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun clearRemovesOnlyDerivedKnowledgeAndPreservesBookData() = runBlocking {
        seedBookData()
        seedDerivedData()
        val cleaner = KnowledgeDerivedDataCleaner(
            database = database,
            chapterKnowledge = ChapterKnowledgeRepository(
                database.chapterSummaryDao(),
                database.chapterCharacterDao(),
                database.chapterLayerSummaryDao(),
                database.chapterPlaceDao(),
                database.chapterKnowledgeStatusDao(),
                database.bookKnowledgeRevisionDao(),
            ),
            entityDao = database.knowledgeEntityGraphDao(),
            eventDao = database.knowledgeEventGraphDao(),
            dependencyDao = database.knowledgeDependencyDao(),
            localPassDao = database.knowledgeLocalPassDao(),
            attemptDao = database.knowledgeExtractionAttemptDao(),
            sourceMetaDao = database.chapterSourceMetaDao(),
            attributeDao = database.entityAttributeDao(),
            stateDao = database.knowledgeBuildStateDao(),
            searchIndexer = KnowledgeSearchIndexer(context),
            passageStore = KnowledgePassageStore(context),
            vectorStore = KnowledgeVectorStore(context),
        )

        cleaner.clear(BOOK)

        val book = database.bookDao().getById(BOOK)
        assertNotNull(book)
        assertEquals("chapter=3", book?.progress)
        assertEquals(0.42f, book?.readingPercent ?: 0f, 0.001f)
        assertEquals(1, database.annotationDao().getAll().size)

        DERIVED_TABLES.forEach { table ->
            assertEquals("$table should be empty", 0, count(table))
        }
    }

    private suspend fun seedBookData() {
        database.bookDao().upsert(
            BookEntity(
                bookId = BOOK,
                title = "保留测试书",
                author = "作者",
                format = "epub",
                progress = "chapter=3",
                readingPercent = 0.42f,
            ),
        )
        database.annotationDao().upsert(
            AnnotationEntity(
                id = "annotation-1",
                bookId = BOOK,
                locatorJson = "{}",
                type = "highlight",
                selectedText = "不应被删除",
            ),
        )
    }

    private suspend fun seedDerivedData() {
        val stateDao = database.knowledgeBuildStateDao()
        stateDao.upsertState(KnowledgeBuildStateEntity(bookId = BOOK, totalChapters = 10))
        stateDao.insertEvent(KnowledgeRunEventEntity(bookId = BOOK, eventType = "completed"))
        stateDao.upsertIdentity(
            ChapterIdentityEntity(
                bookId = BOOK,
                stableChapterId = "stable-1",
                chapterIndex = 0,
                normalizedContentHash = "hash-1",
            ),
        )

        database.chapterSummaryDao().upsertAll(
            listOf(ChapterSummaryEntity(BOOK, 0, "摘要", "test")),
        )
        database.chapterKnowledgeStatusDao().upsertAll(
            listOf(
                ChapterKnowledgeStatusEntity(
                    bookId = BOOK,
                    chapterIndex = 0,
                    promptVersion = 1,
                    schemaVersion = 1,
                    model = "test",
                    summaryStatus = ChapterKnowledgeStatus.DONE,
                    characterStatus = ChapterKnowledgeStatus.DONE,
                ),
            ),
        )
        database.bookKnowledgeRevisionDao().setRevision(BOOK, 3)
        database.chapterSourceMetaDao().upsertAll(
            listOf(ChapterSourceMetaEntity(BOOK, "stable-1", 0, "BODY", "high", "test")),
        )

        database.knowledgeLocalPassDao().upsert(
            KnowledgeLocalPassEntity(BOOK, "stable-1", 0, 2, "hash-1", "raw", "test", 1),
        )
        database.knowledgeExtractionAttemptDao().insertAll(
            listOf(
                KnowledgeExtractionAttemptEntity(
                    bookId = BOOK,
                    stableChapterId = "stable-1",
                    chapterIndex = 0,
                    mode = "direct",
                    passIndex = 1,
                    status = "done",
                    finishReason = "stop",
                    validationState = "valid",
                    promptVersion = 1,
                    schemaVersion = 1,
                    model = "test",
                    errorCode = null,
                    startedAt = 1,
                    updatedAt = 2,
                ),
            ),
        )

        database.knowledgeDependencyDao().upsertBlock(
            KnowledgeBlockEntity(
                blockId = "block-1",
                bookId = BOOK,
                blockIndex = 0,
                startChapter = 0,
                endChapter = 0,
                promptVersion = 1,
                schemaVersion = 1,
            ),
        )
        database.knowledgeDependencyDao().insertDependencies(
            listOf(
                KnowledgeDependencyEntity(
                    bookId = BOOK,
                    parentType = "CHAPTER",
                    parentId = "stable-1",
                    childType = "BLOCK",
                    childId = "block-1",
                ),
            ),
        )

        database.knowledgeEntityGraphDao().upsertEntity(
            com.booknext.app.data.local.db.CanonicalEntityEntity(
                entityId = "entity-1",
                bookId = BOOK,
                entityType = "PERSON",
                canonicalName = "人物",
                firstSeenChapterIndex = 0,
                lastSeenChapterIndex = 0,
                firstSeenStableChapterId = "stable-1",
            ),
        )
        database.knowledgeEntityGraphDao().upsertAlias(
            EntityAliasEntity(
                bookId = BOOK,
                entityId = "entity-1",
                aliasText = "别称",
                normalizedAlias = "别称",
                firstSeenChapterIndex = 0,
            ),
        )
        database.knowledgeEntityGraphDao().insertMention(
            ChapterEntityMentionEntity(
                bookId = BOOK,
                stableChapterId = "stable-1",
                chapterIndex = 0,
                entityId = "entity-1",
                rawNameInChapter = "人物",
                normalizedAlias = "人物",
            ),
        )
        database.knowledgeEntityGraphDao().insertSuspectedLink(
            EntitySuspectedLinkEntity(
                bookId = BOOK,
                aliasText = "疑似",
                normalizedAlias = "疑似",
                candidateEntityId = "entity-1",
                suggestedCanonicalEntityId = "entity-1",
            ),
        )
        database.knowledgeEntityGraphDao().upsertEvidence(
            KnowledgeEvidenceEntity(
                evidenceId = "evidence-1",
                bookId = BOOK,
                stableChapterId = "stable-1",
                chapterIndex = 0,
                formatType = "quote",
                locatorType = "offset",
                locatorData = "0",
                quoteText = "原文",
                normalizedText = "原文",
            ),
        )
        database.entityAttributeDao().upsertAll(
            listOf(EntityAttributeEntity(BOOK, "entity-1", "itemClass", "KEY")),
        )

        database.knowledgeEventGraphDao().upsertFact(
            KnowledgeFactEntity(
                factId = "fact-1",
                bookId = BOOK,
                stableChapterId = "stable-1",
                chapterIndex = 0,
                factType = "SUMMARY",
                predicate = "摘要",
                promptVersion = 1,
                schemaVersion = 1,
            ),
        )
        database.knowledgeEventGraphDao().upsertEvent(
            KnowledgeEventEntity(
                eventId = "event-1",
                bookId = BOOK,
                eventType = "STATE_CHANGE",
                title = "事件",
                promptVersion = 1,
                schemaVersion = 1,
            ),
        )
        database.knowledgeEventGraphDao().insertParticipants(
            listOf(EventParticipantEntity(eventId = "event-1", entityId = "entity-1")),
        )
        database.knowledgeEventGraphDao().insertSources(
            listOf(EventSourceEntity(eventId = "event-1", bookId = BOOK, evidenceId = "evidence-1", stableChapterId = "stable-1", chapterIndex = 0)),
        )
        database.knowledgeEventGraphDao().insertLinks(
            listOf(EventLinkEntity(bookId = BOOK, fromEventId = "event-1", toEventId = "event-1", linkType = "self")),
        )
    }

    private fun count(table: String): Int =
        database.openHelper.writableDatabase.query("SELECT COUNT(*) FROM `$table`").use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    private companion object {
        const val BOOK = "cleaner-book"
        val DERIVED_TABLES = listOf(
            "book_knowledge_state",
            "book_knowledge_run_events",
            "chapter_identity_map",
            "chapter_summaries",
            "chapter_characters",
            "chapter_layer_summaries",
            "chapter_places",
            "chapter_entity_mentions",
            "chapter_knowledge_status",
            "book_knowledge_revision",
            "chapter_source_meta",
            "knowledge_local_passes",
            "knowledge_extraction_attempts",
            "knowledge_blocks",
            "knowledge_dependencies",
            "canonical_entities",
            "entity_aliases",
            "entity_suspected_links",
            "knowledge_evidence",
            "entity_attributes",
            "chapter_facts",
            "knowledge_events",
            "event_participants",
            "event_sources",
            "event_links",
        )
    }
}
