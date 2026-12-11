package com.booknext.app.data.repository

import com.booknext.app.data.local.db.CanonicalEntityEntity
import com.booknext.app.data.local.db.EntityAliasEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeQueryAliasExpanderTest {
    @Test
    fun exactAliasAddsCanonicalNameToPassageQuery() {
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

        assertTrue(result.expanded)
        assertEquals(setOf("entity-qiao"), result.matchedEntityIds)
        assertTrue(result.text.contains("萧峰"))
        assertTrue(result.text.contains("乔峰"))
    }
}
