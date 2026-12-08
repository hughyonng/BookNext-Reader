package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeSummaryPolicyTest {
    @Test
    fun repeatedDecodeCharactersAreCollapsed() {
        assertEquals(
            "许秀云心里茫然，对未来重担忧。",
            KnowledgeSummaryPolicy.sanitize("许秀云心里茫茫茫然，对未来重重重担忧。"),
        )
    }

    @Test
    fun excessivelyLongSummaryIsCutAtSentenceBoundary() {
        val raw = "第一句介绍人物。" + "这是很长的补充描述。".repeat(40)
        val result = KnowledgeSummaryPolicy.sanitize(raw)
        assertTrue(result.length <= 220)
        assertTrue(result.endsWith("。") || result.endsWith("…"))
    }

    @Test
    fun tooShortSummaryIsRejected() {
        assertEquals("", KnowledgeSummaryPolicy.sanitize("一句话。"))
    }

    @Test
    fun modelScaffoldingAndSummaryTagsAreRemoved() {
        assertEquals(
            "四姑娘回忆合作社劳动和回屋后的经历。",
            KnowledgeSummaryPolicy.sanitize("00~50字摘要>四姑娘回忆合作社劳动和回屋后的经历。"),
        )
        assertEquals(
            "罗兰决定前往边陲镇查看情况。",
            KnowledgeSummaryPolicy.sanitize("<CH><SUMMARY>罗兰决定前往边陲镇查看情况。</SUMMARY></CH>"),
        )
    }
}
