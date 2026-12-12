package com.booknext.app.ai.access

import com.booknext.app.ai.AiSource
import com.booknext.app.ai.BookAiPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiAccessGateTest {
    private val gate = AiAccessGate()

    @Test
    fun offBookBlocksEvenLocalRead() {
        val result = gate.checkRequest(request(policy = BookAiPolicy.OFF, source = AiSource.LOCAL))

        assertFalse(result.allowed)
        assertEquals(AiAccessCode.BOOK_AI_OFF, result.code)
    }

    @Test
    fun localOnlyAllowsLocalButBlocksCloudBookData() {
        val local = gate.checkRequest(request(policy = BookAiPolicy.LOCAL_ONLY, source = AiSource.LOCAL))
        val cloud = gate.checkRequest(request(policy = BookAiPolicy.LOCAL_ONLY, source = AiSource.CLOUD))

        assertTrue(local.allowed)
        assertFalse(cloud.allowed)
        assertEquals(AiAccessCode.CLOUD_BLOCKED_LOCAL_ONLY, cloud.code)
    }

    @Test
    fun t3IsAlwaysLocalOnly() {
        val cloud = gate.checkRequest(request(source = AiSource.CLOUD, tier = EgressTier.T3))
        val local = gate.checkRequest(request(source = AiSource.LOCAL, tier = EgressTier.T3))

        assertFalse(cloud.allowed)
        assertEquals(AiAccessCode.CLOUD_NOTE_BLOCKED, cloud.code)
        assertTrue(local.allowed)
    }

    @Test
    fun spoilerGuardRejectsChapterPastProgress() {
        val blocked = gate.checkRequest(
            request(requestedChapter = 6, maxVisible = 5, guard = true),
        )
        val unguarded = gate.checkRequest(
            request(requestedChapter = 6, maxVisible = 5, guard = false),
        )

        assertEquals(AiAccessCode.CHAPTER_NOT_VISIBLE, blocked.code)
        assertTrue(unguarded.allowed)
    }

    @Test
    fun mutationsAreNeverInferredFromContext() {
        val notRequested = gate.checkRequest(
            request(risk = ToolRisk.SAFE_MUTATION, explicit = false),
        )
        val requested = gate.checkRequest(
            request(risk = ToolRisk.SAFE_MUTATION, explicit = true),
        )
        val approved = gate.checkRequest(
            request(risk = ToolRisk.SAFE_MUTATION, explicit = true, approved = true),
        )

        assertEquals(AiAccessCode.WRITE_NOT_EXPLICIT, notRequested.code)
        assertEquals(AiAccessDecision.REQUIRE_CONFIRM, requested.decision)
        assertTrue(approved.allowed)
    }

    @Test
    fun contaminatedSessionRequiresConfirmationForWrites() {
        val result = gate.checkRequest(
            request(
                risk = ToolRisk.SAFE_MUTATION,
                explicit = true,
                contaminated = true,
            ),
        )

        assertEquals(AiAccessDecision.REQUIRE_CONFIRM, result.decision)
        assertEquals(AiAccessCode.WRITE_REQUIRES_CONFIRM, result.code)
    }

    @Test
    fun resultCannotEscalateDeclaredEgressTier() {
        val base = request(tier = EgressTier.T1)
        val result = gate.checkToolResult(base, EgressTier.T2)

        assertFalse(result.allowed)
        assertEquals(AiAccessCode.EGRESS_MISMATCH, result.code)
    }

    private fun request(
        source: AiSource = AiSource.CLOUD,
        policy: BookAiPolicy = BookAiPolicy.FOLLOW_GLOBAL,
        tier: EgressTier = EgressTier.T2,
        risk: ToolRisk = ToolRisk.READ_ONLY,
        requestedChapter: Int? = 5,
        maxVisible: Int = 5,
        guard: Boolean = true,
        contaminated: Boolean = false,
        explicit: Boolean = false,
        approved: Boolean = false,
    ) = AiAccessRequest(
        source = source,
        bookPolicy = policy,
        guardEnabled = guard,
        maxVisibleChapterIndex = maxVisible,
        egressTier = tier,
        toolRisk = risk,
        requestedChapterIndex = requestedChapter,
        sessionContaminated = contaminated,
        explicitMutationRequest = explicit,
        userApproved = approved,
        bookId = "book",
    )
}
