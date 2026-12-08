package com.booknext.app.data.repository

import androidx.room.withTransaction
import com.booknext.app.ai.ChapterIdentityPlanner
import com.booknext.app.data.local.db.AppDatabase
import com.booknext.app.data.local.db.CanonicalEntityEntity
import com.booknext.app.data.local.db.ChapterEntityMentionEntity
import com.booknext.app.data.local.db.EntityAliasEntity
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeConfidence
import com.booknext.app.data.local.db.KnowledgeEntityGraphDao
import com.booknext.app.data.local.db.KnowledgeEventGraphDao
import com.booknext.app.data.local.db.KnowledgeDependencyDao
import com.booknext.app.data.local.db.KnowledgeDependencyEntity
import com.booknext.app.data.local.db.KnowledgeRunEventEntity
import com.booknext.app.data.local.db.KnowledgeType
import javax.inject.Inject
import javax.inject.Singleton
import java.util.UUID

/** 用户对实体合并/拆分和错误事实的纠正入口。所有操作保留可逆的原文提及，不重跑 LLM。 */
@Singleton
class KnowledgeCorrectionService @Inject constructor(
    private val database: AppDatabase,
    private val entityDao: KnowledgeEntityGraphDao,
    private val eventDao: KnowledgeEventGraphDao,
    private val dependencyDao: KnowledgeDependencyDao,
    private val stateDao: KnowledgeBuildStateDao,
) {
    /** 自动合并同类型、同归一名称的 legacy/V2 实体；只做精确匹配，不做模糊猜测。 */
    suspend fun reconcileLegacyEntities(bookId: String): Int {
        val entities = entityDao.allEntities(bookId)
        val groups = entities.groupBy {
            it.entityType + ":" + ChapterIdentityPlanner.normalizeForIdentity(it.canonicalName)
        }
        var merged = 0
        for (group in groups.values) {
            val target = group.firstOrNull { !it.entityId.startsWith("legacy_") } ?: continue
            group.filter { it.entityId.startsWith("legacy_") && it.entityId != target.entityId }
                .forEach { legacy ->
                    mergeEntities(bookId, legacy.entityId, target.entityId)
                    merged++
                }
        }
        return merged
    }

    suspend fun mergeEntities(bookId: String, sourceEntityId: String, targetEntityId: String) {
        require(sourceEntityId != targetEntityId) { "不能把实体合并到自身" }
        database.withTransaction {
            val sourceMentions = entityDao.mentionsForEntity(bookId, sourceEntityId)
            entityDao.moveAliases(bookId, sourceEntityId, targetEntityId)
            entityDao.moveMentions(bookId, sourceEntityId, targetEntityId)
            eventDao.moveFactSubjects(bookId, sourceEntityId, targetEntityId)
            eventDao.moveFactObjects(bookId, sourceEntityId, targetEntityId)
            eventDao.moveEventParticipants(bookId, sourceEntityId, targetEntityId)
            eventDao.dedupeParticipants()
            entityDao.deleteEntity(bookId, sourceEntityId)
            refreshEntityRange(bookId, targetEntityId)
            dependencyDao.insertDependencies(
                listOf(
                    KnowledgeDependencyEntity(
                        bookId = bookId,
                        parentType = "ENTITY",
                        parentId = sourceEntityId,
                        childType = "ENTITY",
                        childId = targetEntityId,
                    ),
                ),
            )
            markChaptersStale(bookId, sourceMentions.map { it.chapterIndex })
            audit(bookId, "correction_merged", "合并人物/实体：$sourceEntityId → $targetEntityId")
        }
    }

    suspend fun renameEntity(bookId: String, entityId: String, name: String) {
        if (name.isBlank()) return
        val clean = name.trim()
        database.withTransaction {
            val now = System.currentTimeMillis()
            entityDao.renameEntity(bookId, entityId, clean, now)
            val entity = entityDao.allEntities(bookId).firstOrNull { it.entityId == entityId } ?: return@withTransaction
            entityDao.upsertAlias(
                EntityAliasEntity(
                    bookId = bookId,
                    entityId = entityId,
                    aliasText = clean,
                    normalizedAlias = ChapterIdentityPlanner.normalizeForIdentity(clean),
                    firstSeenChapterIndex = entity.firstSeenChapterIndex,
                    confidence = KnowledgeConfidence.HIGH.name,
                ),
            )
            audit(bookId, "correction_renamed", "实体改名：${entity.canonicalName} → $clean")
        }
    }

    suspend fun splitEntity(
        bookId: String,
        sourceEntityId: String,
        aliasText: String,
        newName: String,
    ) {
        val normalizedAlias = ChapterIdentityPlanner.normalizeForIdentity(aliasText)
        val cleanName = newName.trim().ifBlank { aliasText.trim() }
        if (normalizedAlias.isBlank() || cleanName.isBlank()) return
        database.withTransaction {
            val alias = entityDao.aliasForEntity(bookId, sourceEntityId, normalizedAlias)
                ?: throw IllegalArgumentException("这个别名不属于当前实体")
            val splitMentions = entityDao.mentionsForAlias(bookId, normalizedAlias)
            if (splitMentions.isEmpty()) throw IllegalArgumentException("这个别名没有可拆分的章节记录")
            val source = entityDao.allEntities(bookId).firstOrNull { it.entityId == sourceEntityId }
                ?: throw IllegalArgumentException("源实体不存在")
            val first = splitMentions.minOf { it.chapterIndex }
            val last = splitMentions.maxOf { it.chapterIndex }
            val newId = "manual_" + UUID.randomUUID().toString().replace("-", "").take(24)
            entityDao.upsertEntity(
                CanonicalEntityEntity(
                    entityId = newId,
                    bookId = bookId,
                    entityType = source.entityType,
                    canonicalName = cleanName,
                    firstSeenChapterIndex = first,
                    lastSeenChapterIndex = last,
                    firstSeenStableChapterId = splitMentions.minBy { it.chapterIndex }.stableChapterId,
                ),
            )
            entityDao.moveAliasById(alias.id, newId)
            entityDao.moveMentionsForAlias(bookId, sourceEntityId, newId, normalizedAlias)
            val evidenceIds = splitMentions.mapNotNull { it.evidenceId }.distinct()
            if (evidenceIds.isNotEmpty()) {
                eventDao.moveFactSubjectsForEvidence(bookId, sourceEntityId, newId, evidenceIds)
                eventDao.moveFactObjectsForEvidence(bookId, sourceEntityId, newId, evidenceIds)
                eventDao.moveEventParticipantsForEvidence(bookId, sourceEntityId, newId, evidenceIds)
                eventDao.dedupeParticipants()
            }
            refreshEntityRange(bookId, sourceEntityId)
            refreshEntityRange(bookId, newId)
            dependencyDao.insertDependencies(
                listOf(
                    KnowledgeDependencyEntity(
                        bookId = bookId,
                        parentType = "ENTITY",
                        parentId = sourceEntityId,
                        childType = "ENTITY",
                        childId = newId,
                    ),
                ),
            )
            markChaptersStale(bookId, splitMentions.map { it.chapterIndex })
            audit(bookId, "correction_split", "从 ${source.canonicalName} 拆出 $cleanName")
        }
    }

    suspend fun rejectSuspectedLink(bookId: String, linkId: Long) {
        entityDao.updateSuspectedLinkStatus(bookId, linkId, "rejected", System.currentTimeMillis())
        audit(bookId, "correction_rejected_link", "拒绝一条疑似同一人关联")
    }

    suspend fun markIssueWrong(bookId: String, kind: String, id: String) {
        database.withTransaction {
            val now = System.currentTimeMillis()
            val chapters = when (kind) {
                "fact" -> {
                    val fact = eventDao.fact(bookId, id) ?: return@withTransaction
                    eventDao.setFactKnowledgeType(bookId, id, KnowledgeType.CONTRADICTED.name, now)
                    listOf(fact.chapterIndex)
                }
                "event" -> {
                    val sources = eventDao.sourcesFor(listOf(id))
                    eventDao.setEventKnowledgeType(bookId, id, KnowledgeType.CONTRADICTED.name, now)
                    sources.map { it.chapterIndex }
                }
                else -> emptyList()
            }
            markChaptersStale(bookId, chapters)
            audit(bookId, "correction_marked_wrong", "标错 $kind：$id")
        }
    }

    private suspend fun refreshEntityRange(bookId: String, entityId: String) {
        val mentions = entityDao.mentionsForEntity(bookId, entityId)
        if (mentions.isEmpty()) return
        val first = mentions.minBy { it.chapterIndex }
        entityDao.updateEntityRange(
            bookId = bookId,
            entityId = entityId,
            first = first.chapterIndex,
            last = mentions.maxOf { it.chapterIndex },
            firstStable = first.stableChapterId,
            now = System.currentTimeMillis(),
        )
    }

    private suspend fun markChaptersStale(bookId: String, chapters: List<Int>) {
        val now = System.currentTimeMillis()
        chapters.distinct().forEach { dependencyDao.markBlocksStaleCovering(bookId, it, now) }
    }

    private suspend fun audit(bookId: String, type: String, message: String) {
        stateDao.insertEvent(
            KnowledgeRunEventEntity(
                bookId = bookId,
                eventType = type,
                message = message,
            ),
        )
    }
}
