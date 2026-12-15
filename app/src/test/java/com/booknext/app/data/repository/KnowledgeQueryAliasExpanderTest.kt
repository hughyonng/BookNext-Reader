package com.booknext.app.data.repository

import com.booknext.app.data.local.db.CanonicalEntityEntity
import com.booknext.app.data.local.db.EntityAliasEntity
import com.booknext.app.data.local.db.EntitySuspectedLinkEntity
import com.booknext.app.data.local.db.KnowledgeEvidenceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeQueryAliasExpanderTest {
    @Test
    fun aliasWithoutEvidenceDoesNotExpandIdentity() {
        val entity = CanonicalEntityEntity(
            entityId = "entity-qiao",
            bookId = "book",
            entityType = "PERSON",
            canonicalName = "萧峰",
            firstSeenChapterIndex = 1,
            lastSeenChapterIndex = 30,
            firstSeenStableChapterId = "chapter-1",
        )
        val alias = EntityAliasEntity(
            bookId = "book",
            entityId = entity.entityId,
            aliasText = "乔峰",
            normalizedAlias = "乔峰",
            firstSeenChapterIndex = 1,
        )
        val snapshot = KnowledgeSnapshot(
            scope = KnowledgeAccessScope("book", 30),
            entities = listOf(entity),
            aliases = listOf(alias),
            mentions = emptyList(),
            evidence = emptyList(),
            facts = emptyList(),
            events = emptyList(),
            eventParticipants = emptyList(),
            eventSources = emptyList(),
            suspectedLinks = emptyList(),
            blocks = emptyList(),
            filteredItems = 0,
        )

        val result = KnowledgeQueryAliasExpander.expand(snapshot, "乔峰为什么改姓？")

        assertEquals(false, result.expanded)
        assertEquals(emptySet<String>(), result.matchedEntityIds)
        assertEquals(result.original, result.text)
        val plan = KnowledgeQueryAliasExpander.plan(snapshot, "乔峰为什么改姓？")
        assertTrue(plan.rejections.any {
            it.aliasText == "乔峰" && it.reason == KnowledgeAliasRejectionReason.EVIDENCE_INVALID
        })
    }

    @Test
    fun verifiedAliasCreatesReplacementBranch() {
        val entity = entity("entity-xiao", "萧峰")
        val quote = "萧峰本名乔峰"
        val evidence = evidence("ev-xiao", quote)
        val alias = EntityAliasEntity(
            bookId = "book",
            entityId = entity.entityId,
            aliasText = "乔峰",
            normalizedAlias = "乔峰",
            firstSeenChapterIndex = 1,
            confidence = "HIGH",
            evidenceId = evidence.evidenceId,
        )
        val snapshot = snapshot(
            entities = listOf(entity),
            aliases = listOf(alias),
            evidence = listOf(evidence),
        )

        val plan = KnowledgeQueryAliasExpander.plan(snapshot, "萧峰为什么离开？")

        assertTrue(plan.expanded)
        assertEquals(setOf("entity-xiao"), plan.matchedEntityIds)
        assertEquals(1, plan.branches.size)
        assertEquals("乔峰为什么离开？", plan.branches.single().queryText)
        assertEquals("乔峰", plan.acceptedAliases.single())
    }

    @Test
    fun ambiguousAliasIsRejectedInsteadOfBeingExpanded() {
        val left = entity("entity-left", "萧峰")
        val right = entity("entity-right", "萧远山")
        val leftEvidence = evidence("ev-left", "萧峰又名乔峰")
        val rightEvidence = evidence("ev-right", "萧远山又名乔峰")
        val aliases = listOf(
            EntityAliasEntity(
                bookId = "book",
                entityId = left.entityId,
                aliasText = "乔峰",
                normalizedAlias = "乔峰",
                firstSeenChapterIndex = 1,
                confidence = "HIGH",
                evidenceId = leftEvidence.evidenceId,
            ),
            EntityAliasEntity(
                bookId = "book",
                entityId = right.entityId,
                aliasText = "乔峰",
                normalizedAlias = "乔峰",
                firstSeenChapterIndex = 1,
                confidence = "HIGH",
                evidenceId = rightEvidence.evidenceId,
            ),
        )
        val snapshot = snapshot(
            entities = listOf(left, right),
            aliases = aliases,
            evidence = listOf(leftEvidence, rightEvidence),
        )

        val plan = KnowledgeQueryAliasExpander.plan(snapshot, "萧峰为什么离开？")

        assertFalse(plan.expanded)
        assertTrue(plan.rejections.any {
            it.reason == KnowledgeAliasRejectionReason.OWNER_CONFLICT &&
                it.aliasText == "乔峰"
        })
    }

    @Test
    fun pendingLinkOnCanonicalNameDoesNotBlockVerifiedAliasExpansion() {
        val entity = entity("entity-hua", "华赫艮")
        val quote = "华赫艮本名阿根"
        val evidence = evidence("ev-hua", quote)
        val alias = EntityAliasEntity(
            bookId = "book",
            entityId = entity.entityId,
            aliasText = "阿根",
            normalizedAlias = "阿根",
            firstSeenChapterIndex = 1,
            confidence = "HIGH",
            evidenceId = evidence.evidenceId,
        )
        val pending = EntitySuspectedLinkEntity(
            bookId = "book",
            aliasText = "华赫艮",
            normalizedAlias = "华赫艮",
            candidateEntityId = null,
            suggestedCanonicalEntityId = null,
            status = "pending",
        )
        val snapshot = snapshot(
            entities = listOf(entity),
            aliases = listOf(alias),
            evidence = listOf(evidence),
            suspectedLinks = listOf(pending),
        )

        val plan = KnowledgeQueryAliasExpander.plan(snapshot, "华赫艮的本名是什么？")

        assertTrue(plan.expanded)
        assertEquals("阿根", plan.branches.single().replacementName)
    }

    private fun entity(id: String, name: String) = CanonicalEntityEntity(
        entityId = id,
        bookId = "book",
        entityType = "PERSON",
        canonicalName = name,
        firstSeenChapterIndex = 1,
        lastSeenChapterIndex = 30,
        firstSeenStableChapterId = "chapter-1",
    )

    private fun evidence(id: String, quote: String) = KnowledgeEvidenceEntity(
        evidenceId = id,
        bookId = "book",
        stableChapterId = "chapter-1",
        chapterIndex = 1,
        formatType = "QUOTE",
        locatorType = "CHARACTER",
        locatorData = quote,
        quoteText = quote,
        normalizedText = quote,
        charStart = 0,
        charEnd = quote.length.toLong(),
    )

    private fun snapshot(
        entities: List<CanonicalEntityEntity>,
        aliases: List<EntityAliasEntity>,
        evidence: List<KnowledgeEvidenceEntity>,
        suspectedLinks: List<EntitySuspectedLinkEntity> = emptyList(),
    ) = KnowledgeSnapshot(
        scope = KnowledgeAccessScope("book", 30),
        entities = entities,
        aliases = aliases,
        mentions = emptyList(),
        evidence = evidence,
        facts = emptyList(),
        events = emptyList(),
        eventParticipants = emptyList(),
        eventSources = emptyList(),
        suspectedLinks = suspectedLinks,
        blocks = emptyList(),
        filteredItems = 0,
    )
}
