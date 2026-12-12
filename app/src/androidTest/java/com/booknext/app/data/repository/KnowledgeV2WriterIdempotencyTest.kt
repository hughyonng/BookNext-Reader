package com.booknext.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.booknext.app.ai.KnowledgeChapterDraft
import com.booknext.app.ai.ChapterIdentityPlanner
import com.booknext.app.ai.KnowledgeChunkDraft
import com.booknext.app.ai.KnowledgeEvidenceCandidate
import com.booknext.app.ai.KnowledgeNamedDraft
import com.booknext.app.ai.KnowledgeNarratorIdentity
import com.booknext.app.data.local.db.AppDatabase
import com.booknext.app.data.local.db.ChapterIdentityEntity
import com.booknext.app.data.local.db.EventSourceEntity
import com.booknext.app.data.local.db.EntityAttributeKey
import com.booknext.app.data.local.db.EntityMentionStatus
import com.booknext.app.data.local.db.EntityQualityStatus
import com.booknext.app.data.local.db.KnowledgeEventEntity
import com.booknext.app.data.local.db.KnowledgeEvidenceEntity
import com.booknext.app.data.local.db.KnowledgeEvidenceOffsetBasis
import com.booknext.app.data.local.db.KnowledgeEvidenceOffsetSource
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
        assertTrue(events.all { it.eventType == "ACTION" })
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
    fun bookNarratorAliasMapsFirstPersonEventParticipant() = runBlocking {
        val writer = writer()
        val identity = identity(0, "chapter-0")
        database.knowledgeBuildStateDao().upsertIdentities(listOf(identity))
        val draft = KnowledgeChunkDraft(
            blockSummary = "林风进入山门。",
            chapters = listOf(
                KnowledgeChapterDraft(
                    chapterIndex = 0,
                    summary = "我看见林风进入山门。",
                    summaryEvidence = "",
                    events = listOf(
                        KnowledgeEvidenceCandidate(
                            quote = "我看见林风进入山门",
                            text = "我看见林风进入山门",
                            participants = listOf("我"),
                        ),
                    ),
                    characters = emptyList(),
                    places = emptyList(),
                    factions = emptyList(),
                    items = emptyList(),
                ),
            ),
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
                narrator = KnowledgeNarratorIdentity(
                    name = "林风",
                    chapterIndex = 0,
                    evidence = "林风进入山门",
                ),
            ).ok,
        )

        val narratorEntity = database.knowledgeEntityGraphDao().entitiesVisibleAt(BOOK, 0)
            .single { it.entityType == "PERSON" && it.canonicalName == "林风" }
        assertTrue(
            database.knowledgeEntityGraphDao().aliasesForEntity(BOOK, narratorEntity.entityId)
                .any { it.aliasText == "我" },
        )
        val event = database.knowledgeEventGraphDao().eventsVisibleAt(BOOK, 0).single()
        val participants = database.knowledgeEventGraphDao().participantsFor(listOf(event.eventId))
        assertEquals(listOf(narratorEntity.entityId), participants.map { it.entityId })
    }

    @Test
    fun persistsValidatedEvidenceOffsetAndUsesUniqueQuoteFallback() = runBlocking {
        val writer = writer()
        val identity = identity(0, "chapter-0")
        val source = "林风拜入青云宗。张师兄带林风熟悉宗门。"
        database.knowledgeBuildStateDao().upsertIdentities(listOf(identity))
        val quote = "林风拜入青云宗"
        val draft = KnowledgeChunkDraft(
            blockSummary = null,
            chapters = listOf(
                KnowledgeChapterDraft(
                    chapterIndex = 0,
                    summary = "林风拜入宗门。",
                    summaryEvidence = quote,
                    events = listOf(
                        KnowledgeEvidenceCandidate(
                            quote = quote,
                            text = "林风拜入青云宗",
                            participants = listOf("林风"),
                            charStart = 0L,
                            charEnd = quote.length.toLong(),
                        ),
                    ),
                    characters = emptyList(),
                    places = emptyList(),
                    factions = emptyList(),
                    items = emptyList(),
                ),
            ),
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
                chapterSources = mapOf(0 to source),
            ).ok,
        )

        val evidence = database.knowledgeEntityGraphDao().evidenceVisibleAt(BOOK, 0)
            .filter { it.quoteText == quote }
        assertEquals(2, evidence.size)
        val persisted = evidence.single {
            it.offsetSource == KnowledgeEvidenceOffsetSource.PERSISTED
        }
        assertEquals(0L, persisted.charStart)
        assertEquals(quote.length.toLong(), persisted.charEnd)
        assertEquals(
            source.substring(persisted.charStart.toInt(), persisted.charEnd.toInt()),
            persisted.quoteText,
        )
        assertEquals(KnowledgeEvidenceOffsetBasis.RAW_CHAPTER, persisted.offsetBasis)
        assertEquals(ChapterIdentityPlanner.sha256(source), persisted.sourceContentHash)

        assertTrue(
            evidence.any {
                it.offsetSource == KnowledgeEvidenceOffsetSource.QUOTE_LOOKUP_UNIQUE &&
                    it.charStart == 0L &&
                    it.charEnd == quote.length.toLong()
            },
        )
    }

    @Test
    fun crossChapterAliasUpgradesShortCanonicalNameToFullName() = runBlocking {
        val writer = writer()
        val firstIdentity = identity(0, "chapter-0")
        val secondIdentity = identity(1, "chapter-1")
        database.knowledgeBuildStateDao().upsertIdentities(listOf(firstIdentity, secondIdentity))

        fun draft(index: Int, character: KnowledgeNamedDraft) = KnowledgeChunkDraft(
            blockSummary = null,
            chapters = listOf(
                KnowledgeChapterDraft(
                    chapterIndex = index,
                    summary = "章节摘要。",
                    summaryEvidence = "",
                    events = emptyList(),
                    characters = listOf(character),
                    places = emptyList(),
                    factions = emptyList(),
                    items = emptyList(),
                    eventsConfirmedEmpty = true,
                ),
            ),
        )
        assertTrue(
            writer.writeBlock(
                bookId = BOOK,
                model = "fake",
                identities = mapOf(0 to firstIdentity),
                draft = draft(0, KnowledgeNamedDraft("小阳", "", "小阳")),
                blockIndex = 0,
                blockStart = 0,
                blockEnd = 0,
                blockSummary = null,
            ).ok,
        )
        assertTrue(
            writer.writeBlock(
                bookId = BOOK,
                model = "fake",
                identities = mapOf(1 to secondIdentity),
                draft = draft(
                    1,
                    KnowledgeNamedDraft("洛小阳", "", "洛小阳", aliases = listOf("小阳")),
                ),
                blockIndex = 1,
                blockStart = 1,
                blockEnd = 1,
                blockSummary = null,
            ).ok,
        )

        val person = database.knowledgeEntityGraphDao().entitiesVisibleAt(BOOK, 1)
            .single { it.entityType == "PERSON" }
        assertEquals("洛小阳", person.canonicalName)
        assertTrue(
            database.knowledgeEntityGraphDao().aliasesForEntity(BOOK, person.entityId)
                .any { it.aliasText == "小阳" },
        )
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

    @Test
    fun itemQualityIsPersistedWithoutExposingFilteredEntity() = runBlocking {
        val writer = writer()
        val identity = identity(0, "chapter-0")
        database.knowledgeBuildStateDao().upsertIdentities(listOf(identity))
        val draft = KnowledgeChunkDraft(
            blockSummary = null,
            chapters = listOf(
                chapterDraft(0).copy(
                    items = listOf(
                        KnowledgeNamedDraft("布包", "普通包裹", "布包"),
                        KnowledgeNamedDraft("密信", "重要来信", "密信"),
                    ),
                ),
            ),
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
        assertEquals(
            1,
            database.entityAttributeDao().countByValue(
                BOOK,
                EntityAttributeKey.QUALITY_STATUS,
                EntityQualityStatus.FILTERED_QUALITY,
            ),
        )
        val filteredStatus = database.entityAttributeDao().forBookKeyValue(
            BOOK,
            EntityAttributeKey.QUALITY_STATUS,
            EntityQualityStatus.FILTERED_QUALITY,
        ).single()
        val filteredAttributes = database.entityAttributeDao()
            .forEntity(BOOK, filteredStatus.entityId)
            .associate { it.key to it.value }
        assertEquals("布包", filteredAttributes[EntityAttributeKey.ITEM_NAME])
        assertEquals("OTHER", filteredAttributes[EntityAttributeKey.ITEM_CLASS])
        assertEquals("0", filteredAttributes[EntityAttributeKey.SOURCE_CHAPTER])
        assertTrue(filteredAttributes.getValue(EntityAttributeKey.QUALITY_REASON).contains("普通生活物品"))
        val filteredMention = database.knowledgeEntityGraphDao()
            .mentionsForEntity(BOOK, filteredStatus.entityId)
            .single()
        assertEquals(EntityMentionStatus.FILTERED_QUALITY.name, filteredMention.status)
        assertEquals("布包", filteredMention.rawNameInChapter)
        val visibleItems = database.knowledgeEntityGraphDao().entitiesVisibleAt(BOOK, 0)
            .filter { it.entityType == "ITEM" }
        assertEquals(listOf("密信"), visibleItems.map { it.canonicalName })
        val attributes = database.entityAttributeDao().forEntity(BOOK, visibleItems.single().entityId)
            .associate { it.key to it.value }
        assertEquals(EntityQualityStatus.ACCEPTED, attributes[EntityAttributeKey.QUALITY_STATUS])
        assertEquals("DOCUMENT", attributes[EntityAttributeKey.ITEM_CLASS])
    }

    @Test
    fun itemBoundByEventUpgradesSameGenericItemAcrossChapters() = runBlocking {
        val writer = writer()
        val identities = listOf(
            identity(0, "chapter-0"),
            identity(1, "chapter-1"),
        ).associateBy { it.chapterIndex }
        database.knowledgeBuildStateDao().upsertIdentities(identities.values.toList())
        val generic = KnowledgeNamedDraft("布包", "普通包裹", "布包")
        val boundEvent = KnowledgeEvidenceCandidate(
            quote = "林风把布包交给许茂",
            participants = listOf("林风"),
        )
        val draft = KnowledgeChunkDraft(
            blockSummary = null,
            chapters = listOf(
                chapterDraft(0).copy(
                    events = emptyList(),
                    items = listOf(generic),
                ),
                chapterDraft(1).copy(
                    events = listOf(boundEvent),
                    items = listOf(generic),
                ),
            ),
        )
        assertTrue(
            writer.writeBlock(
                bookId = BOOK,
                model = "fake",
                identities = identities,
                draft = draft,
                blockIndex = 0,
                blockStart = 0,
                blockEnd = 1,
                blockSummary = null,
            ).ok,
        )

        assertEquals(
            0,
            database.entityAttributeDao().countByValue(
                BOOK,
                EntityAttributeKey.QUALITY_STATUS,
                EntityQualityStatus.FILTERED_QUALITY,
            ),
        )
        val item = database.knowledgeEntityGraphDao().entitiesVisibleAt(BOOK, 1)
            .single { it.entityType == "ITEM" && it.canonicalName == "布包" }
        val attributes = database.entityAttributeDao().forEntity(BOOK, item.entityId)
            .associate { it.key to it.value }
        assertEquals(EntityQualityStatus.ACCEPTED, attributes[EntityAttributeKey.QUALITY_STATUS])
        assertEquals("NORMAL", attributes[EntityAttributeKey.IMPORTANCE])
        assertEquals("1", attributes[EntityAttributeKey.SOURCE_CHAPTER])
    }

    @Test
    fun laterGenericOccurrenceDoesNotDowngradePreviouslyAcceptedItem() = runBlocking {
        val writer = writer()
        val identities = listOf(
            identity(0, "chapter-0"),
            identity(1, "chapter-1"),
        ).associateBy { it.chapterIndex }
        database.knowledgeBuildStateDao().upsertIdentities(identities.values.toList())
        val generic = KnowledgeNamedDraft("布包", "普通包裹", "布包")
        val acceptedDraft = KnowledgeChunkDraft(
            blockSummary = null,
            chapters = listOf(
                chapterDraft(0).copy(
                    events = listOf(
                        KnowledgeEvidenceCandidate(
                            quote = "林风把布包交给许茂",
                            participants = listOf("林风"),
                        ),
                    ),
                    items = listOf(generic),
                ),
            ),
        )
        assertTrue(
            writer.writeBlock(
                bookId = BOOK,
                model = "fake",
                identities = identities,
                draft = acceptedDraft,
                blockIndex = 0,
                blockStart = 0,
                blockEnd = 0,
                blockSummary = null,
            ).ok,
        )
        val filteredDraft = KnowledgeChunkDraft(
            blockSummary = null,
            chapters = listOf(
                chapterDraft(1).copy(
                    events = emptyList(),
                    items = listOf(generic),
                ),
            ),
        )
        assertTrue(
            writer.writeBlock(
                bookId = BOOK,
                model = "fake",
                identities = identities,
                draft = filteredDraft,
                blockIndex = 1,
                blockStart = 1,
                blockEnd = 1,
                blockSummary = null,
            ).ok,
        )

        assertEquals(
            0,
            database.entityAttributeDao().countByValue(
                BOOK,
                EntityAttributeKey.QUALITY_STATUS,
                EntityQualityStatus.FILTERED_QUALITY,
            ),
        )
        val item = database.knowledgeEntityGraphDao().entitiesVisibleAt(BOOK, 1)
            .single { it.entityType == "ITEM" && it.canonicalName == "布包" }
        val attributes = database.entityAttributeDao().forEntity(BOOK, item.entityId)
            .associate { it.key to it.value }
        assertEquals(EntityQualityStatus.ACCEPTED, attributes[EntityAttributeKey.QUALITY_STATUS])
        assertEquals("NORMAL", attributes[EntityAttributeKey.IMPORTANCE])
    }

    @Test
    fun aliasesAndChapterRoleRemainAuditableAfterWrite() = runBlocking {
        val writer = writer()
        val identity = identity(0, "chapter-0")
        database.knowledgeBuildStateDao().upsertIdentities(listOf(identity))
        val draft = KnowledgeChunkDraft(
            blockSummary = null,
            chapters = listOf(
                chapterDraft(0).copy(
                    characters = listOf(
                        KnowledgeNamedDraft(
                            name = "韩立",
                            note = "外门弟子",
                            evidence = "韩立拜入青云宗",
                            aliases = listOf("韩师弟", "立哥"),
                        ),
                    ),
                ),
            ),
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

        val person = database.knowledgeEntityGraphDao().entitiesVisibleAt(BOOK, 0)
            .single { it.entityType == "PERSON" && it.canonicalName == "韩立" }
        val aliases = database.knowledgeEntityGraphDao().aliasesForEntity(BOOK, person.entityId)
            .map { it.aliasText }
        assertEquals(setOf("韩立", "韩师弟", "立哥"), aliases.toSet())
        val mention = database.knowledgeEntityGraphDao().mentionsForEntity(BOOK, person.entityId)
            .single()
        assertEquals("外门弟子", mention.roleInChapter)
        val roleFact = database.knowledgeEventGraphDao().factsVisibleAt(BOOK, 0)
            .single { it.factType == "PERSON" && it.subjectEntityId == person.entityId }
        assertEquals("mentioned", roleFact.predicate)
        assertEquals("外门弟子", roleFact.objectText)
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
