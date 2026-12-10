package com.booknext.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.booknext.app.ai.KnowledgeChapterDraft
import com.booknext.app.ai.KnowledgeChunkDraft
import com.booknext.app.ai.KnowledgeEvidenceCandidate
import com.booknext.app.ai.KnowledgeNamedDraft
import com.booknext.app.data.local.db.AppDatabase
import com.booknext.app.data.local.db.ChapterIdentityEntity
import com.booknext.app.data.local.db.EventSourceEntity
import com.booknext.app.data.local.db.KnowledgeEventEntity
import com.booknext.app.data.local.db.KnowledgeEvidenceEntity
import com.booknext.app.data.local.db.KnowledgeType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KnowledgeV2WriterIdempotencyTest {
    private lateinit var database: AppDatabase
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun writingSameBlockTwiceDoesNotDuplicateSourcesAndKeepsParticipants() = runBlocking {
        val writer = writer()
        val identities = listOf(
            identity(0, "chapter-0"),
            identity(1, "chapter-1"),
        ).associateBy { it.chapterIndex }
        database.knowledgeBuildStateDao().upsertIdentities(identities.values.toList())
        val draft = KnowledgeChunkDraft(
            blockSummary = "林风拜入青云宗并认识张师兄。",
            chapters = listOf(
                chapterDraft(0),
                chapterDraft(1),
            ),
        )

        assertTrue(writer.writeBlock(
            bookId = BOOK,
            model = "fake",
            identities = identities,
            draft = draft,
            blockIndex = 0,
            blockStart = 0,
            blockEnd = 1,
            blockSummary = draft.blockSummary,
        ).ok)
        assertTrue(writer.writeBlock(
            bookId = BOOK,
            model = "fake",
            identities = identities,
            draft = draft,
            blockIndex = 0,
            blockStart = 0,
            blockEnd = 1,
            blockSummary = draft.blockSummary,
        ).ok)

        val events = database.knowledgeEventGraphDao().eventsVisibleAt(BOOK, 10)
        assertEquals(2, events.size)
        val sources = database.knowledgeEventGraphDao().sourcesFor(events.map { it.eventId })
        assertEquals(2, sources.size)
        val participants = database.knowledgeEventGraphDao().participantsFor(events.map { it.eventId })
        // 第一章证据只直接出现林风，张师兄只是模型提示；第二章两人的名字都在证据中。
        // 新解析器不再把没有证据支持的人升级为 HIGH，因此最终是 1 + 2 = 3 条参与者。
        assertEquals(3, participants.size)
        assertTrue(participants.all { it.entityId.isNotBlank() })
        assertTrue(participants.all { it.resolutionMethod == "evidence_name" })

        val suppressed = events.first()
        database.knowledgeEventGraphDao().setEventKnowledgeType(
            BOOK, suppressed.eventId, "CONTRADICTED", System.currentTimeMillis(),
        )
        assertTrue(writer.writeBlock(
            bookId = BOOK,
            model = "fake",
            identities = identities,
            draft = draft,
            blockIndex = 0,
            blockStart = 0,
            blockEnd = 1,
            blockSummary = draft.blockSummary,
        ).ok)
        val afterRebuild = database.knowledgeEventGraphDao().eventsVisibleAt(BOOK, 10)
            .first { it.eventId == suppressed.eventId }
        assertEquals("CONTRADICTED", afterRebuild.knowledgeType)
    }

    @Test
    fun contradictedLegacyEventIdFollowsContentAcrossStableIdUpgrade() = runBlocking {
        val writer = writer()
        val identity = identity(0, "chapter-0")
        database.knowledgeBuildStateDao().upsertIdentities(listOf(identity))
        val evidenceId = "legacy-evidence"
        database.knowledgeEntityGraphDao().upsertEvidence(
            KnowledgeEvidenceEntity(
                evidenceId = evidenceId,
                bookId = BOOK,
                stableChapterId = identity.stableChapterId,
                chapterIndex = 0,
                formatType = "EPUB",
                locatorType = "chapter_quote",
                locatorData = "chapter-0.xhtml",
                quoteText = "林风拜入青云宗",
                normalizedText = "林风拜入青云宗",
            ),
        )
        database.knowledgeEventGraphDao().upsertEvent(
            KnowledgeEventEntity(
                eventId = "v2_legacy_index_event",
                bookId = BOOK,
                eventType = "EVENT",
                title = "林风拜入青云宗",
                description = "林风拜入青云宗",
                knowledgeType = KnowledgeType.CONTRADICTED.name,
                promptVersion = 1,
                schemaVersion = 1,
            ),
        )
        database.knowledgeEventGraphDao().insertSources(
            listOf(
                EventSourceEntity(
                    eventId = "v2_legacy_index_event",
                    bookId = BOOK,
                    evidenceId = evidenceId,
                    stableChapterId = identity.stableChapterId,
                    chapterIndex = 0,
                    sequence = 0,
                ),
            ),
        )

        val draft = KnowledgeChunkDraft(
            blockSummary = null,
            chapters = listOf(chapterDraft(0)),
        )
        assertTrue(
            writer.writeBlock(
                bookId = BOOK,
                model = "fake",
                identities = mapOf(0 to identity),
                draft = draft,
                blockIndex = 0,
                blockStart = 0,
                blockEnd = 0,
                blockSummary = null,
            ).ok,
        )

        val rebuilt = database.knowledgeEventGraphDao().eventsVisibleAt(BOOK, 0)
            .single { it.title == "林风拜入青云宗" }
        assertEquals(KnowledgeType.CONTRADICTED.name, rebuilt.knowledgeType)
        assertTrue(rebuilt.eventId != "v2_legacy_index_event")
    }

    private fun writer(): KnowledgeV2Writer {
        val legacy = ChapterKnowledgeRepository(
            database.chapterSummaryDao(),
            database.chapterCharacterDao(),
            database.chapterLayerSummaryDao(),
            database.chapterPlaceDao(),
            database.chapterKnowledgeStatusDao(),
            database.bookKnowledgeRevisionDao(),
        )
        return KnowledgeV2Writer(
            database = database,
            legacy = legacy,
            entityDao = database.knowledgeEntityGraphDao(),
            eventDao = database.knowledgeEventGraphDao(),
            dependencyDao = database.knowledgeDependencyDao(),
            searchIndexer = KnowledgeSearchIndexer(context),
            correction = KnowledgeCorrectionService(
                database,
                database.knowledgeEntityGraphDao(),
                database.knowledgeEventGraphDao(),
                database.knowledgeDependencyDao(),
                database.knowledgeBuildStateDao(),
            ),
        )
    }

    private fun identity(index: Int, stableId: String) = ChapterIdentityEntity(
        bookId = BOOK,
        stableChapterId = stableId,
        chapterIndex = index,
        title = "第${index + 1}章",
        normalizedContentHash = "hash-$index",
        normalizedCharCount = 20,
        sourceHref = "chapter-$index.xhtml",
    )

    private fun chapterDraft(index: Int) = KnowledgeChapterDraft(
        chapterIndex = index,
        summary = if (index == 0) "林风拜入青云宗。" else "张师兄带林风熟悉宗门。",
        summaryEvidence = "原文",
        events = listOf(
            KnowledgeEvidenceCandidate(
                quote = if (index == 0) "林风拜入青云宗" else "张师兄带林风熟悉宗门",
                participants = listOf("林风", "张师兄"),
            ),
        ),
        characters = listOf(
            KnowledgeNamedDraft("林风", "外门弟子", "林风拜入青云宗"),
            KnowledgeNamedDraft("张师兄", "师兄", "张师兄带林风熟悉宗门"),
        ),
        places = emptyList(),
        factions = emptyList(),
        items = emptyList(),
    )

    private companion object {
        const val BOOK = "book-idempotent"
    }
}
