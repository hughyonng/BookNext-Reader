package com.booknext.app.data.repository

import com.booknext.app.ai.KnowledgeChapterSourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeFtsCoverageMergerTest {
    @Test
    fun bestQualifiedCandidateForEachConditionEntersTopFive() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "白嘉轩怎样离开，鹿三为何回来？",
            depth = 32,
            resultLimit = 8,
        )
        val c0 = hit("c0", chapter = 2, original = "白嘉轩离开祠堂")
        val c1 = hit("c1", chapter = 3, original = "鹿三回到白家")
        val result = KnowledgeFtsCoverageMerger.merge(
            plan,
            listOf(
                branchHits(plan, KnowledgeFtsBranchRole.CONDITION, 0, listOf(c0)),
                branchHits(plan, KnowledgeFtsBranchRole.CONDITION, 1, listOf(c1)),
            ),
        )

        val topFive = result.candidates.take(5).map { it.passageId }
        assertTrue(topFive.contains("c0"))
        assertTrue(topFive.contains("c1"))
        assertEquals("c0", result.diagnostics.conditions[0].selectedPassageId)
        assertEquals("c1", result.diagnostics.conditions[1].selectedPassageId)
    }

    @Test
    fun compoundConditionsInterleaveMultipleEvidenceSlots() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "白嘉轩怎样离开，鹿三为何回来？",
            depth = 32,
            resultLimit = 8,
        )
        val first = (1..8).map { index ->
            hit("first-$index", chapter = index, original = "白嘉轩离开第${index}次")
        }
        val second = (1..4).map { index ->
            hit("second-$index", chapter = 10 + index, original = "鹿三回来第${index}次")
        }
        val result = KnowledgeFtsCoverageMerger.merge(
            plan,
            listOf(
                branchHits(plan, KnowledgeFtsBranchRole.CONDITION, 0, first),
                branchHits(plan, KnowledgeFtsBranchRole.ANCHOR, 0, first),
                branchHits(plan, KnowledgeFtsBranchRole.CONDITION, 1, second),
            ),
        )

        assertEquals(
            listOf(
                "first-1", "second-1",
                "first-2", "second-2",
                "first-3", "second-3",
                "first-4", "second-4",
            ),
            result.candidates.take(8).map { it.passageId },
        )
    }

    @Test
    fun unanchoredBranchHitDoesNotClaimConditionCoverage() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "白嘉轩怎样离开，鹿三为何回来？",
            depth = 32,
        )
        val noise = hit("noise", chapter = 1, original = "完全无关的段落")
        val result = KnowledgeFtsCoverageMerger.merge(
            plan,
            listOf(branchHits(plan, KnowledgeFtsBranchRole.CONDITION, 0, listOf(noise))),
        )

        assertNull(result.diagnostics.conditions[0].selectedPassageId)
        assertFalse(result.candidates.any { it.passageId == "noise" })
    }

    @Test
    fun conditionReservationPrefersTheCandidateMatchingMoreAnchors() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "白嘉轩怎样离开，鹿三为何回来？",
            depth = 32,
        )
        val weak = hit("weak", chapter = 1, original = "白嘉轩")
        val strong = hit("strong", chapter = 2, original = "白嘉轩离开")
        val result = KnowledgeFtsCoverageMerger.merge(
            plan,
            listOf(branchHits(plan, KnowledgeFtsBranchRole.CONDITION, 0, listOf(weak, strong))),
        )

        assertEquals("strong", result.diagnostics.conditions[0].selectedPassageId)
    }

    @Test
    fun actionBranchEvidenceIsReservedBeforeSubjectOnlyNoise() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》第50章中，萧峰谈了什么，并发生了什么冲突？",
            depth = 32,
            resultLimit = 8,
            chapterNumberIndex = mapOf(50 to 51),
        )
        val noise0 = hit("noise0", chapter = 51, original = "萧峰")
            .copy(charStart = 0, charEnd = 2)
        val gold0 = hit("gold0", chapter = 51, original = "萧峰道：退兵")
            .copy(charStart = 10, charEnd = 17)
        val noise1 = hit("noise1", chapter = 51, original = "萧峰独自站着")
            .copy(charStart = 20, charEnd = 26)
        val gold1 = hit("gold1", chapter = 51, original = "萧峰双掌骤发")
            .copy(charStart = 30, charEnd = 36)
        val result = KnowledgeFtsCoverageMerger.merge(
            plan,
            listOf(
                branchHits(plan, KnowledgeFtsBranchRole.CONDITION, 0, listOf(noise0)),
                branchHits(plan, KnowledgeFtsBranchRole.ANCHOR, 0, listOf(noise0, gold0)),
                branchHits(plan, KnowledgeFtsBranchRole.ACTION, 0, listOf(gold0)),
                branchHits(plan, KnowledgeFtsBranchRole.CONDITION, 1, listOf(noise1)),
                branchHits(plan, KnowledgeFtsBranchRole.ANCHOR, 1, listOf(noise1, gold1)),
                branchHits(plan, KnowledgeFtsBranchRole.ACTION, 1, listOf(gold1)),
            ),
        )

        val top = result.candidates.take(8).map { it.passageId }
        assertTrue(top.contains("gold0"))
        assertTrue(top.contains("gold1"))
        assertEquals("gold0", result.diagnostics.conditions[0].selectedPassageId)
        assertEquals("gold1", result.diagnostics.conditions[1].selectedPassageId)
    }

    @Test
    fun sharedPassageCanSatisfyBothConditionsAndIsReturnedOnce() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "白嘉轩怎样离开，鹿三为何回来？",
            depth = 32,
        )
        val shared = hit("shared", chapter = 2, original = "白嘉轩离开后，鹿三回到家里")
        val result = KnowledgeFtsCoverageMerger.merge(
            plan,
            listOf(
                branchHits(plan, KnowledgeFtsBranchRole.CONDITION, 0, listOf(shared)),
                branchHits(plan, KnowledgeFtsBranchRole.CONDITION, 1, listOf(shared)),
            ),
        )

        assertEquals(1, result.candidates.count { it.passageId == "shared" })
        assertEquals("shared", result.diagnostics.conditions[0].selectedPassageId)
        assertEquals("shared", result.diagnostics.conditions[1].selectedPassageId)
    }

    @Test
    fun crossChapterConditionPrefersAnotherChapter() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "白嘉轩怎样离开，鹿三后来分别回来？",
            depth = 32,
        )
        val c0 = hit("c0", chapter = 2, original = "白嘉轩离开祠堂")
        val c1Same = hit("c1-same", chapter = 2, original = "鹿三回到白家")
        val c1Other = hit("c1-other", chapter = 4, original = "鹿三又回到白家")
        val result = KnowledgeFtsCoverageMerger.merge(
            plan,
            listOf(
                branchHits(plan, KnowledgeFtsBranchRole.CONDITION, 0, listOf(c0)),
                branchHits(plan, KnowledgeFtsBranchRole.CONDITION, 1, listOf(c1Same, c1Other)),
            ),
        )

        assertEquals("c1-other", result.diagnostics.conditions[1].selectedPassageId)
    }

    @Test
    fun mergedPoolFitsDepthAndIsDeterministic() {
        val plan = KnowledgeFtsQueryPlanner.plan("白嘉轩怎样离开？", depth = 32)
        val hits = (1..50).map { hit("p$it", chapter = it, original = "白嘉轩 $it") }
        val input = listOf(branchHits(plan, KnowledgeFtsBranchRole.PRIMARY, null, hits))

        val first = KnowledgeFtsCoverageMerger.merge(plan, input)
        val second = KnowledgeFtsCoverageMerger.merge(plan, input)

        assertEquals(32, first.candidates.size)
        assertEquals(first.candidates.map { it.passageId }, second.candidates.map { it.passageId })
        assertTrue(first.diagnostics.rawCandidateCount >= first.diagnostics.candidateCount)
    }

    @Test
    fun exactAliasCueOutranksEarlierSubjectMention() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《白夜行》中，雪穗的本名是什么？",
            depth = 32,
            resultLimit = 8,
        )
        val primary = plan.branches.single { it.role == KnowledgeFtsBranchRole.PRIMARY }
        val noise = hit("noise", chapter = 1, original = "雪穗走进房间。")
        val gold = hit("gold", chapter = 1, original = "西本雪穗是她的本名。")

        val result = KnowledgeFtsCoverageMerger.merge(
            plan,
            listOf(KnowledgeFtsBranchHit(primary, listOf(noise, gold))),
        )

        assertEquals("gold", result.candidates.first().passageId)
    }

    @Test
    fun bothRelationSubjectsOutrankSingleSubjectMention() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》中，游坦之和游驹是什么关系？",
            depth = 32,
            resultLimit = 8,
        )
        val primary = plan.branches.single { it.role == KnowledgeFtsBranchRole.PRIMARY }
        val noise = hit("noise", chapter = 1, original = "游坦之独自练功。")
        val gold = hit("gold", chapter = 1, original = "游驹是游坦之的师弟。")

        val result = KnowledgeFtsCoverageMerger.merge(
            plan,
            listOf(KnowledgeFtsBranchHit(primary, listOf(noise, gold))),
        )

        assertEquals("gold", result.candidates.first().passageId)
    }

    @Test
    fun relationProximityRescuesGoldWithoutOutrankingTopAnchorEvidence() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》中，玄苦大师和萧峰是什么关系？",
            depth = 32,
            resultLimit = 8,
        )
        val anchor = plan.branches.single {
            it.role == KnowledgeFtsBranchRole.ANCHOR && it.id == "anchor-0"
        }
        val proximity = plan.branches.single { it.role == KnowledgeFtsBranchRole.PROXIMITY }
        val gold = hit("gold", chapter = 3, original = "萧峰的师父玄苦大师")
            .copy(charStart = 0, charEnd = 10)
        val anchorNoise = (1..20).map { index ->
            hit(
                "anchor-noise-$index",
                chapter = 1,
                original = "玄苦大师和萧峰第${index}次见面",
            ).copy(charStart = index * 100, charEnd = index * 100 + 20)
        }
        val proximityNoise = (1..3).map { index ->
            hit(
                "proximity-noise-$index",
                chapter = 2,
                original = "玄苦大师与萧峰的关联$index",
            ).copy(charStart = index * 100, charEnd = index * 100 + 20)
        }
        val result = KnowledgeFtsCoverageMerger.merge(
            plan,
            listOf(
                KnowledgeFtsBranchHit(anchor, anchorNoise + gold),
                KnowledgeFtsBranchHit(proximity, proximityNoise + gold),
            ),
        )

        assertTrue(result.candidates.take(8).any { it.passageId == "gold" })
    }

    @Test
    fun relationProximityDoesNotDisplaceRankOneAnchorEvidence() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》中，玄苦大师和萧峰是什么关系？",
            depth = 32,
            resultLimit = 8,
        )
        val anchor = plan.branches.single {
            it.role == KnowledgeFtsBranchRole.ANCHOR && it.id == "anchor-0"
        }
        val proximity = plan.branches.single { it.role == KnowledgeFtsBranchRole.PROXIMITY }
        val anchorGold = hit("anchor-gold", chapter = 1, original = "萧峰的师父玄苦大师")
        val proximityNoise = hit("proximity-noise", chapter = 2, original = "玄苦大师与萧峰同行")
            .copy(charStart = 50, charEnd = 70)
        val result = KnowledgeFtsCoverageMerger.merge(
            plan,
            listOf(
                KnowledgeFtsBranchHit(anchor, listOf(anchorGold)),
                KnowledgeFtsBranchHit(proximity, listOf(proximityNoise, anchorGold)),
            ),
        )

        assertEquals("anchor-gold", result.candidates.first().passageId)
    }

    @Test
    fun relationTopSlotsKeepAnchorLeaderThenProximityOrder() {
        val plan = KnowledgeFtsQueryPlanner.plan(
            query = "在《天龙八部》中，玄苦大师和萧峰是什么关系？",
            depth = 32,
            resultLimit = 8,
        )
        val anchor = plan.branches.single {
            it.role == KnowledgeFtsBranchRole.ANCHOR && it.id == "anchor-0"
        }
        val proximity = plan.branches.single { it.role == KnowledgeFtsBranchRole.PROXIMITY }
        val leader = hit("leader", chapter = 1, original = "玄苦大师和萧峰首次同场")
            .copy(charStart = 0, charEnd = 20)
        val anchorNoise = hit("anchor-noise", chapter = 1, original = "玄苦大师和萧峰第二次同场")
            .copy(charStart = 30, charEnd = 50)
        val proximityHits = (1..4).map { index ->
            hit("proximity-$index", chapter = 2, original = "玄苦大师与萧峰关系线索$index")
                .copy(charStart = index * 30, charEnd = index * 30 + 20)
        }
        val result = KnowledgeFtsCoverageMerger.merge(
            plan,
            listOf(
                KnowledgeFtsBranchHit(anchor, listOf(leader, anchorNoise)),
                KnowledgeFtsBranchHit(proximity, proximityHits),
            ),
        )

        assertEquals(
            listOf("leader", "proximity-1", "proximity-2", "proximity-3", "proximity-4"),
            result.candidates.take(5).map { it.passageId },
        )
    }

    @Test
    fun duplicateBranchOccurrencesDoNotOutrankBranchRankOne() {
        val condition0 = KnowledgeFtsBranchSpec(
            id = "condition-0",
            role = KnowledgeFtsBranchRole.CONDITION,
            queryText = "甲",
            matchExpression = "\"甲\"",
            limit = 12,
            conditionIndex = 0,
        )
        val condition1 = KnowledgeFtsBranchSpec(
            id = "condition-1",
            role = KnowledgeFtsBranchRole.CONDITION,
            queryText = "乙",
            matchExpression = "\"乙\"",
            limit = 12,
            conditionIndex = 1,
        )
        val plan = KnowledgeFtsQueryPlan(
            originalQuery = "甲和乙",
            kind = KnowledgeFtsPlanKind.COMPOUND,
            conditions = listOf(
                KnowledgeFtsConditionSpec(0, "甲", emptyList()),
                KnowledgeFtsConditionSpec(1, "乙", emptyList()),
            ),
            branches = listOf(condition0, condition1),
            candidateDepth = 32,
            resultLimit = 8,
            requireDistinctChapters = false,
            expanded = false,
        )
        val gold = hit("gold", chapter = 1, original = "甲")
        val noise = hit("noise", chapter = 2, original = "噪声")
        val first = (1..7).map { hit("first-$it", chapter = 3 + it, original = "甲 $it") }
        val second = (1..11).map { hit("second-$it", chapter = 20 + it, original = "乙 $it") }

        val result = KnowledgeFtsCoverageMerger.merge(
            plan,
            listOf(
                KnowledgeFtsBranchHit(condition0, listOf(gold) + first + noise),
                KnowledgeFtsBranchHit(condition1, second + noise),
            ),
        )

        assertEquals("gold", result.candidates.first().passageId)
    }

    private fun branchHits(
        plan: KnowledgeFtsQueryPlan,
        role: KnowledgeFtsBranchRole,
        conditionIndex: Int?,
        hits: List<KnowledgePassageStoredHit>,
    ): KnowledgeFtsBranchHit {
        val branch = plan.branches.first {
            it.role == role && it.conditionIndex == conditionIndex
        }
        return KnowledgeFtsBranchHit(branch, hits)
    }

    private fun hit(
        passageId: String,
        chapter: Int,
        original: String,
    ) = KnowledgePassageStoredHit(
        passageId = passageId,
        bookId = "book",
        stableChapterId = "chapter-$chapter",
        chapterIndex = chapter,
        chapterTitle = "第${chapter}章",
        sourceKind = KnowledgeChapterSourceKind.BODY,
        sourceHref = "chapter-$chapter.xhtml",
        charStart = 0,
        charEnd = original.length,
        score = 1.0,
        original = original,
        chapterLength = original.length + 100,
        chapterHash = "hash-$chapter",
    )
}
