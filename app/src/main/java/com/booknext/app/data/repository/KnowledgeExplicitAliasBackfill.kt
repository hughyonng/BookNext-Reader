package com.booknext.app.data.repository

import androidx.room.withTransaction
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.ChapterIdentityPlanner
import com.booknext.app.ai.KnowledgeNamePolicy
import com.booknext.app.data.local.db.AppDatabase
import com.booknext.app.data.local.db.CanonicalEntityEntity
import com.booknext.app.data.local.db.EntityAliasEntity
import com.booknext.app.data.local.db.EntitySuspectedLinkEntity
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeEntityGraphDao
import com.booknext.app.data.local.db.KnowledgeEvidenceEntity
import com.booknext.app.data.local.db.KnowledgeEvidenceOffsetBasis
import com.booknext.app.data.local.db.KnowledgeEvidenceOffsetSource
import javax.inject.Inject
import javax.inject.Singleton

data class KnowledgeExplicitAliasBackfillResult(
    val scannedChapters: Int = 0,
    val extractedCandidates: Int = 0,
    val evidenceWritten: Int = 0,
    val aliasesInserted: Int = 0,
    val conflicts: Int = 0,
    val suspectedLinksAdded: Int = 0,
    val chaptersWithoutIdentity: Int = 0,
)

/**
 * 只从原文显式别名句回填可信别名。
 *
 * 不修改或覆盖冲突映射：别名已被其他实体占用时写入待审核关联，保留原文证据供人工裁决。
 */
