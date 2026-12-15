package com.booknext.app.data.repository

import com.booknext.app.data.local.db.KnowledgeConfidence
import com.booknext.app.data.local.db.KnowledgeType
import javax.inject.Inject
import javax.inject.Singleton

data class KnowledgeReviewEntity(
    val id: String,
    val type: String,
    val name: String,
    val aliases: List<String>,
    val mentionCount: Int,
    val firstChapter: Int,
    val lastChapter: Int,
    val evidenceQuote: String,
    val lowTrust: Boolean,
)

data class KnowledgeReviewIssue(
    val id: String,
    val kind: String,
    val title: String,
    val chapter: Int,
    val knowledgeType: String,
    val evidence: String,
)

data class KnowledgeReviewSuspected(
    val historical: Boolean,
    val id: Long,
    val aliasText: String,
    val candidateName: String,
    val suggestedName: String,
    val evidence: String,
)

data class KnowledgeReviewData(
    val entities: List<KnowledgeReviewEntity>,
    val issues: List<KnowledgeReviewIssue>,
    val suspected: List<KnowledgeReviewSuspected>,
)

/** 人工纠错只读取同一防剧透截止章之前的实体、事实、事件和证据。 */
@Singleton
class KnowledgeReviewRepository @Inject constructor(
    private val read: KnowledgeReadRepository,
) {
    suspend fun load(bookId: String, maxVisibleChapterIndex: Int, guardEnabled: Boolean): KnowledgeReviewData {
        val snapshot = read.snapshot(
            KnowledgeAccessScope(
                bookId = bookId,
                maxVisibleChapterIndex = maxVisibleChapterIndex,
                guardEnabled = guardEnabled,
                includeLowTrust = true,
            ),
        )
        val evidenceById = snapshot.evidence.associateBy { it.evidenceId }
        val entities = snapshot.entities.map { entity ->
            val mentions = snapshot.mentions.filter { it.entityId == entity.entityId }
            val aliases = snapshot.aliases.filter { it.entityId == entity.entityId }
            KnowledgeReviewEntity(
                id = entity.entityId,
                type = entity.entityType,
                name = entity.canonicalName,
                aliases = aliases.map { it.aliasText }.distinct(),
                mentionCount = mentions.size,
                firstChapter = mentions.minOfOrNull { it.chapterIndex } ?: entity.firstSeenChapterIndex,
                lastChapter = mentions.maxOfOrNull { it.chapterIndex } ?: entity.lastSeenChapterIndex,
                evidenceQuote = mentions.asReversed().firstNotNullOfOrNull {
                    evidenceById[it.evidenceId]?.quoteText
                }.orEmpty(),
                lowTrust = aliases.isEmpty() || aliases.all { it.confidence == KnowledgeConfidence.LOW.name },
            )
        }.sortedWith(compareBy<KnowledgeReviewEntity> { it.firstChapter }.thenBy { it.name })

        val entityNames = entities.associate { it.id to it.name }
        val generalIssues = snapshot.facts
            .filter { it.factType != "SUMMARY" && it.knowledgeType in reviewableTypes }
            .map { fact ->
                KnowledgeReviewIssue(
                    id = fact.factId,
                    kind = "fact",
                    title = buildString {
                        fact.subjectEntityId?.let { entityNames[it] }?.let { append(it).append("：") }
                        append(fact.objectText.ifBlank { fact.predicate })
                    },
                    chapter = fact.chapterIndex,
                    knowledgeType = fact.knowledgeType,
                    evidence = evidenceById[fact.evidenceId]?.quoteText.orEmpty(),
                )
            }
        val eventIssues = snapshot.events
            .filter { it.knowledgeType in reviewableTypes }
            .mapNotNull { event ->
                val chapter = snapshot.eventSources
                    .filter { it.eventId == event.eventId }
                    .minOfOrNull { it.chapterIndex } ?: return@mapNotNull null
                val evidenceId = snapshot.eventSources
                    .filter { it.eventId == event.eventId }
                    .minByOrNull { it.sequence }
                    ?.evidenceId
                KnowledgeReviewIssue(
                    id = event.eventId,
                    kind = "event",
                    title = event.title,
                    chapter = chapter,
                    knowledgeType = event.knowledgeType,
                    evidence = evidenceById[evidenceId]?.quoteText.orEmpty(),
                )
            }
        val suspected = snapshot.suspectedLinks.map { link ->
            KnowledgeReviewSuspected(
                historical = link.confidence == "HISTORY",
                id = link.id,
                aliasText = link.aliasText,
                candidateName = link.candidateEntityId?.let(entityNames::get).orEmpty(),
                suggestedName = link.suggestedCanonicalEntityId?.let(entityNames::get).orEmpty(),
                evidence = evidenceById[link.evidenceId]?.quoteText.orEmpty(),
            )
        }
        return KnowledgeReviewData(
            entities = entities,
            issues = (generalIssues + eventIssues).sortedBy { it.chapter },
            suspected = suspected,
        )
    }

    private companion object {
        val reviewableTypes = setOf(
            KnowledgeType.INFERRED.name,
            KnowledgeType.UNCERTAIN.name,
            KnowledgeType.CONTRADICTED.name,
            KnowledgeType.LEGACY_UNVERIFIED.name,
        )
    }
}
