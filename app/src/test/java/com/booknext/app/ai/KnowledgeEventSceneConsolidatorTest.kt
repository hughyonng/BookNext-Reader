package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class KnowledgeEventSceneConsolidatorTest {
    @Test
    fun mergesAdjacentFragmentsOfTheSameOutcome() {
        val events = listOf(
            event(
                start = 0,
                end = 20,
                text = "谭公发现谭婆已经死亡",
                participants = listOf("谭公", "谭婆"),
            ),
            event(
                start = 22,
                end = 42,
                text = "谭公确认谭婆没有呼吸",
                participants = listOf("谭公", "谭婆"),
            ),
            event(
                start = 44,
                end = 65,
                text = "谭公抱尸气绝身亡",
                participants = listOf("谭公", "谭婆"),
            ),
        )

        val result = KnowledgeEventSceneConsolidator.consolidate(events)

        assertEquals(1, result.size)
        assertEquals(setOf("谭公", "谭婆"), result.single().participants.toSet())
    }

    @Test
    fun keepsDifferentOutcomesSeparate() {
        val events = listOf(
            event(
                start = 0,
                end = 20,
                text = "乔峰杀死单仲山",
                participants = listOf("乔峰", "单仲山"),
            ),
            event(
                start = 22,
                end = 42,
                text = "乔峰得知带头大哥身份",
                participants = listOf("乔峰", "单仲山"),
            ),
        )

        assertEquals(2, KnowledgeEventSceneConsolidator.consolidate(events).size)
    }

    @Test
    fun keepsDistinctNumberedCluesSeparate() {
        val events = listOf(
            event(
                start = 0,
                end = 20,
                text = "发现第1条重要线索",
                participants = listOf("甲", "乙"),
            ),
            event(
                start = 22,
                end = 42,
                text = "发现第2条重要线索",
                participants = listOf("甲", "乙"),
            ),
        )

        assertEquals(2, KnowledgeEventSceneConsolidator.consolidate(events).size)
    }

    private fun event(
        start: Int,
        end: Int,
        text: String,
        participants: List<String>,
    ) = KnowledgeEvidenceCandidate(
        quote = text,
        text = text,
        participants = participants,
        eventType = "state_change",
        charStart = start.toLong(),
        charEnd = end.toLong(),
    )
}
