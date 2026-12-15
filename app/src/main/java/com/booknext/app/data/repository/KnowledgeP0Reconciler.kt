package com.booknext.app.data.repository

import androidx.room.withTransaction
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.ChapterIdentityPlanner
import com.booknext.app.ai.ChapterSourceClassifier
import com.booknext.app.data.local.db.AppDatabase
import com.booknext.app.data.local.db.ChapterIdentityEntity
import com.booknext.app.data.local.db.ChapterSourceMetaDao
import com.booknext.app.data.local.db.ChapterSourceMetaEntity
import com.booknext.app.data.local.db.EntitySuspectedLinkEntity
import com.booknext.app.data.local.db.KnowledgeAliasResolutionDao
import com.booknext.app.data.local.db.KnowledgeAliasResolutionEntity
import com.booknext.app.data.local.db.KnowledgeAliasResolutionValues
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeBuildStatus
import com.booknext.app.data.local.db.KnowledgeEntityGraphDao
import com.booknext.app.data.local.db.KnowledgeEventGraphDao
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class KnowledgeP0ReconcileResult(
    val bodyChapters: Int,
    val doneChapters: Int,
    val stateChanged: Boolean,
    val sourceMetaChanged: Boolean,
    val identitiesChanged: Boolean,
    val aliasResolutionsAdded: Int,
    val invalidAliasesQuarantined: Int = 0,
)

/**
 * P0 数据对账：修复早期版本留下的正文分母、章节来源元数据和别名冲突状态。
 *
 * 所有操作均幂等。阅读页/知识库中心拿到正文时会顺便刷新章节分类；只拿到持久化状态时也可以
 * 根据现有身份映射重新计算正文总数，不需要重建整本书。
 */
