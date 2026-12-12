package com.booknext.app.ai.access

import com.booknext.app.ai.AiSource
import com.booknext.app.ai.BookAiPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class LegacyAskBookPolicyCompatibilityTest {
    private val gate = AiAccessGate()

    @Test
    fun accessGateMatchesExistingBookPolicyForContentReads() {
        val cases = listOf(
            BookAiPolicy.FOLLOW_GLOBAL to AiSource.CLOUD,
            BookAiPolicy.FOLLOW_GLOBAL to AiSource.LOCAL,
            BookAiPolicy.LOCAL_ONLY to AiSource.CLOUD,
            BookAiPolicy.LOCAL_ONLY to AiSource.LOCAL,
            BookAiPolicy.OFF to AiSource.CLOUD,
            BookAiPolicy.OFF to AiSource.LOCAL,
        )

        cases.forEach { (policy, source) ->
            val result = gate.checkRequest(
                AiAccessRequest(
                    source = source,
                    bookPolicy = policy,
                    guardEnabled = true,
                    maxVisibleChapterIndex = 5,
                    egressTier = EgressTier.T2,
                    requestedChapterIndex = 5,
                    bookId = "book",
                ),
            )
            assertEquals("$policy/$source", !policy.blocks(source), result.allowed)
        }
    }
}
