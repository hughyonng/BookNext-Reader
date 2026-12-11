package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeEventCoveragePolicyTest {
    @Test
    fun flagsLongNarrativeTailAfterLastEvent() {
        val prefix = "许秀云接过密信并决定暂时离开村里。"
        val tail = buildString {
            append("众人沿着山路走了很久，四周只有风声和树影。".repeat(100))
            append("颜少春忽然发现密信上的印记。")
            append("他终于认出那是郑家的旧印。")
            append("许茂得知消息后决定返回。")
            append("大家开始商量下一步该怎么办。")
        }
        val source = prefix + tail
        val eventEnd = prefix.length

        val decision = KnowledgeEventCoveragePolicy.evaluate(
            source = source,
            events = listOf(
                KnowledgeEvidenceCandidate(
                    quote = prefix,
                    text = "许秀云决定离开",
                    charStart = 0,
                    charEnd = eventEnd.toLong(),
                ),
            ),
        )

        assertFalse(decision.covered)
        assertEquals(eventEnd, decision.lastEventEnd)
        assertTrue(decision.tailChars >= 2_000)
        assertTrue(decision.narrativeSignalSentenceIds.size >= 3)
        assertNotNull(decision.reason)
    }

    @Test
    fun acceptsLongTailWhenItContainsOnlySceneryAndActions() {
        val prefix = "许秀云把密信收好。"
        val scenery = buildString {
            append("山谷里的雾气慢慢升起来。".repeat(100))
            append("两个人沿着石阶继续向前走。".repeat(80))
            append("夜风吹动树叶，灯火在远处摇晃。".repeat(80))
        }

        val decision = KnowledgeEventCoveragePolicy.evaluate(
            source = prefix + scenery,
            events = listOf(
                KnowledgeEvidenceCandidate(
                    quote = prefix,
                    charStart = 0,
                    charEnd = prefix.length.toLong(),
                ),
            ),
        )

        assertTrue(decision.toString(), decision.covered)
        assertTrue(decision.tailChars >= 2_000)
        assertTrue(decision.narrativeSignalSentenceIds.isEmpty())
    }

    @Test
    fun acceptsShortNarrativeGap() {
        val prefix = "许秀云收好密信。"
        val shortTail = "颜少春发现信上有一处旧印。他终于认出这是郑家的印记。"

        val decision = KnowledgeEventCoveragePolicy.evaluate(
            source = prefix + shortTail,
            events = listOf(
                KnowledgeEvidenceCandidate(
                    quote = prefix,
                    charStart = 0,
                    charEnd = prefix.length.toLong(),
                ),
            ),
        )

        assertTrue(decision.covered)
        assertTrue(decision.tailChars < 2_000)
    }

    @Test
    fun acceptsNarrativeTailWhenEventEvidenceReachesNearTheEnd() {
        val source = buildString {
            append("许秀云沿着长街走了很久。".repeat(80))
            append("她最终找到颜少春，并把密信交给他。")
        }
        val lastSentence = KnowledgeSentenceIndex.split(source).last()

        val decision = KnowledgeEventCoveragePolicy.evaluate(
            source = source,
            events = listOf(
                KnowledgeEvidenceCandidate(
                    quote = lastSentence.text,
                    charStart = lastSentence.start.toLong(),
                    charEnd = lastSentence.end.toLong(),
                ),
            ),
        )

        assertTrue(decision.covered)
        assertEquals(0, decision.tailSentenceCount)
    }

    @Test
    fun flagsExplicitNoEventsWhenLongNarrativeTailRemains() {
        val source = buildString {
            append("山谷里的雾气升起来。".repeat(240))
            append("颜少春发现密信上的旧印。")
            append("他终于认出这是郑家的印记。")
            append("许茂得知消息后决定返回。")
            append("众人开始商量如何应对。")
        }

        val decision = KnowledgeEventCoveragePolicy.evaluate(
            source = source,
            events = emptyList(),
            explicitEmpty = true,
        )

        assertFalse(decision.covered)
        assertTrue(decision.explicitEmpty)
        assertTrue(decision.reason.orEmpty().contains("显式声明无事件"))
    }
}
