package com.booknext.app.ui.reader.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D6～D7 重新设计（阶段三）：验证「对不上就重试一次，仍不行就标记待处理，绝不猜拆」这条
 * 硬约束在代码里真的成立——尤其是最后一条用例：两次都失败时结果必须是 Pending，不能凑出
 * 任何看起来"合理"的译文列表。这张清单里永远不会出现，也不应该出现任何类似旧实现
 * `BilingualSentence.align()` 的按比例硬拆逻辑。
 */
class SentenceTranslationTest {

    private val sentences = listOf("Hello.", "World.")

    @Test
    fun buildMessagesDelegatesToPromptsAndKeepsSentenceCount() {
        val msgs = SentenceTranslation.buildMessages("Hello. World.", sentences, "zh-CN")
        assertEquals(2, msgs.size)
        assertTrue(msgs[1].content.contains("<<<1>>>\nHello."))
        assertTrue(msgs[1].content.contains("<<<2>>>\nWorld."))
    }

    @Test
    fun retryMessagesRestateExpectedCount() {
        val msgs = SentenceTranslation.buildRetryMessages("Hello. World.", sentences, "zh-CN")
        assertTrue(msgs[0].content.contains("2 句"))
        assertTrue(msgs[0].content.contains("2 个"))
    }

    @Test
    fun firstAttemptAlignedUsesFirstResult() {
        val raw = "<<<1>>>\n你好。\n\n<<<2>>>\n世界。"
        val outcome = SentenceTranslation.finalize(raw, retryRaw = null, expectedCount = 2)
        assertEquals(SentenceTranslation.Outcome.Done(listOf("你好。", "世界。")), outcome)
    }

    @Test
    fun firstAttemptMisalignedButRetryAlignedUsesRetryResult() {
        val badFirst = "<<<1>>>\n只有一句"
        val goodRetry = "<<<1>>>\n你好。\n\n<<<2>>>\n世界。"
        val outcome = SentenceTranslation.finalize(badFirst, goodRetry, expectedCount = 2)
        assertEquals(SentenceTranslation.Outcome.Done(listOf("你好。", "世界。")), outcome)
    }

    @Test
    fun bothAttemptsMisalignedEndsUpPendingNeverGuessed() {
        val badFirst = "<<<1>>>\n只有一句"
        val badRetry = "<<<2>>>\n编号还是不对\n\n<<<1>>>\n顺序乱了"
        val outcome = SentenceTranslation.finalize(badFirst, badRetry, expectedCount = 2)
        assertEquals(SentenceTranslation.Outcome.Pending, outcome)
    }

    @Test
    fun noRetryAttemptedAndFirstFailsEndsUpPending() {
        val badFirst = "完全不符合格式的文本"
        val outcome = SentenceTranslation.finalize(badFirst, retryRaw = null, expectedCount = 2)
        assertEquals(SentenceTranslation.Outcome.Pending, outcome)
    }

    @Test
    fun validateReturnsNullOnCountMismatch() {
        assertNull(SentenceTranslation.validate("<<<1>>>\n只有一句", 2))
    }
}
