package com.booknext.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.ChatMessage
import com.booknext.app.ai.KnowledgeBlockPlan
import com.booknext.app.ai.TextGenerator
import com.booknext.app.data.local.db.AppDatabase
import com.booknext.app.data.local.db.ChapterIdentityEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KnowledgeV2PipelineInstrumentedTest {
    private lateinit var database: AppDatabase
    private lateinit var context: Context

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
    fun fullPipelinePersistsNarratorEntitiesAndEventsIdempotently() = runBlocking {
        val chapters = listOf(
            BookChapter(0, "第一章", "林风走进山门。他说：我来了。"),
            BookChapter(1, "第二章", "苏晴递给林风一封信。林风收下信。"),
            BookChapter(2, "第三章", "林风打开信。信上写着青云宗集合。"),
        )
        val identities = chapters.map { chapter ->
            ChapterIdentityEntity(
                bookId = BOOK,
                stableChapterId = "chapter-${chapter.index}",
                chapterIndex = chapter.index,
                title = chapter.title,
                normalizedContentHash = "hash-${chapter.index}",
                normalizedCharCount = chapter.text.length,
                sourceHref = "chapter-${chapter.index}.xhtml",
            )
        }
        database.knowledgeBuildStateDao().upsertIdentities(identities)
        val service = ingestion()
        val generator = PipelineGenerator()
        val block = KnowledgeBlockPlan(0, 0, 2, chapters)

        val first = service.ingest(
            bookId = BOOK,
            title = "测试书",
            author = "作者",
            block = block,
            generator = generator,
            includeBlockSummary = false,
            forceEvents = true,
            multiPass = false,
            narratorProbeChapters = chapters,
        )
        assertEquals(setOf(0, 1, 2), first.done)
        assertTrue(first.failed.isEmpty())
        val firstFacts = database.knowledgeEventGraphDao().factsVisibleAt(BOOK, 10)
        val firstEvents = database.knowledgeEventGraphDao().eventsVisibleAt(BOOK, 10)
        val firstPeople = database.knowledgeEntityGraphDao().entitiesVisibleAt(BOOK, 10)
            .filter { it.entityType == "PERSON" }
        assertEquals(3, firstFacts.count { it.factType == "SUMMARY" })
        assertEquals(3, firstEvents.size)
        assertTrue(firstPeople.any { it.canonicalName == "林风" })
        val narrator = firstPeople.first { it.canonicalName == "林风" }
        assertTrue(
            database.knowledgeEntityGraphDao().aliasesForEntity(BOOK, narrator.entityId)
                .any { it.aliasText == "我" },
        )

        val second = service.ingest(
            bookId = BOOK,
            title = "测试书",
            author = "作者",
            block = block,
            generator = generator,
            includeBlockSummary = false,
            forceEvents = true,
            multiPass = false,
            narratorProbeChapters = chapters,
        )
        assertEquals(setOf(0, 1, 2), second.done)
        assertEquals(firstEvents.size, database.knowledgeEventGraphDao().eventsVisibleAt(BOOK, 10).size)
        assertEquals(
            firstPeople.size,
            database.knowledgeEntityGraphDao().entitiesVisibleAt(BOOK, 10)
                .count { it.entityType == "PERSON" },
        )
    }

    private fun ingestion(): KnowledgeV2IngestionService {
        val legacy = ChapterKnowledgeRepository(
            database.chapterSummaryDao(),
            database.chapterCharacterDao(),
            database.chapterLayerSummaryDao(),
            database.chapterPlaceDao(),
            database.chapterKnowledgeStatusDao(),
            database.bookKnowledgeRevisionDao(),
        )
        val writer = KnowledgeV2Writer(
            database = database,
            legacy = legacy,
            entityDao = database.knowledgeEntityGraphDao(),
            eventDao = database.knowledgeEventGraphDao(),
            dependencyDao = database.knowledgeDependencyDao(),
            entityAttributeDao = database.entityAttributeDao(),
            searchIndexer = KnowledgeSearchIndexer(context),
            correction = KnowledgeCorrectionService(
                database,
                database.knowledgeEntityGraphDao(),
                database.knowledgeEventGraphDao(),
                database.knowledgeDependencyDao(),
                database.knowledgeBuildStateDao(),
            ),
        )
        return KnowledgeV2IngestionService(
            writer = writer,
            stateDao = database.knowledgeBuildStateDao(),
            dependencyDao = database.knowledgeDependencyDao(),
            searchIndexer = KnowledgeSearchIndexer(context),
            eventDao = database.knowledgeEventGraphDao(),
            localPassDao = database.knowledgeLocalPassDao(),
            attemptRecorder = KnowledgeExtractionAttemptRecorder(
                database.knowledgeExtractionAttemptDao(),
            ),
        )
    }

    private class PipelineGenerator : TextGenerator {
        override val label = "pipeline-fake"
        override val cacheTag = "pipeline-fake"
        override val knowledgeBatchSize = 1
        override val knowledgeConcurrency = 1
        override val knowledgeOutputTokensPerChapter = 3_000
        override val outputTokenLimit = 8_000
        override val inputCharLimit = 12_000

        override suspend fun complete(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Result<String> {
            val system = messages.firstOrNull()?.content.orEmpty()
            val user = messages.lastOrNull()?.content.orEmpty()
            if (system.contains("你只判断给定章节是否采用第一人称叙事")) {
                return Result.success(
                    """<NARRATOR name="林风" evidence="林风走进山门"/>""",
                )
            }
            val source = Regex("""(?is)<SOURCE[^>]*>(.*?)</SOURCE>""")
                .find(user)
                ?.groupValues
                ?.get(1)
                ?.trim()
                ?: return Result.failure(IllegalStateException("missing source"))
            val evidence = source.split('。')
                .map(String::trim)
                .filter { it.length >= 6 }
                .maxByOrNull(String::length)
                ?: source.take(20)
            val participants = when {
                source.contains("苏晴") -> "苏晴|林风"
                else -> "林风"
            }
            return Result.success(
                """
                <CH id="1">
                  <SUMMARY>${source.take(60)}</SUMMARY>
                  <EVENT evidence="$evidence" participants="$participants" event_type="state_change">
                    ${evidence}
                  </EVENT>
                  <CHAR name="林风" aliases="我"/>
                  ${if (source.contains("苏晴")) """<CHAR name="苏晴"/>""" else ""}
                </CH>
                """.trimIndent(),
            )
        }

        override fun stream(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<com.booknext.app.ai.AiChunk> = flow {
            emit(com.booknext.app.ai.AiChunk.Failed("complete-only fake", partial = false))
        }
    }

    private companion object {
        const val BOOK = "pipeline-book"
    }
}
