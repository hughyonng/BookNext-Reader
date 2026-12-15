package com.booknext.app.data.repository

import com.booknext.app.ai.ChapterExtractor
import com.booknext.app.ai.ChapterIdentityPlanner
import com.booknext.app.data.local.db.CanonicalEntityEntity
import com.booknext.app.data.local.db.ChapterEntityMentionEntity
import com.booknext.app.data.local.db.EntityAliasEntity
import com.booknext.app.data.local.db.EntityMentionStatus
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeConfidence
import com.booknext.app.data.local.db.KnowledgeEntityGraphDao
import com.booknext.app.data.local.db.KnowledgeEntityType
import com.booknext.app.data.local.db.KnowledgeEventGraphDao
import com.booknext.app.data.local.db.KnowledgeFactEntity
import com.booknext.app.data.local.db.KnowledgeRunEventEntity
import com.booknext.app.data.local.db.KnowledgeRunEventType
import com.booknext.app.data.local.db.KnowledgeType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 将旧 v13 知识库回填为 legacy 粗覆盖。旧数据没有证据锚点，也没有可验证的跨章事件，
 * 因此只用于概略检索，绝不冒充新版可溯源知识。
 */
@Singleton
class LegacyKnowledgeBackfillService @Inject constructor(
    private val legacy: ChapterKnowledgeRepository,
    private val stateDao: KnowledgeBuildStateDao,
    private val entityDao: KnowledgeEntityGraphDao,
    private val eventDao: KnowledgeEventGraphDao,
) {
    suspend fun ensure(bookId: String) {
        if (bookId.isBlank()) return

        val identities = stateDao.identitiesFor(bookId).associateBy { it.chapterIndex }
        val v2Facts = eventDao.factsVisibleAt(bookId, Int.MAX_VALUE)
            .filter { it.knowledgeType != KnowledgeType.LEGACY_UNVERIFIED.name }
        val v2CoveredChapters = v2Facts.filter { it.factType == "SUMMARY" }
            .mapTo(mutableSetOf()) { it.chapterIndex }
        val v2PersonChapters = v2Facts.filter { it.factType == "PERSON" }
            .mapTo(mutableSetOf()) { it.chapterIndex }
        // 旧代码把“V2 中没有 CHAR 标签”误写成人物失败；这些章节已经由事件空集合确认，
        // 这里做幂等修正，避免后续诊断继续显示伪失败。
        legacy.statusesFor(bookId)
            .filter {
                it.chapterIndex in v2CoveredChapters &&
                    it.chapterIndex !in v2PersonChapters &&
                    it.summaryStatus == com.booknext.app.data.local.db.ChapterKnowledgeStatus.DONE &&
                    it.eventStatus == com.booknext.app.data.local.db.ChapterKnowledgeStatus.EMPTY_CONFIRMED &&
                    it.characterStatus == com.booknext.app.data.local.db.ChapterKnowledgeStatus.FAILED
            }
            .forEach { legacy.confirmEmptyCharacters(bookId, it.chapterIndex) }

        if (stateDao.eventCount(bookId, KnowledgeRunEventType.LEGACY_BACKFILLED) > 0) return
        val summaries = legacy.summariesFor(bookId)
            .filter { legacyChapterAllowed(it.chapterIndex, v2CoveredChapters) }
        val characters = legacy.rawCharactersFor(bookId)
            .filter { legacyChapterAllowed(it.chapterIndex, v2CoveredChapters) }
        val places = legacy.rawPlacesFor(bookId)
            .filter { legacyChapterAllowed(it.chapterIndex, v2CoveredChapters) }

        // 若上次回填中途被杀，重跑前清空 legacy 写入的提及，避免重复；事实和实体使用稳定 ID，可幂等 upsert。
        entityDao.clearLegacyMentions(bookId)
        entityDao.clearLegacyAliases(bookId)
        entityDao.clearLegacyEntities(bookId)
        eventDao.clearLegacyFacts(bookId)
        if (identities.isEmpty() || (summaries.isEmpty() && characters.isEmpty() && places.isEmpty())) return

        val facts = ArrayList<KnowledgeFactEntity>()
        val mentions = ArrayList<ChapterEntityMentionEntity>()
        val aliases = ArrayList<EntityAliasEntity>()
        val entities = ArrayList<CanonicalEntityEntity>()

        summaries.forEach { summary ->
            val identity = identities[summary.chapterIndex] ?: return@forEach
            facts += KnowledgeFactEntity(
                factId = legacyId("summary", bookId, identity.stableChapterId),
                bookId = bookId,
                stableChapterId = identity.stableChapterId,
                chapterIndex = summary.chapterIndex,
                factType = "LEGACY_SUMMARY",
                predicate = "summary",
                objectText = summary.summary,
                knowledgeType = KnowledgeType.LEGACY_UNVERIFIED.name,
                confidence = KnowledgeConfidence.LOW.name,
                promptVersion = ChapterExtractor.PROMPT_VERSION,
                schemaVersion = ChapterExtractor.SCHEMA_VERSION,
            )
        }

        val charactersByName = characters.groupBy { it.name.trim() }.filterKeys { it.isNotBlank() }
        charactersByName.forEach { (name, rows) ->
            val entityId = legacyId("person", bookId, name.lowercase())
            val first = rows.minOf { it.chapterIndex }
            val last = rows.maxOf { it.chapterIndex }
            val firstStable = identities[first]?.stableChapterId.orEmpty()
            entities += CanonicalEntityEntity(
                entityId = entityId,
                bookId = bookId,
                entityType = KnowledgeEntityType.PERSON.name,
                canonicalName = name,
                firstSeenChapterIndex = first,
                lastSeenChapterIndex = last,
                firstSeenStableChapterId = firstStable,
            )
            aliases += EntityAliasEntity(
                bookId = bookId,
                entityId = entityId,
                aliasText = name,
                normalizedAlias = normalizeAlias(name),
                firstSeenChapterIndex = first,
                confidence = KnowledgeConfidence.LOW.name,
            )
            rows.forEach { row ->
                val identity = identities[row.chapterIndex] ?: return@forEach
                mentions += ChapterEntityMentionEntity(
                    bookId = bookId,
                    stableChapterId = identity.stableChapterId,
                    chapterIndex = row.chapterIndex,
                    entityId = entityId,
                    rawNameInChapter = name,
                    normalizedAlias = normalizeAlias(name),
                    roleInChapter = row.note,
                    status = EntityMentionStatus.RESOLVED.name,
                    confidence = KnowledgeConfidence.LOW.name,
                )
                facts += KnowledgeFactEntity(
                    factId = legacyId("person-fact", bookId, identity.stableChapterId, entityId),
                    bookId = bookId,
                    stableChapterId = identity.stableChapterId,
                    chapterIndex = row.chapterIndex,
                    factType = "LEGACY_CHARACTER",
                    subjectEntityId = entityId,
                    predicate = "mentioned",
                    objectText = row.note,
                    knowledgeType = KnowledgeType.LEGACY_UNVERIFIED.name,
                    confidence = KnowledgeConfidence.LOW.name,
                    promptVersion = ChapterExtractor.PROMPT_VERSION,
                    schemaVersion = ChapterExtractor.SCHEMA_VERSION,
                )
            }
        }

        places.groupBy { it.name.trim() }.filterKeys { it.isNotBlank() }.forEach { (name, rows) ->
            val entityId = legacyId("place", bookId, name.lowercase())
            val first = rows.minOf { it.chapterIndex }
            val last = rows.maxOf { it.chapterIndex }
            entities += CanonicalEntityEntity(
                entityId = entityId,
                bookId = bookId,
                entityType = KnowledgeEntityType.PLACE.name,
                canonicalName = name,
                firstSeenChapterIndex = first,
                lastSeenChapterIndex = last,
                firstSeenStableChapterId = identities[first]?.stableChapterId.orEmpty(),
            )
            aliases += EntityAliasEntity(
                bookId = bookId,
                entityId = entityId,
                aliasText = name,
                normalizedAlias = normalizeAlias(name),
                firstSeenChapterIndex = first,
                confidence = KnowledgeConfidence.LOW.name,
            )
            rows.forEach { row ->
                val identity = identities[row.chapterIndex] ?: return@forEach
                mentions += ChapterEntityMentionEntity(
                    bookId = bookId,
                    stableChapterId = identity.stableChapterId,
                    chapterIndex = row.chapterIndex,
                    entityId = entityId,
                    rawNameInChapter = name,
                    normalizedAlias = normalizeAlias(name),
                    status = EntityMentionStatus.RESOLVED.name,
                    confidence = KnowledgeConfidence.LOW.name,
                )
            }
        }

        entityDao.upsertEntities(entities.distinctBy { it.entityId })
        aliases.forEach { entityDao.upsertAlias(it) }
        mentions.forEach { entityDao.insertMention(it) }
        eventDao.upsertFacts(facts.distinctBy { it.factId })
        stateDao.insertEvent(
            KnowledgeRunEventEntity(
                bookId = bookId,
                eventType = KnowledgeRunEventType.LEGACY_BACKFILLED,
                message = "旧摘要 ${summaries.size}、人物提及 ${characters.size}、地点提及 ${places.size}",
            ),
        )
    }

    private fun legacyId(vararg parts: String): String =
        "legacy_" + ChapterIdentityPlanner.sha256(parts.joinToString("\u0000")).take(24)

    private fun normalizeAlias(name: String): String =
        ChapterIdentityPlanner.normalizeForIdentity(name)
}

/** 旧版回填只能补 V2 尚未覆盖的章节，避免在暂停恢复时把 V2 镜像重新导入。 */
internal fun legacyChapterAllowed(chapterIndex: Int, v2CoveredChapters: Set<Int>): Boolean =
    chapterIndex !in v2CoveredChapters
