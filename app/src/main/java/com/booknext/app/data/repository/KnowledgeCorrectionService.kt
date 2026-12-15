package com.booknext.app.data.repository

import androidx.room.withTransaction
import com.booknext.app.ai.ChapterIdentityPlanner
import com.booknext.app.data.local.db.AppDatabase
import com.booknext.app.data.local.db.CanonicalEntityEntity
import com.booknext.app.data.local.db.ChapterEntityMentionEntity
import com.booknext.app.data.local.db.EntityAliasEntity
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeEntityGraphDao
import com.booknext.app.data.local.db.KnowledgeEventGraphDao
import com.booknext.app.data.local.db.KnowledgeDependencyDao
import com.booknext.app.data.local.db.KnowledgeDependencyEntity
import com.booknext.app.data.local.db.KnowledgeAliasResolutionEntity
import com.booknext.app.data.local.db.KnowledgeAliasResolutionValues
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
    private val indexer: KnowledgeSearchIndexer? = null,
) {
    /** 自动合并同类型、同归一名称的 legacy/V2 实体；只做精确匹配，不做模糊猜测。 */
    suspend fun reconcileLegacyEntities(bookId: String): Int {
        val entities = entityDao.allEntities(bookId)
        val groups = entities.groupBy {
            it.entityType + ":" + ChapterIdentityPlanner.normalizeForIdentity(it.canonicalName)
        }
        var merged = 0
        for (group in groups.values) {
            val target = group.singleOrNull { !it.entityId.startsWith("legacy_") } ?: continue
            group.filter { it.entityId.startsWith("legacy_") && it.entityId != target.entityId }
                .forEach { legacy ->
                    mergeEntities(bookId, legacy.entityId, target.entityId)
                    merged++
                }
        }
        return merged
    }

    suspend fun mergeEntities(
        bookId: String,
        sourceEntityId: String,
        targetEntityId: String,
        allowTypeChange: Boolean = false,
    ) {
        require(sourceEntityId != targetEntityId) { "不能把实体合并到自身" }
        edit(bookId) {
            val people = entityDao.allEntities(bookId).associateBy { it.entityId }
            require(
                allowTypeChange ||
                    people.getValue(sourceEntityId).entityType == people.getValue(targetEntityId).entityType,
            ) {
                "只允许合并同书同类实体"
            }
            val db = database.openHelper.writableDatabase
            val args = arrayOf(sourceEntityId, targetEntityId, bookId)
            val combined = mutableListOf<Pair<Long, String>>()
            db.query("""SELECT t.id,t.role,s.role FROM event_participants t JOIN event_participants s ON t.eventId=s.eventId
                JOIN knowledge_events e ON t.eventId=e.eventId WHERE s.entityId=? AND t.entityId=? AND e.bookId=?""",
                args).use { rows ->
                while (rows.moveToNext()) {
                    val roles = (rows.getString(1) + "|" + rows.getString(2)).split('|').filter { it.isNotBlank() }.distinct()
                    combined += rows.getLong(0) to roles.joinToString("|")
                }
            }
            for ((id, roles) in combined) db.execSQL("UPDATE event_participants SET role=? WHERE id=?", arrayOf<Any>(roles, id))
            db.execSQL("DELETE FROM event_participants WHERE entityId=? AND eventId IN " +
                "(SELECT p.eventId FROM event_participants p JOIN knowledge_events e ON p.eventId=e.eventId " +
                "WHERE p.entityId=? AND e.bookId=?)", args)
            db.execSQL("UPDATE OR IGNORE entity_attributes SET entityId=? WHERE entityId=? AND bookId=?",
                arrayOf(targetEntityId, sourceEntityId, bookId))
            db.execSQL("DELETE FROM entity_attributes WHERE entityId=? AND bookId=?", arrayOf(sourceEntityId, bookId))
            for (field in listOf("candidateEntityId", "suggestedCanonicalEntityId")) {
                db.execSQL("UPDATE entity_suspected_links SET $field=? WHERE bookId=? AND $field=?",
                    arrayOf(targetEntityId, bookId, sourceEntityId))
            }
            val sourceMentions = entityDao.mentionsForEntity(bookId, sourceEntityId)
            db.execSQL("UPDATE entity_aliases SET confidence='MANUAL' WHERE bookId=? AND entityId=?",
                arrayOf(bookId, sourceEntityId))
            entityDao.moveAliases(bookId, sourceEntityId, targetEntityId)
            entityDao.moveMentions(bookId, sourceEntityId, targetEntityId)
            eventDao.moveFactSubjects(bookId, sourceEntityId, targetEntityId)
            eventDao.moveFactObjects(bookId, sourceEntityId, targetEntityId)
            eventDao.moveEventParticipants(bookId, sourceEntityId, targetEntityId)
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

    /** 明确把同书同名实体记录为“同名异义”，保留两者并禁止检索自动扩展该别名。 */
    suspend fun resolveAliasAsDistinct(
        bookId: String,
        normalizedAlias: String,
        reason: String,
    ) {
        if (normalizedAlias.isBlank()) return
        edit(bookId) {
            val ids = entityDao.allAliases(bookId)
                .filter { it.normalizedAlias == normalizedAlias && it.confidence == "HIGH" }
                .map { it.entityId }
                .distinct()
                .sorted()
            require(ids.size > 1) { "当前没有需要处理的高置信别名冲突" }
            val now = System.currentTimeMillis()
            val rows = buildList {
                for (left in ids.indices) {
                    for (right in left + 1 until ids.size) {
                        add(
                            KnowledgeAliasResolutionEntity(
                                bookId = bookId,
                                normalizedAlias = normalizedAlias,
                                firstEntityId = ids[left],
                                secondEntityId = ids[right],
                                resolution = KnowledgeAliasResolutionValues.CONFIRMED_DISTINCT,
                                reason = reason.ifBlank { "人工确认同名异义" },
                                resolver = KnowledgeAliasResolutionValues.MANUAL,
                                resolvedAt = now,
                            ),
                        )
                    }
                }
            }
            database.knowledgeAliasResolutionDao().upsertAll(rows)
            audit(bookId, "alias_confirmed_distinct", "已确认同名异义：$normalizedAlias")
        }
    }

    /** 人工确认跨类型实体实际上是同一对象时，显式执行合并。 */
    suspend fun mergeAliasConflict(bookId: String, sourceEntityId: String, targetEntityId: String) {
        mergeEntities(bookId, sourceEntityId, targetEntityId, allowTypeChange = true)
    }

    suspend fun renameEntity(bookId: String, entityId: String, name: String) {
        if (name.isBlank()) return
        val clean = name.trim()
        edit(bookId) {
            val now = System.currentTimeMillis()
            val before = entityDao.allEntities(bookId).first { it.entityId == entityId }
            entityDao.renameEntity(bookId, entityId, clean, now)
            markChaptersStale(bookId, entityDao.mentionsForEntity(bookId, entityId).map { it.chapterIndex })
            val entity = entityDao.allEntities(bookId).firstOrNull { it.entityId == entityId } ?: return@edit
            entityDao.upsertAlias(
                EntityAliasEntity(
                    bookId = bookId,
                    entityId = entityId,
                    aliasText = clean,
                    normalizedAlias = ChapterIdentityPlanner.normalizeForIdentity(clean),
                    firstSeenChapterIndex = entity.firstSeenChapterIndex,
                    confidence = "MANUAL",
                ),
            )
            audit(bookId, "correction_renamed", "实体改名：${before.canonicalName} → $clean")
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
        edit(bookId) {
            val alias = entityDao.aliasForEntity(bookId, sourceEntityId, normalizedAlias)
                ?: throw IllegalArgumentException("这个别名不属于当前实体")
            val splitMentions = entityDao.mentionsForAlias(bookId, normalizedAlias).filter { it.entityId == sourceEntityId }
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
                    firstSeenStableChapterId = splitMentions.minByOrNull { it.chapterIndex }!!.stableChapterId,
                ),
            )
            entityDao.moveAliasById(alias.id, newId)
            database.openHelper.writableDatabase.execSQL(
                "UPDATE entity_aliases SET confidence='MANUAL' WHERE bookId=? AND id=?", arrayOf<Any>(bookId, alias.id))
            entityDao.moveMentionsForAlias(bookId, sourceEntityId, newId, normalizedAlias)
            val evidenceIds = splitMentions.mapNotNull { it.evidenceId }.distinct()
            evidenceIds.chunked(400).forEach { batch ->
                eventDao.moveFactSubjectsForEvidence(bookId, sourceEntityId, newId, batch)
                eventDao.moveFactObjectsForEvidence(bookId, sourceEntityId, newId, batch)
            }
            val otherNames = entityDao.mentionsForEntity(bookId, sourceEntityId).map { it.rawNameInChapter }
                .filter { it.isNotBlank() && it != aliasText }.toSet()
            val byChapter = splitMentions.groupBy { it.stableChapterId }
            val evidence = entityDao.evidenceVisibleAt(bookId, last).associateBy { it.evidenceId }
            for ((stable, rows) in byChapter) {
                eventDao.eventIdsForChapter(bookId, stable).chunked(400).forEach { ids ->
                    val sources = eventDao.sourcesFor(ids).groupBy { it.eventId }
                    for (participant in eventDao.participantsFor(ids).filter { it.entityId == sourceEntityId }) {
                        val links = sources[participant.eventId].orEmpty()
                        val ev = links.singleOrNull()?.takeIf { it.bookId == bookId && it.stableChapterId == stable }
                            ?.let { evidence[it.evidenceId] }
                        val certain = ev != null && ev.stableChapterId == stable && ev.quoteText.contains(aliasText) &&
                            otherNames.none { ev.quoteText.contains(it) } && rows.any {
                                it.charEnd > it.charStart && it.charStart < ev.charEnd && it.charEnd > ev.charStart
                            }
                        if (certain) {
                            database.openHelper.writableDatabase.execSQL(
                                "UPDATE event_participants SET entityId=? WHERE id=? AND entityId=?",
                                arrayOf<Any>(newId, participant.id, sourceEntityId))
                        } else if (ev == null || ev.quoteText.contains(aliasText)) {
                            entityDao.insertSuspectedLink(com.booknext.app.data.local.db.EntitySuspectedLinkEntity(
                                bookId = bookId, aliasText = aliasText, normalizedAlias = normalizedAlias,
                                candidateEntityId = sourceEntityId, suggestedCanonicalEntityId = newId,
                                evidenceId = ev?.evidenceId ?: participant.evidenceId))
                        }
                    }
                }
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

    private suspend fun edit(bookId: String, action: suspend () -> Unit) {
        database.withTransaction {
            KnowledgeCorrectionJournal(database.openHelper.writableDatabase).record(bookId, action)
            database.bookKnowledgeRevisionDao().bump(bookId)
            database.queueKnowledgeIndex(bookId, emptyList())
        }
        indexer?.refreshPending(database, bookId)
    }

    suspend fun repairHistory(bookId: String, chapters: List<com.booknext.app.ai.BookChapter>) = edit(bookId) {
        val repair = KnowledgeHistoryRepair(database.openHelper.writableDatabase, entityDao)
        val result = repair.repair(bookId, chapters)
        markChaptersStale(bookId, repair.affected.toList())
        audit(bookId, "history_repair", result)
    }

    suspend fun undoLast(bookId: String) {
        database.withTransaction {
            val affected = KnowledgeCorrectionJournal(database.openHelper.writableDatabase).undo(bookId)
            database.bookKnowledgeRevisionDao().bump(bookId)
            database.queueKnowledgeIndex(bookId, affected)
            audit(bookId, "correction_undo", "撤销上次知识库修改")
        }
        indexer?.refreshPending(database, bookId)
    }

    suspend fun confirmParticipant(bookId: String, linkId: Long, entityId: String) = edit(bookId) {
        val db = database.openHelper.writableDatabase
        val chapter = db.query("""SELECT s.chapterIndex,h.event,h.proof,h.oldRole FROM kb_held_participant h
            JOIN entity_suspected_links a ON a.id=h.link AND a.bookId=h.book AND a.status='pending' AND a.evidenceId=h.proof
            JOIN knowledge_events e ON e.eventId=h.event AND e.bookId=h.book
            JOIN event_sources s ON s.eventId=h.event AND s.evidenceId=h.proof AND s.bookId=h.book
            JOIN knowledge_evidence k ON k.evidenceId=h.proof AND k.bookId=h.book AND k.stableChapterId=s.stableChapterId
            JOIN canonical_entities c ON c.bookId=h.book AND c.entityType='PERSON' AND c.entityId=?
            WHERE h.link=? AND h.book=? AND k.charStart>=0 AND k.charEnd>k.charStart""",
            arrayOf<Any>(entityId, linkId, bookId)).use { row ->
            check(row.moveToFirst()) { "事件或证据已有变化，不能确认" }
            val eventId = row.getString(1)
            val proof = row.getString(2)
            val role = row.getString(3)
            val existing = eventDao.participantsFor(listOf(eventId)).singleOrNull { it.entityId == entityId }
            if (existing == null) {
                eventDao.insertParticipants(listOf(com.booknext.app.data.local.db.EventParticipantEntity(
                    eventId = eventId, entityId = entityId, evidenceId = proof, role = role, resolutionMethod = "manual")))
            } else {
                val roles = (existing.role + "|" + role).split('|').filter { it.isNotBlank() }.distinct().joinToString("|")
                db.execSQL("UPDATE event_participants SET role=?,resolutionMethod='manual' WHERE id=?",
                    arrayOf<Any>(roles, existing.id))
            }
            row.getInt(0)
        }
        entityDao.updateSuspectedLinkStatus(bookId, linkId, "confirmed", System.currentTimeMillis())
        markChaptersStale(bookId, listOf(chapter))
        audit(bookId, "participant_confirmed", "已人工核对事件参与者")
    }

    suspend fun rejectSuspectedLink(bookId: String, linkId: Long) = edit(bookId) {
        entityDao.updateSuspectedLinkStatus(bookId, linkId, "rejected", System.currentTimeMillis())
        audit(bookId, "correction_rejected_link", "拒绝一条疑似同一人关联")
    }

    suspend fun markIssueWrong(bookId: String, kind: String, id: String) {
        edit(bookId) {
            val now = System.currentTimeMillis()
            val chapters = when (kind) {
                "fact" -> {
                    val fact = eventDao.fact(bookId, id) ?: return@edit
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
        val first = mentions.minByOrNull { it.chapterIndex }!!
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
        val ends = dependencyDao.blocksFor(bookId).filter { block ->
            chapters.any { it in block.startChapter..block.endChapter }
        }.map { it.endChapter }
        database.queueKnowledgeIndex(bookId, chapters + ends)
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