@Singleton
class KnowledgeExplicitAliasBackfill @Inject constructor(
    private val database: AppDatabase,
    private val entityDao: KnowledgeEntityGraphDao,
    private val stateDao: KnowledgeBuildStateDao,
) {
    private data class LinkKey(
        val normalizedAlias: String,
        val candidateEntityId: String,
        val suggestedCanonicalEntityId: String,
    )

    suspend fun backfill(
        bookId: String,
        chapters: List<BookChapter>,
    ): KnowledgeExplicitAliasBackfillResult = database.withTransaction {
        entityDao.clearExplicitBackfillAliases(bookId)
        entityDao.clearExplicitBackfillEvidence(bookId)
        val identities = stateDao.identitiesFor(bookId).associateBy { it.chapterIndex }
        val entities = entityDao.allEntities(bookId)
        val people = entities.filter {
            KnowledgeNamePolicy.normalizeType(it.entityType) == "PERSON" &&
                KnowledgeNamePolicy.usableEntityName(it.canonicalName, "PERSON")
        }
        val peopleByName = people.groupBy { it.canonicalName }
        val knownPeople = people.map { it.canonicalName }.distinct()
        val aliases = entityDao.allAliases(bookId).toMutableList()
        val owners = mutableMapOf<String, MutableSet<String>>()
        fun register(name: String, entityId: String) {
            val key = ChapterIdentityPlanner.normalizeForIdentity(name)
            if (key.isNotBlank()) owners.getOrPut(key) { linkedSetOf() }.add(entityId)
        }
        entities.forEach { register(it.canonicalName, it.entityId) }
        aliases.forEach { register(it.aliasText, it.entityId) }
        val existingLinks = entityDao.allSuspectedLinks(bookId)
            .mapTo(hashSetOf()) {
                LinkKey(
                    normalizedAlias = it.normalizedAlias,
                    candidateEntityId = it.candidateEntityId.orEmpty(),
                    suggestedCanonicalEntityId = it.suggestedCanonicalEntityId.orEmpty(),
                )
            }
        val coveredAliases = aliases.mapTo(hashSetOf()) { it.entityId to it.normalizedAlias }

        var scanned = 0
        var candidates = 0
        var evidenceWritten = 0
        var aliasesInserted = 0
        var conflicts = 0
        var linksAdded = 0
        var missingIdentity = 0

        for (chapter in chapters.sortedBy { it.index }) {
            val identity = identities[chapter.index]
            if (identity == null) {
                missingIdentity++
                continue
            }
            scanned++
            val chapterHash = ChapterIdentityPlanner.sha256(chapter.text)
            for (match in KnowledgeExplicitAliasExtractor.extract(chapter.text, knownPeople)) {
                candidates++
                val ownersWithName = peopleByName[match.canonicalName].orEmpty()
                if (ownersWithName.size != 1) continue
                val canonicalEntity = ownersWithName.single()
                val normalizedAlias = ChapterIdentityPlanner.normalizeForIdentity(match.aliasText)
                val normalizedCanonical = ChapterIdentityPlanner.normalizeForIdentity(match.canonicalName)
                if (normalizedAlias.isBlank() || normalizedAlias == normalizedCanonical) continue
                if (!KnowledgeNamePolicy.usableAlias(match.aliasText)) continue

                val aliasOwners = owners[normalizedAlias].orEmpty()
                val conflictingOwners = aliasOwners.filter { it != canonicalEntity.entityId }
                if (conflictingOwners.isNotEmpty()) {
                    conflicts++
                    val candidateId = conflictingOwners.singleOrNull().orEmpty()
                    val key = LinkKey(normalizedAlias, candidateId, canonicalEntity.entityId)
                    if (key !in existingLinks) {
                        entityDao.insertSuspectedLink(
                            EntitySuspectedLinkEntity(
                                bookId = bookId,
                                aliasText = match.aliasText,
                                normalizedAlias = normalizedAlias,
                                candidateEntityId = candidateId.ifBlank { null },
                                suggestedCanonicalEntityId = canonicalEntity.entityId,
                                confidence = "HIGH",
                                evidenceId = null,
                                status = "pending",
                            ),
                        )
                        existingLinks += key
                        linksAdded++
                    }
                    continue
                }
                if ((canonicalEntity.entityId to normalizedAlias) in coveredAliases) {
                    entityDao.confirmPendingAliasLinks(
                        bookId,
                        normalizedAlias,
                        canonicalEntity.entityId,
                        System.currentTimeMillis(),
                    )
                    continue
                }

                val evidenceId = stableEvidenceId(
                    bookId,
                    identity.stableChapterId,
                    normalizedCanonical,
                    normalizedAlias,
                    match.charStart,
                    match.charEnd,
                )
                val evidence = KnowledgeEvidenceEntity(
                    evidenceId = evidenceId,
                    bookId = bookId,
                    stableChapterId = identity.stableChapterId,
                    chapterIndex = chapter.index,
                    formatType = if (chapter.href.startsWith("pdf:")) "PDF" else if (chapter.href.isNotBlank()) "EPUB" else "TXT",
                    locatorType = "chapter_quote",
                    locatorData = chapter.href,
                    quoteText = match.quote,
                    normalizedText = ChapterIdentityPlanner.normalizeForIdentity(match.quote),
                    contentHash = ChapterIdentityPlanner.sha256(match.quote),
                    charStart = match.charStart.toLong(),
                    charEnd = match.charEnd.toLong(),
                    sourceContentHash = chapterHash,
                    offsetBasis = KnowledgeEvidenceOffsetBasis.RAW_CHAPTER,
                    offsetSource = KnowledgeEvidenceOffsetSource.PERSISTED,
                )
                entityDao.upsertEvidence(evidence)
                evidenceWritten++
                entityDao.upsertAlias(
                    EntityAliasEntity(
                        bookId = bookId,
                        entityId = canonicalEntity.entityId,
                        aliasText = match.aliasText,
                        normalizedAlias = normalizedAlias,
                        firstSeenChapterIndex = chapter.index,
                        confidence = "HIGH",
                        evidenceId = evidenceId,
                    ),
                )
                entityDao.confirmPendingAliasLinks(
                    bookId = bookId,
                    normalizedAlias = normalizedAlias,
                    entityId = canonicalEntity.entityId,
                    now = System.currentTimeMillis(),
                )
                aliases += EntityAliasEntity(
                    bookId = bookId,
                    entityId = canonicalEntity.entityId,
                    aliasText = match.aliasText,
                    normalizedAlias = normalizedAlias,
                    firstSeenChapterIndex = chapter.index,
                    confidence = "HIGH",
                    evidenceId = evidenceId,
                )
                register(match.aliasText, canonicalEntity.entityId)
                coveredAliases += canonicalEntity.entityId to normalizedAlias
                aliasesInserted++
            }
        }

        KnowledgeExplicitAliasBackfillResult(
            scannedChapters = scanned,
            extractedCandidates = candidates,
            evidenceWritten = evidenceWritten,
            aliasesInserted = aliasesInserted,
            conflicts = conflicts,
            suspectedLinksAdded = linksAdded,
            chaptersWithoutIdentity = missingIdentity,
        )
    }

    private fun stableEvidenceId(
        bookId: String,
        stableChapterId: String,
        ownerKey: String,
        aliasKey: String,
        start: Int,
        end: Int,
    ): String = "alias_" + ChapterIdentityPlanner.sha256(
        listOf(bookId, stableChapterId, ownerKey, aliasKey, start.toString(), end.toString())
            .joinToString("\u0000"),
    ).take(28)
}
