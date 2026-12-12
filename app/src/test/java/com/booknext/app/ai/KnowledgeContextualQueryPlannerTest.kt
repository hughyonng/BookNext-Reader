package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class KnowledgeContextualQueryPlannerTest {
    @Test
    fun addsInheritedSubjectToPronounClause() {
        val plan = KnowledgeContextualQueryPlanner.plan(
            question = "福贵怎样败掉家产，他为什么跪在家珍面前？",
            subjects = listOf("福贵", "家珍"),
        )

        assertEquals(
            listOf(
                "福贵怎样败掉家产",
                "福贵 他为什么跪在家珍面前",
            ),
            plan.parts,
        )
    }

    @Test
    fun keepsClauseThatNamesAnotherSubject() {
        val plan = KnowledgeContextualQueryPlanner.plan(
            question = "乔峰为何改姓，阿朱怎样称呼他？",
            subjects = listOf("乔峰", "阿朱"),
        )

        assertEquals(
            listOf("乔峰为何改姓", "阿朱怎样称呼他"),
            plan.parts,
        )
    }

    @Test
    fun leavesQuestionUnchangedWithoutKnownSubjects() {
        val plan = KnowledgeContextualQueryPlanner.plan(
            question = "谁阻拦丈夫换磁铁，又拿什么换了磁铁？",
            subjects = emptyList(),
        )

        assertEquals(listOf("谁阻拦丈夫换磁铁，又拿什么换了磁铁？"), plan.parts)
    }
}
