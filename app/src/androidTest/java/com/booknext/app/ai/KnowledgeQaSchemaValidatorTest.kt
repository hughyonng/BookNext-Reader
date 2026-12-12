package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeQaSchemaValidatorTest {
    @Test
    fun validatesBaselinePilotAndChapterGroups() {
        val cases = KnowledgeQaGoldenSetV1.cases
        assertEquals(36, cases.size)
        assertEquals(18, cases.count { it.split == KnowledgeQaSplit.BASELINE })
        assertEquals(18, cases.count { it.split == KnowledgeQaSplit.PILOT })
        assertEquals(cases.size, cases.map { it.id }.distinct().size)

        val multi = cases.filter { it.category == KnowledgeQaCategory.MULTI_EVIDENCE }
        assertTrue(multi.any { it.conditionCount == 2 })
        assertTrue(multi.any { it.conditionCount == 3 })

        val hardNegatives = cases.filter {
            it.split == KnowledgeQaSplit.PILOT &&
                !it.aliasTriggerExpected &&
                listOf("叫", "称呼", "被称为").any(it.question::contains)
        }
        assertTrue(hardNegatives.size >= 3)
        hardNegatives.forEach { assertFalse(it.aliasTriggerExpected) }

        val groups = KnowledgeQaChapterGroups.build(cases)
        val groupedIds = groups.flatMap { it.caseIds }.toSet()
        assertEquals(cases.map { it.id }.toSet(), groupedIds)
        groups.forEach { group ->
            assertEquals(group.caseIds.size, group.caseIds.distinct().size)
            assertTrue(group.chapterIndices.isNotEmpty())
            assertEquals("章节组不能跨书合并：${group.id}", 1, group.bookLabels.size)
        }
    }
}