@Singleton
class KnowledgeP0Reconciler @Inject constructor(
    private val database: AppDatabase,
    private val stateDao: KnowledgeBuildStateDao,
    private val sourceDao: ChapterSourceMetaDao,
    private val eventDao: KnowledgeEventGraphDao,
    private val entityDao: KnowledgeEntityGraphDao,
    private val resolutionDao: KnowledgeAliasResolutionDao,
) {
    private val mutex = Mutex()

    suspend fun reconcile(
        bookId: String,
        chapters: List<BookChapter>? = null,
    ): KnowledgeP0ReconcileResult = mutex.withLock {
        database.withTransaction {
            val previous = stateDao.stateFor(bookId)
            val existingIdentities = stateDao.identitiesFor(bookId)
            if (previous == null && existingIdentities.isEmpty()) {
                return@withTransaction KnowledgeP0ReconcileResult(
                    bodyChapters = 0,
                    doneChapters = 0,
                    stateChanged = false,
                    sourceMetaChanged = false,
                    identitiesChanged = false,
                    aliasResolutionsAdded = 0,
                )
            }
            if (previous != null &&
                (previous.status == KnowledgeBuildStatus.RUNNING ||
                    previous.status == KnowledgeBuildStatus.RETRY_WAIT)
            ) {
                val existingSource = sourceDao.forBook(bookId)
                return@withTransaction KnowledgeP0ReconcileResult(
                    bodyChapters = bodyIdentities(existingIdentities, existingSource).size,
                    doneChapters = previous.doneChapters,
                    stateChanged = false,
                    sourceMetaChanged = false,
                    identitiesChanged = false,
                    aliasResolutionsAdded = 0,
                )
            }

            var identities = existingIdentities
            var sourceRows = sourceDao.forBook(bookId)
            var identitiesChanged = false
            var sourceMetaChanged = false
            if (chapters != null && chapters.isNotEmpty()) {
                val planned = ChapterIdentityPlanner.plan(bookId, identities, chapters)
                if (!sameIdentities(identities, planned)) {
                    stateDao.replaceIdentities(bookId, planned)
                    identities = planned
                    identitiesChanged = true
                }
                val desiredSources = desiredSourceRows(bookId, chapters, identities)
                if (!sameSourceMeta(sourceRows, desiredSources)) {
                    sourceDao.replaceForBook(bookId, desiredSources)
                    sourceRows = desiredSources
                    sourceMetaChanged = true
                }
            }

            val body = bodyIdentities(identities, sourceRows)
            val covered = eventDao.fullV2SummaryChapterIndices(bookId).toSet()
            val done = body.keys.count { it in covered }.coerceAtMost(body.size)
            val total = body.size
            var stateChanged = false
            if (previous != null && total > 0) {
                val now = System.currentTimeMillis()
                var next = previous.copy(
                    totalChapters = total,
                    doneChapters = done,
                    updatedAt = if (previous.totalChapters != total || previous.doneChapters != done) {
                        now
                    } else {
                        previous.updatedAt
                    },
                )
                if (previous.status == KnowledgeBuildStatus.COMPLETED && done < total) {
                    next = next.copy(
                        status = KnowledgeBuildStatus.PENDING,
                        pauseReason = null,
                        completedAt = 0L,
                    )
                }
                if (next != previous) {
                    stateDao.upsertState(next)
                    stateChanged = true
                }
            }

            val resolved = resolveCrossTypeAliasConflicts(bookId)
            val quarantined = quarantineInvalidAliases(bookId)
            KnowledgeP0ReconcileResult(
                bodyChapters = total,
                doneChapters = done,
                stateChanged = stateChanged,
                sourceMetaChanged = sourceMetaChanged,
                identitiesChanged = identitiesChanged,
                aliasResolutionsAdded = resolved,
                invalidAliasesQuarantined = quarantined,
            )
        }
    }

    suspend fun reconcilePersisted(bookId: String): KnowledgeP0ReconcileResult =
        reconcile(bookId, chapters = null)

    suspend fun reconcileAllPersisted(): List<KnowledgeP0ReconcileResult> =
        stateDao.allStates().map { reconcilePersisted(it.bookId) }

    private suspend fun desiredSourceRows(
        bookId: String,
        chapters: List<BookChapter>,
        identities: List<ChapterIdentityEntity>,
    ): List<ChapterSourceMetaEntity> {
        val identityByIndex = identities.associateBy { it.chapterIndex }
        val now = System.currentTimeMillis()
        return chapters.sortedBy { it.index }.mapNotNull { chapter ->
            val identity = identityByIndex[chapter.index] ?: return@mapNotNull null
            val classification = ChapterSourceClassifier.classify(chapter)
            ChapterSourceMetaEntity(
                bookId = bookId,
                stableChapterId = identity.stableChapterId,
                chapterIndex = chapter.index,
                sourceKind = classification.kind.name,
                confidence = classification.confidence,
                reason = classification.reason,
                updatedAt = now,
            )
        }
    }

    private suspend fun resolveCrossTypeAliasConflicts(bookId: String): Int {
        val highAliases = entityDao.allAliases(bookId)
            .filter { it.confidence == "HIGH" }
        val groups = highAliases.groupBy { it.normalizedAlias }
            .mapValues { (_, rows) -> rows.map { it.entityId }.distinct().sorted() }
            .filterValues { it.size > 1 }
        if (groups.isEmpty()) return 0
        val entities = entityDao.allEntities(bookId).associateBy { it.entityId }
        val existing = resolutionDao.forBook(bookId)
            .filter { it.resolution == KnowledgeAliasResolutionValues.CONFIRMED_DISTINCT }
            .map { Triple(it.normalizedAlias, it.firstEntityId, it.secondEntityId) }
            .toSet()
        val now = System.currentTimeMillis()
        val additions = ArrayList<KnowledgeAliasResolutionEntity>()
        for ((normalizedAlias, ids) in groups) {
            val types = ids.mapNotNull { entities[it]?.entityType }.distinct()
            // 同名但实体类型不同，按同名异义保留；同类型冲突仍需人工合并或拆分。
            if (types.size <= 1) continue
            for (left in ids.indices) {
                for (right in left + 1 until ids.size) {
                    val first = ids[left]
                    val second = ids[right]
                    if (Triple(normalizedAlias, first, second) in existing) continue
                    additions += KnowledgeAliasResolutionEntity(
                        bookId = bookId,
                        normalizedAlias = normalizedAlias,
                        firstEntityId = first,
                        secondEntityId = second,
                        resolution = KnowledgeAliasResolutionValues.CONFIRMED_DISTINCT,
                        reason = "高置信同名别名对应不同实体类型，按同名异义保留并禁止自动扩展",
                        resolver = KnowledgeAliasResolutionValues.SYSTEM_POLICY,
                        resolvedAt = now,
                    )
                }
            }
        }
        if (additions.isNotEmpty()) resolutionDao.upsertAll(additions)
        return additions.size
    }

    /**
     * 将缺少可回查证据或所有者不唯一的非自身高置信别名移出活跃映射。
     *
     * 原记录进入 entity_suspected_links 保留审计，不作为检索别名使用；重复执行不会重复写入。
     */
    private suspend fun quarantineInvalidAliases(bookId: String): Int {
        val entities = entityDao.allEntities(bookId).associateBy { it.entityId }
        val aliases = entityDao.allAliases(bookId)
        if (aliases.isEmpty()) return 0
        val evidence = entityDao.evidenceVisibleAt(bookId, Int.MAX_VALUE)
            .associateBy { it.evidenceId }
        val owners = mutableMapOf<String, MutableSet<String>>()
        fun register(name: String, entityId: String) {
            val key = ChapterIdentityPlanner.normalizeForIdentity(name)
            if (key.isNotBlank()) owners.getOrPut(key) { linkedSetOf() }.add(entityId)
        }
        entities.values.forEach { register(it.canonicalName, it.entityId) }
        aliases.forEach { register(it.aliasText, it.entityId) }

        val existingQuarantined = entityDao.allSuspectedLinks(bookId)
            .filter { it.status == "quarantined" }
            .mapTo(hashSetOf()) { it.normalizedAlias to it.candidateEntityId.orEmpty() }
        val now = System.currentTimeMillis()
        val invalid = mutableListOf<Long>()
        for (alias in aliases) {
            if (alias.confidence != "HIGH" && alias.confidence != "MANUAL") continue
            val entity = entities[alias.entityId]
            val selfAlias = entity != null &&
                ChapterIdentityPlanner.normalizeForIdentity(alias.aliasText) ==
                ChapterIdentityPlanner.normalizeForIdentity(entity.canonicalName)
            if (selfAlias) continue
            val proof = alias.evidenceId?.let(evidence::get)
            val evidenceValid = entity != null && proof != null &&
                proof.bookId == alias.bookId &&
                proof.charStart >= 0 &&
                proof.charEnd - proof.charStart == proof.quoteText.length.toLong() &&
                alias.aliasText in proof.quoteText &&
                entity.canonicalName in proof.quoteText
            val uniqueOwner = owners[alias.normalizedAlias]?.singleOrNull() == alias.entityId
            if (evidenceValid && uniqueOwner) continue
            invalid += alias.id
            val key = alias.normalizedAlias to alias.entityId
            if (key !in existingQuarantined) {
                entityDao.insertSuspectedLink(
                    EntitySuspectedLinkEntity(
                        bookId = bookId,
                        aliasText = alias.aliasText,
                        normalizedAlias = alias.normalizedAlias,
                        candidateEntityId = alias.entityId,
                        suggestedCanonicalEntityId = null,
                        confidence = alias.confidence,
                        evidenceId = alias.evidenceId,
                        status = "quarantined",
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                existingQuarantined += key
            }
        }
        invalid.chunked(400).forEach { batch -> entityDao.deleteAliasesByIds(bookId, batch) }
        return invalid.size
    }

    private fun sameIdentities(
        old: List<ChapterIdentityEntity>,
        fresh: List<ChapterIdentityEntity>,
    ): Boolean {
        if (old.size != fresh.size) return false
        return old.zip(fresh).all { (left, right) ->
            left.bookId == right.bookId &&
                left.stableChapterId == right.stableChapterId &&
                left.chapterIndex == right.chapterIndex &&
                left.title == right.title &&
                left.normalizedContentHash == right.normalizedContentHash &&
                left.normalizedCharCount == right.normalizedCharCount &&
                left.sourceHref == right.sourceHref &&
                left.charStart == right.charStart &&
                left.charEnd == right.charEnd &&
                left.identityVersion == right.identityVersion
        }
    }

    private fun sameSourceMeta(
        old: List<ChapterSourceMetaEntity>,
        fresh: List<ChapterSourceMetaEntity>,
    ): Boolean {
        if (old.size != fresh.size) return false
        return old.zip(fresh).all { (left, right) ->
            left.bookId == right.bookId &&
                left.stableChapterId == right.stableChapterId &&
                left.chapterIndex == right.chapterIndex &&
                left.sourceKind == right.sourceKind &&
                left.confidence == right.confidence &&
                left.reason == right.reason
        }
    }
}
