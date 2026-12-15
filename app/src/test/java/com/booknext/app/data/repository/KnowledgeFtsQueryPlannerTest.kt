package com.booknext.app.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeFtsQueryPlannerTest {
    @Test
    fun twoQuestionClausesUseConditionAndSharedDepthBudget() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "鹿兆鹏去了哪里，后来白灵又怎样找到他？",
            depth = 32,
            resultLimit = 8,
        )

        assertEquals(KnowledgeFtsPlanKind.COMPOUND, plan.kind)
        assertEquals(2, plan.conditions.size)
        assertEquals(32, plan.candidateDepth)
        assertEquals(
            listOf(12, 12),
            plan.branches.filter { it.role == KnowledgeFtsBranchRole.CONDITION }.map { it.limit },
        )
        assertEquals(
            listOf(24, 24),
            plan.branches.filter { it.role == KnowledgeFtsBranchRole.ANCHOR }.map { it.limit },
        )
        assertEquals(8, plan.branches.single { it.role == KnowledgeFtsBranchRole.PRIMARY }.limit)
        assertFalse(
            plan.branches.single { it.role == KnowledgeFtsBranchRole.PRIMARY }
                .matchExpression.contains(" AND "),
        )
        assertTrue(plan.requireDistinctChapters)
    }

    @Test
    fun threeQuestionClausesGetThreeEqualConditionBranches() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "何县长怎样解释民众当家，组建民团的指令和枪由谁负责，田福贤做了什么？",
            depth = 32,
            resultLimit = 8,
        )

        assertEquals(KnowledgeFtsPlanKind.COMPOUND, plan.kind)
        assertEquals(3, plan.conditions.size)
        assertEquals(
            listOf(8, 8, 8),
            plan.branches.filter { it.role == KnowledgeFtsBranchRole.CONDITION }.map { it.limit },
        )
        assertEquals(
            listOf(24, 24, 24),
            plan.branches.filter { it.role == KnowledgeFtsBranchRole.ANCHOR }.map { it.limit },
        )
        assertEquals(8, plan.branches.single { it.role == KnowledgeFtsBranchRole.PRIMARY }.limit)
        assertEquals(32, plan.candidateDepth)
    }

    @Test
    fun contextClauseDoesNotCreateAFalseCondition() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "赵钱孙向小娟道谢后，徐长老等人列举了哪些到场人物？",
            depth = 32,
            resultLimit = 8,
        )

        assertEquals(KnowledgeFtsPlanKind.SINGLE, plan.kind)
        assertEquals(1, plan.conditions.size)
        assertEquals(32, plan.branches.single { it.role == KnowledgeFtsBranchRole.PRIMARY }.limit)
    }

    @Test
    fun sharedPrefixStaysInPrimaryInsteadOfFilteringEveryCondition() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "关于桐原先生，西本太太当时怎样回答，她身上又有哪些反常？",
            depth = 32,
            resultLimit = 8,
        )

        assertEquals(
            listOf("西本太太当时怎样回答", "她身上又有哪些反常"),
            plan.conditions.map { it.text },
        )
        assertEquals(
            "关于桐原先生，西本太太当时怎样回答，她身上又有哪些反常？",
            plan.branches.single { it.role == KnowledgeFtsBranchRole.PRIMARY }.queryText,
        )
    }

    @Test
    fun compoundBranchInheritsSubjectAndDropsChapterMetadata() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》中，乔峰在第19章做了什么，后来在第21章又去了哪里？",
            depth = 32,
            resultLimit = 8,
            chapterNumberIndex = mapOf(19 to 20, 21 to 22),
        )

        assertEquals(
            listOf("乔峰做了什么", "乔峰 去了哪里"),
            plan.branches.filter { it.role == KnowledgeFtsBranchRole.CONDITION }.map { it.queryText },
        )
        assertEquals(
            listOf("乔峰", "乔峰"),
            plan.conditions.map { condition ->
                plan.branches.single {
                    it.role == KnowledgeFtsBranchRole.CONDITION && it.conditionIndex == condition.index
                }.coreAnchors.first()
            },
        )
        assertEquals(
            listOf(20, 22),
            plan.branches.filter { it.role == KnowledgeFtsBranchRole.CONDITION }
                .map { it.fixedChapterIndex },
        )
    }

    @Test
    fun compoundSecondQuestionReusesLeadingSubject() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》第14章中，王语嫣发现了什么，并谈了什么？",
            depth = 32,
            resultLimit = 8,
            chapterNumberIndex = mapOf(14 to 15),
        )

        assertEquals(
            listOf("王语嫣发现了什么", "王语嫣 谈了什么"),
            plan.branches.filter { it.role == KnowledgeFtsBranchRole.CONDITION }.map { it.queryText },
        )
        assertTrue(
            plan.branches.filter { it.role == KnowledgeFtsBranchRole.CONDITION }
                .all { it.fixedChapterIndex == 15 },
        )
    }

    @Test
    fun bookTitlePreambleIsRemovedFromPrimarySearchExpression() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《白夜行》一成发现了什么？",
            depth = 32,
            resultLimit = 8,
        )

        val primary = plan.branches.single { it.role == KnowledgeFtsBranchRole.PRIMARY }
        assertFalse(primary.matchExpression.contains("\"白夜\""))
        assertFalse(primary.matchExpression.contains("\"夜行\""))
        assertTrue(primary.matchExpression.contains("\"一成\""))
    }

    @Test
    fun relationQuestionAddsContiguousSubjectPhraseBranch() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》中，游坦之和游驹是什么关系？",
            depth = 32,
            resultLimit = 8,
        )

        assertTrue(
            plan.branches.any { branch ->
                branch.matchExpression.contains("\"游坦 坦之\"") &&
                    branch.matchExpression.contains("\"游驹\"") &&
                    branch.matchExpression.contains("\"妻子\"") &&
                    branch.matchExpression.contains("\"父亲\"") &&
                    branch.matchExpression.contains(" AND ")
            },
        )
    }

    @Test
    fun relationQuestionAddsNearProximityBranch() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》中，玄苦大师和萧峰是什么关系？",
            depth = 32,
            resultLimit = 8,
        )

        assertTrue(
            plan.branches.any { branch ->
                branch.role == KnowledgeFtsBranchRole.PROXIMITY &&
                    branch.id == "anchor-proximity-0" &&
                    branch.matchExpression.startsWith("NEAR(") &&
                    branch.matchExpression.contains("\"玄苦 苦大 大师\"") &&
                    branch.matchExpression.contains("\"萧峰\"") &&
                    branch.matchExpression.contains("\"师父\"")
            },
        )
    }

    @Test
    fun aliasQuestionAddsSubjectAndAliasCueBranch() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《白夜行》中，雪穗的本名是什么？",
            depth = 32,
            resultLimit = 8,
        )

        assertTrue(
            plan.branches.any { branch ->
                branch.matchExpression.contains("\"雪穗\"") &&
                    branch.matchExpression.contains("\"本名\"") &&
                    branch.matchExpression.contains("\"学名\"") &&
                    branch.matchExpression.contains(" AND ")
            },
        )
    }

    @Test
    fun renameQuestionAddsFocusedRenameCueBranch() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》中，乔峰后来改称什么名字？",
            depth = 32,
            resultLimit = 8,
        )

        assertTrue(
            plan.branches.any { branch ->
                branch.id == "anchor-alias-0" &&
                    branch.role == KnowledgeFtsBranchRole.ANCHOR &&
                    branch.matchExpression.contains("\"乔峰\"") &&
                    branch.matchExpression.contains("\"自称\"") &&
                    branch.matchExpression.contains("\"改称\"") &&
                    !branch.matchExpression.contains("\"称号\"")
            },
        )
    }

    @Test
    fun renameQuestionAddsSubjectCueProximityBranch() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》中，乔峰后来改称什么名字？",
            depth = 32,
            resultLimit = 8,
        )

        assertTrue(
            plan.branches.any { branch ->
                branch.id == "anchor-alias-near-0" &&
                    branch.role == KnowledgeFtsBranchRole.PROXIMITY &&
                    branch.matchExpression.contains("NEAR(\"乔峰\" \"自称\", 32)") &&
                    branch.matchExpression.contains("NEAR(\"乔峰\" \"改称\", 32)")
            },
        )
    }

    @Test
    fun compoundSecondConditionUsesContiguousInheritedSubjectPhrase() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "王语嫣谈了什么，并发现了什么？",
            depth = 32,
            resultLimit = 8,
        )

        assertTrue(
            plan.branches.any { branch ->
                branch.conditionIndex == 1 &&
                    branch.matchExpression.contains("\"王语 语嫣\"")
            },
        )
    }

    @Test
    fun unconstrainedWhyQuestionDoesNotAddSubjectOnlyAnchorBranch() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》中，阿朱为什么虽不善饮酒仍陪萧峰喝几杯？",
            depth = 32,
            resultLimit = 8,
        )

        assertTrue(plan.branches.none { it.role == KnowledgeFtsBranchRole.ANCHOR })
    }

    @Test
    fun genericActionQuestionsAddFocusedSubjectCueBranch() {
        val dialogue = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》第50章中，萧峰谈了什么，并去了哪里？",
            depth = 32,
            resultLimit = 8,
            chapterNumberIndex = mapOf(50 to 51),
        )
        val change = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》第42章中，虚竹经历了什么变化，并做了什么？",
            depth = 32,
            resultLimit = 8,
            chapterNumberIndex = mapOf(42 to 43),
        )
        val conflict = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》第50章中，萧峰发生了什么冲突，并谈了什么？",
            depth = 32,
            resultLimit = 8,
            chapterNumberIndex = mapOf(50 to 51),
        )
        val motion = KnowledgeFtsQueryPlanner.plan(
            query = "在《百年孤独》第12节中，奥雷里亚诺上校去了哪里，并做了什么？",
            depth = 32,
            resultLimit = 8,
            chapterNumberIndex = mapOf(12 to 13),
        )

        val dialogueAction = dialogue.branches.first {
            it.role == KnowledgeFtsBranchRole.ACTION && it.conditionIndex == 0
        }
        assertEquals(51, dialogueAction.fixedChapterIndex)
        assertTrue(dialogueAction.matchExpression.contains("\"萧峰\""))
        assertTrue(dialogueAction.matchExpression.contains("\"说道\""))
        assertTrue(dialogueAction.matchExpression.contains("\"萧峰 峰道\""))

        assertTrue(
            change.branches.first {
                it.role == KnowledgeFtsBranchRole.ACTION && it.conditionIndex == 0
            }
                .matchExpression.contains("\"变成\""),
        )
        assertTrue(
            conflict.branches.first {
                it.role == KnowledgeFtsBranchRole.ACTION && it.conditionIndex == 0
            }
                .matchExpression.contains("\"双掌\""),
        )
        assertTrue(
            motion.branches.first {
                it.role == KnowledgeFtsBranchRole.ACTION && it.conditionIndex == 0
            }
                .matchExpression.contains("\"走进\""),
        )
    }

    @Test
    fun quotedQueryUsesShortQuotePlan() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "请定位原文“可我这个平常只有咳嗽”，补全这句话并标明出处。",
            depth = 32,
            resultLimit = 8,
        )

        assertEquals(KnowledgeFtsPlanKind.SHORT_QUOTE, plan.kind)
    }

    @Test
    fun aliasBranchesStayInsidePublicDepth() {
        val aliasPlan = KnowledgeAliasQueryPlan(
            original = "萧峰为什么离开？",
            branches = listOf(
                KnowledgeAliasBranch("乔峰为什么离开？", "乔峰", "萧峰", "entity-qiao"),
                KnowledgeAliasBranch("萧峰为什么离开？", "萧远山", "萧峰", "entity-qiao"),
            ),
            matchedEntityIds = setOf("entity-qiao"),
            acceptedAliases = listOf("乔峰", "萧远山"),
            rejections = emptyList(),
        )
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "萧峰为什么离开？",
            depth = 32,
            resultLimit = 8,
            mode = KnowledgeFtsMode.ALIAS,
            aliasPlan = aliasPlan,
        )

        assertTrue(plan.expanded)
        assertEquals(2, plan.branches.count { it.role == KnowledgeFtsBranchRole.ALIAS })
        assertEquals(32, plan.candidateDepth)
        assertTrue(plan.branches.filter { it.role == KnowledgeFtsBranchRole.ALIAS }.all { it.limit == 4 })
    }
}
