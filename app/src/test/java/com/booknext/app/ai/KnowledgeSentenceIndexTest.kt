package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class KnowledgeSentenceIndexTest {
    @Test
    fun splitsAtSentenceBoundariesAndKeepsExactOffsets() {
        val source = "甲在屋里等待消息。乙快步走进来！"
        val slices = KnowledgeSentenceIndex.split(source)
        assertEquals(listOf("甲在屋里等待消息。", "乙快步走进来！"), slices.map { it.text })
        slices.forEach {
            assertEquals(it.text, source.substring(it.start, it.end))
        }
    }

    @Test
    fun blankSourceHasNoSentenceCandidates() {
        assertEquals(emptyList<KnowledgeSentenceSlice>(), KnowledgeSentenceIndex.split("  \n "))
    }
}
