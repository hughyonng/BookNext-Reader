package com.booknext.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.ChapterIdentityPlanner
import com.booknext.app.ai.KnowledgeChapterSourceKind
import com.booknext.app.data.local.db.AppDatabase
import com.booknext.app.data.local.db.CanonicalEntityEntity
import com.booknext.app.data.local.db.ChapterEntityMentionEntity
import com.booknext.app.data.local.db.ChapterIdentityEntity
import com.booknext.app.data.local.db.ChapterKnowledgeStatus
import com.booknext.app.data.local.db.ChapterKnowledgeStatusEntity
import com.booknext.app.data.local.db.ChapterSourceMetaEntity
import com.booknext.app.data.local.db.EntityAliasEntity
import com.booknext.app.data.local.db.EventSourceEntity
import com.booknext.app.data.local.db.KnowledgeBuildLevel
import com.booknext.app.data.local.db.KnowledgeBuildStateEntity
import com.booknext.app.data.local.db.KnowledgeBuildStatus
import com.booknext.app.data.local.db.KnowledgeEvidenceEntity
import com.booknext.app.data.local.db.KnowledgeEvidenceOffsetBasis
import com.booknext.app.data.local.db.KnowledgeEvidenceOffsetSource
import com.booknext.app.data.local.db.KnowledgeEventEntity
import com.booknext.app.data.local.db.KnowledgeFactEntity
import com.booknext.app.data.local.db.KnowledgeAliasResolutionValues
import com.booknext.app.data.local.db.KnowledgeType
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KnowledgeP0WorkflowInstrumentedTest {
    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var databaseName: String

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        databaseName = "knowledge-p0-${UUID.randomUUID()}.db"
        database = openDatabase()
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) database.close()
        if (::databaseName.isInitialized) context.deleteDatabase(databaseName)
    }

    private fun openDatabase(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()

    private fun reconciler() = KnowledgeP0Reconciler(
        database = database,
        stateDao = database.knowledgeBuildStateDao(),
        sourceDao = database.chapterSourceMetaDao(),
        eventDao = database.knowledgeEventGraphDao(),
        entityDao = database.knowledgeEntityGraphDao(),
        resolutionDao = database.knowledgeAliasResolutionDao(),
    )

    private fun corrections() = KnowledgeCorrectionService(
        database = database,
        entityDao = database.knowledgeEntityGraphDao(),
        eventDao = database.knowledgeEventGraphDao(),
        dependencyDao = database.knowledgeDependencyDao(),
        stateDao = database.knowledgeBuildStateDao(),
    )

    private fun statusService() = KnowledgeStatusService(
        stateDao = database.knowledgeBuildStateDao(),
        chapters = ChapterRepository(database.chapterDao()),
        sources = database.chapterSourceMetaDao(),
        events = database.knowledgeEventGraphDao(),
        reconciler = reconciler(),
    )

    @Test
    fun reconcilePersistsBodyDenominatorAndSourceMetaAcrossRestart() = runBlocking {
        val (chapters, identities) = seedStaleCompletedBook()
        val first = reconciler().reconcile(BOOK, chapters)

        assertEquals(1, first.bodyChapters)
        assertEquals(1, first.doneChapters)
        assertTrue(first.stateChanged)
        assertTrue(first.sourceMetaChanged)
        val state = database.knowledgeBuildStateDao().stateFor(BOOK)!!
        assertEquals(1, state.totalChapters)
        assertEquals(1, state.doneChapters)
        assertEquals(KnowledgeBuildStatus.COMPLETED, state.status)
        val sources = database.chapterSourceMetaDao().forBook(BOOK)
        assertEquals(KnowledgeChapterSourceKind.FRONT_MATTER.name, sources.first { it.chapterIndex == 0 }.sourceKind)
        assertEquals(KnowledgeChapterSourceKind.BODY.name, sources.first { it.chapterIndex == 1 }.sourceKind)

        val second = reconciler().reconcile(BOOK, chapters)
        assertFalse(second.stateChanged)
        assertFalse(second.sourceMetaChanged)
        assertFalse(second.identitiesChanged)
        assertEquals(0, second.aliasResolutionsAdded)

        database.close()
        database = openDatabase()
        val status = statusService().status(BOOK)!!
        assertEquals(1, status.totalChapters)
        assertEquals(1, status.doneChapters)
        assertTrue(status.ready)
        assertEquals(identities.map { it.normalizedContentHash },
            database.knowledgeBuildStateDao().identitiesFor(BOOK).map { it.normalizedContentHash })
    }

    @Test
    fun reconcileMarksCrossTypeHighConfidenceAliasAsDistinctAndClearsConflict() = runBlocking {
        val (chapters, identities) = seedStaleCompletedBook()
        val stable = identities.first().stableChapterId
        database.knowledgeEntityGraphDao().upsertEntities(
            listOf(
                CanonicalEntityEntity("faction", BOOK, "FACTION", "少林派", 0, 0, stable),
                CanonicalEntityEntity("place", BOOK, "PLACE", "少林派", 0, 0, stable),
            ),
        )
        database.knowledgeEntityGraphDao().upsertAlias(
            EntityAliasEntity(
                bookId = BOOK,
                entityId = "faction",
                aliasText = "少林派",
                normalizedAlias = "少林派",
                firstSeenChapterIndex = 0,
                confidence = "HIGH",
            ),
        )
        database.knowledgeEntityGraphDao().upsertAlias(
            EntityAliasEntity(
                bookId = BOOK,
                entityId = "place",
                aliasText = "少林派",
                normalizedAlias = "少林派",
                firstSeenChapterIndex = 0,
                confidence = "HIGH",
            ),
        )
        assertEquals(1, database.knowledgeEventGraphDao().ambiguousAliases(BOOK))

        val result = reconciler().reconcile(BOOK, chapters)
        assertEquals(1, result.aliasResolutionsAdded)
        assertEquals(0, database.knowledgeEventGraphDao().ambiguousAliases(BOOK))
        val resolutions = database.knowledgeAliasResolutionDao().forBook(BOOK)
        assertEquals(1, resolutions.size)
        assertEquals(KnowledgeAliasResolutionValues.CONFIRMED_DISTINCT, resolutions.single().resolution)
        assertEquals("faction", resolutions.single().firstEntityId)
        assertEquals("place", resolutions.single().secondEntityId)
        assertTrue(statusService().status(BOOK)!!.ready)

        assertEquals(0, reconciler().reconcile(BOOK, chapters).aliasResolutionsAdded)
        database.close()
        database = openDatabase()
        assertEquals(0, database.knowledgeEventGraphDao().ambiguousAliases(BOOK))
        assertEquals(1, database.knowledgeAliasResolutionDao().forBook(BOOK).size)
    }

    @Test
    fun reconcileQuarantinesUnsupportedNonSelfAliasAndKeepsEvidenceBackedAlias() = runBlocking {
        val (chapters, identities) = seedStaleCompletedBook()
        val stable = identities.first().stableChapterId
        val entityDao = database.knowledgeEntityGraphDao()
        entityDao.upsertEntities(
            listOf(
                CanonicalEntityEntity("duanyu", BOOK, "PERSON", "段誉", 0, 0, stable),
                CanonicalEntityEntity("zhongling", BOOK, "PERSON", "钟灵", 0, 0, stable),
            ),
        )
        entityDao.upsertEvidence(
            KnowledgeEvidenceEntity(
                evidenceId = "ev-alias",
                bookId = BOOK,
                stableChapterId = stable,
                chapterIndex = 0,
                formatType = "EPUB",
                locatorType = "chapter_quote",
                locatorData = "chapter-1.xhtml",
                quoteText = "段誉，又名段兄",
                normalizedText = "段誉，又名段兄",
                charStart = 0,
                charEnd = 7,
                sourceContentHash = "hash",
                offsetBasis = KnowledgeEvidenceOffsetBasis.RAW_CHAPTER,
                offsetSource = KnowledgeEvidenceOffsetSource.PERSISTED,
            ),
        )
        entityDao.upsertAlias(
            EntityAliasEntity(
                bookId = BOOK,
                entityId = "duanyu",
                aliasText = "段誉",
                normalizedAlias = "段誉",
                firstSeenChapterIndex = 0,
                confidence = "HIGH",
            ),
        )
        entityDao.upsertAlias(
            EntityAliasEntity(
                bookId = BOOK,
                entityId = "duanyu",
                aliasText = "段兄",
                normalizedAlias = "段兄",
                firstSeenChapterIndex = 0,
                confidence = "HIGH",
                evidenceId = "ev-alias",
            ),
        )
        entityDao.upsertAlias(
            EntityAliasEntity(
                bookId = BOOK,
                entityId = "zhongling",
                aliasText = "灵儿",
                normalizedAlias = "灵儿",
                firstSeenChapterIndex = 0,
                confidence = "HIGH",
            ),
        )

        val first = reconciler().reconcile(BOOK, chapters)
        assertEquals(1, first.invalidAliasesQuarantined)
        assertEquals(
            setOf("段誉", "段兄"),
            entityDao.allAliases(BOOK).mapTo(hashSetOf()) { it.aliasText },
        )
        val quarantined = entityDao.allSuspectedLinks(BOOK).single { it.status == "quarantined" }
        assertEquals("灵儿", quarantined.aliasText)
        assertEquals("zhongling", quarantined.candidateEntityId)

        val second = reconciler().reconcile(BOOK, chapters)
        assertEquals(0, second.invalidAliasesQuarantined)
        assertEquals(1, entityDao.allSuspectedLinks(BOOK).count { it.status == "quarantined" })
    }

    @Test
    fun explicitAliasBackfillWritesEvidenceAndKeepsCanonicalConflictForReview() = runBlocking {
        val chapters = listOf(
            BookChapter(
                index = 0,
                title = "第一章",
                text = "甘宝宝有个外号叫作‘俏药叉’。黑娃学名鹿兆谦。",
                href = "chapter1.xhtml",
            ),
        )
        val identities = ChapterIdentityPlanner.plan(BOOK, emptyList(), chapters)
        database.chapterDao().upsertAll(ChapterRepository.toEntities(BOOK, chapters))
        database.knowledgeBuildStateDao().upsertIdentities(identities)
        val stable = identities.single().stableChapterId
        val entityDao = database.knowledgeEntityGraphDao()
        entityDao.upsertEntities(
            listOf(
                CanonicalEntityEntity("gan", BOOK, "PERSON", "甘宝宝", 0, 0, stable),
                CanonicalEntityEntity("hewa", BOOK, "PERSON", "黑娃", 0, 0, stable),
                CanonicalEntityEntity("luzq", BOOK, "PERSON", "鹿兆谦", 0, 0, stable),
            ),
        )
        val service = KnowledgeExplicitAliasBackfill(
            database = database,
            entityDao = entityDao,
            stateDao = database.knowledgeBuildStateDao(),
        )

        val result = service.backfill(BOOK, chapters)

        assertEquals(1, result.aliasesInserted)
        assertEquals(1, result.evidenceWritten)
        assertEquals(1, result.conflicts)
        val alias = entityDao.allAliases(BOOK).single { it.normalizedAlias == "俏药叉" }
        assertEquals("gan", alias.entityId)
        assertEquals("HIGH", alias.confidence)
        val evidence = entityDao.evidenceVisibleAt(BOOK, Int.MAX_VALUE)
            .single { it.evidenceId == alias.evidenceId }
        assertEquals(
            evidence.quoteText,
            chapters.single().text.substring(evidence.charStart.toInt(), evidence.charEnd.toInt()),
        )
        assertTrue(evidence.quoteText.contains("俏药叉"))
        val conflict = entityDao.allSuspectedLinks(BOOK).single { it.normalizedAlias == "鹿兆谦" }
        assertEquals("pending", conflict.status)
        assertEquals("luzq", conflict.candidateEntityId)
        assertEquals("hewa", conflict.suggestedCanonicalEntityId)
        assertFalse(entityDao.allAliases(BOOK).any { it.normalizedAlias == "鹿兆谦" })
    }

    @Test
    fun mergeAndUndoSurviveDatabaseReopen() = runBlocking {
        val stable = "stable-0"
        database.knowledgeEntityGraphDao().upsertEntities(
            listOf(
                CanonicalEntityEntity("target", BOOK, "PERSON", "林风", 0, 0, stable),
                CanonicalEntityEntity("source", BOOK, "PERSON", "林风", 0, 0, stable),
            ),
        )
        database.knowledgeEntityGraphDao().upsertAlias(
            EntityAliasEntity(
                bookId = BOOK,
                entityId = "target",
                aliasText = "林风",
                normalizedAlias = "林风",
                firstSeenChapterIndex = 0,
                confidence = "HIGH",
            ),
        )
        database.knowledgeEntityGraphDao().upsertAlias(
            EntityAliasEntity(
                bookId = BOOK,
                entityId = "source",
                aliasText = "林风",
                normalizedAlias = "林风",
                firstSeenChapterIndex = 0,
                confidence = "HIGH",
            ),
        )

        corrections().mergeEntities(BOOK, "source", "target")
        assertEquals(1, database.knowledgeEntityGraphDao().allEntities(BOOK).size)
        assertTrue(database.knowledgeEntityGraphDao().allAliases(BOOK).all { it.entityId == "target" })

        database.close()
        database = openDatabase()
        corrections().undoLast(BOOK)
        assertEquals(2, database.knowledgeEntityGraphDao().allEntities(BOOK).size)
        assertEquals(2, database.knowledgeEntityGraphDao().allAliases(BOOK).size)
    }

    @Test
    fun splitAndUndoRestoreMentionAndAlias() = runBlocking {
        val stable = "stable-0"
        database.knowledgeEntityGraphDao().upsertEntity(
            CanonicalEntityEntity("entity", BOOK, "PERSON", "林风", 0, 0, stable),
        )
        database.knowledgeEntityGraphDao().upsertAlias(
            EntityAliasEntity(
                bookId = BOOK,
                entityId = "entity",
                aliasText = "阿风",
                normalizedAlias = "阿风",
                firstSeenChapterIndex = 0,
                confidence = "HIGH",
            ),
        )
        database.knowledgeEntityGraphDao().insertMention(
            ChapterEntityMentionEntity(
                bookId = BOOK,
                stableChapterId = stable,
                chapterIndex = 0,
                entityId = "entity",
                rawNameInChapter = "阿风",
                normalizedAlias = "阿风",
                charStart = 1,
                charEnd = 3,
                status = "RESOLVED",
            ),
        )

        corrections().splitEntity(BOOK, "entity", "阿风", "小风")
        assertEquals(2, database.knowledgeEntityGraphDao().allEntities(BOOK).size)
        val split = database.knowledgeEntityGraphDao().allEntities(BOOK).first { it.entityId != "entity" }
        val splitAlias = database.knowledgeEntityGraphDao().aliasesForEntity(BOOK, split.entityId).single()
        assertEquals("阿风", splitAlias.normalizedAlias)
        assertEquals(split.entityId, database.knowledgeEntityGraphDao().mentionsForAlias(BOOK, "阿风").single().entityId)

        corrections().undoLast(BOOK)
        assertEquals(1, database.knowledgeEntityGraphDao().allEntities(BOOK).size)
        assertEquals("entity", database.knowledgeEntityGraphDao().mentionsForAlias(BOOK, "阿风").single().entityId)
    }

    @Test
    fun confirmParticipantAndUndoRestoreLinkStatus() = runBlocking {
        val stable = "stable-0"
        val entityDao = database.knowledgeEntityGraphDao()
        val eventDao = database.knowledgeEventGraphDao()
        entityDao.upsertEntity(CanonicalEntityEntity("person", BOOK, "PERSON", "林风", 0, 0, stable))
        entityDao.upsertEvidence(
            KnowledgeEvidenceEntity(
                evidenceId = "ev-1",
                bookId = BOOK,
                stableChapterId = stable,
                chapterIndex = 0,
                formatType = "EPUB",
                locatorType = "chapter_quote",
                locatorData = "chapter-1.xhtml",
                quoteText = "林风进入山门",
                normalizedText = "林风进入山门",
                charStart = 1,
                charEnd = 7,
                sourceContentHash = "hash",
                offsetBasis = KnowledgeEvidenceOffsetBasis.RAW_CHAPTER,
                offsetSource = KnowledgeEvidenceOffsetSource.PERSISTED,
            ),
        )
        eventDao.upsertEvent(
            KnowledgeEventEntity(
                eventId = "event-1",
                bookId = BOOK,
                eventType = "ACTION",
                title = "林风进入山门",
                promptVersion = 4,
                schemaVersion = 4,
            ),
        )
        eventDao.insertSources(
            listOf(
                EventSourceEntity(
                    eventId = "event-1",
                    bookId = BOOK,
                    evidenceId = "ev-1",
                    stableChapterId = stable,
                    chapterIndex = 0,
                ),
            ),
        )
        val linkId = entityDao.insertSuspectedLink(
            com.booknext.app.data.local.db.EntitySuspectedLinkEntity(
                bookId = BOOK,
                aliasText = "林风",
                normalizedAlias = "林风",
                candidateEntityId = null,
                suggestedCanonicalEntityId = "person",
                evidenceId = "ev-1",
            ),
        )
        val raw = database.openHelper.writableDatabase
        raw.execSQL(
            "CREATE TABLE IF NOT EXISTS kb_held_participant(" +
                "link INTEGER PRIMARY KEY, book TEXT, event TEXT, originalEntity TEXT, proof TEXT, oldRole TEXT)",
        )
        raw.execSQL("CREATE TABLE IF NOT EXISTS kb_edits(seq INTEGER PRIMARY KEY, op TEXT UNIQUE, book TEXT)")
        raw.execSQL(
            "INSERT INTO kb_held_participant(link,book,event,originalEntity,proof,oldRole) VALUES(?,?,?,?,?,?)",
            arrayOf<Any>(linkId, BOOK, "event-1", "legacy-person", "ev-1", "人物"),
        )

        corrections().confirmParticipant(BOOK, linkId, "person")
        assertEquals("person", eventDao.participantsFor(listOf("event-1")).single().entityId)
        assertEquals("confirmed", suspectedStatus(linkId))

        corrections().undoLast(BOOK)
        assertTrue(eventDao.participantsFor(listOf("event-1")).isEmpty())
        assertEquals("pending", suspectedStatus(linkId))
    }

    private suspend fun seedStaleCompletedBook(): Pair<List<BookChapter>, List<ChapterIdentityEntity>> {
        val chapters = listOf(
            BookChapter(0, "作者简介", "作者简介\n这是作者资料。", "author.xhtml"),
            BookChapter(1, "第一章", "第一章正文内容，林风进入山门。", "chapter1.xhtml"),
        )
        database.chapterDao().upsertAll(ChapterRepository.toEntities(BOOK, chapters))
        val identities = ChapterIdentityPlanner.plan(BOOK, emptyList(), chapters)
        database.knowledgeBuildStateDao().upsertIdentities(identities)
        database.chapterSourceMetaDao().upsertAll(
            identities.map { identity ->
                ChapterSourceMetaEntity(
                    bookId = BOOK,
                    stableChapterId = identity.stableChapterId,
                    chapterIndex = identity.chapterIndex,
                    sourceKind = KnowledgeChapterSourceKind.UNKNOWN.name,
                    confidence = "low",
                    reason = "旧版本遗留分类",
                )
            },
        )
        database.chapterKnowledgeStatusDao().upsertAll(
            identities.map { identity ->
                ChapterKnowledgeStatusEntity(
                    bookId = BOOK,
                    chapterIndex = identity.chapterIndex,
                    promptVersion = 4,
                    schemaVersion = 4,
                    model = "test",
                    summaryStatus = ChapterKnowledgeStatus.DONE,
                    characterStatus = ChapterKnowledgeStatus.EMPTY_CONFIRMED,
                    eventStatus = ChapterKnowledgeStatus.EMPTY_CONFIRMED,
                )
            },
        )
        database.knowledgeEventGraphDao().upsertFacts(
            identities.map { identity ->
                KnowledgeFactEntity(
                    factId = "summary-${identity.chapterIndex}",
                    bookId = BOOK,
                    stableChapterId = identity.stableChapterId,
                    chapterIndex = identity.chapterIndex,
                    factType = "SUMMARY",
                    predicate = "摘要",
                    objectText = "摘要",
                    knowledgeType = KnowledgeType.EXPLICIT.name,
                    promptVersion = 4,
                    schemaVersion = 4,
                )
            },
        )
        database.knowledgeBuildStateDao().upsertState(
            KnowledgeBuildStateEntity(
                bookId = BOOK,
                status = KnowledgeBuildStatus.COMPLETED,
                phase = KnowledgeBuildLevel.L2,
                doneChapters = 2,
                totalChapters = 2,
                activeModel = "test",
                startedAt = 1,
                updatedAt = 1,
                completedAt = 1,
            ),
        )
        return chapters to identities
    }

    private fun suspectedStatus(linkId: Long): String =
        database.openHelper.readableDatabase.query(
            "SELECT status FROM entity_suspected_links WHERE id=?",
            arrayOf(linkId),
        ).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getString(0)
        }

    private companion object {
        const val BOOK = "p0-book"
    }
}
