package com.booknext.app.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 固定返回一次结果的假生成器；名字和其他测试文件的假生成器区分开，避免同包重名冲突（同 ChapterExtractorTest 的注释）。 */
private class FakeLayerGenerator(
    override val label: String = "fake",
    override val cacheTag: String = "fake/1",
    private val failed: Boolean = false,
    private val text: String = "",
) : TextGenerator {
    var callCount = 0
    var lastMessages: List<ChatMessage>? = null
    var lastTemperature: Double? = null
    override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = flow {
        callCount++
        lastMessages = messages
        lastTemperature = temperature
        if (text.isNotEmpty()) emit(AiChunk.Text(text))
        emit(if (failed) AiChunk.Failed("出错了", text.isNotEmpty()) else AiChunk.Done)
    }
}

/** B5：一层的若干条逐章摘要综合成一条分层摘要——只打一次调用，不像 B2 那样重试。 */
class LayerSummarizerTest {

    @Test fun summarizeReturnsCleanedText() = runBlocking {
        val gen = FakeLayerGenerator(text = "**这一层**讲述了主角的成长。")
        val r = LayerSummarizer.summarize(gen, "书名", "作者", "第1~30章", listOf("第1章" to "摘要一"))
        assertFalse(r.failed)
        assertEquals("这一层讲述了主角的成长。", r.summary)
        assertEquals(1, gen.callCount)
    }

    @Test fun summarizeOnCallFailureReportsFailed() = runBlocking {
        val gen = FakeLayerGenerator(failed = true)
        val r = LayerSummarizer.summarize(gen, "", "", "第1~30章", listOf("第1章" to "摘要一"))
        assertTrue(r.failed)
        assertEquals("", r.summary)
    }

    @Test fun summarizeOnEmptyChapterSummariesSkipsCallEntirely() = runBlocking {
        val gen = FakeLayerGenerator(text = "不应该被看到")
        val r = LayerSummarizer.summarize(gen, "", "", "第1~30章", emptyList())
        assertEquals(0, gen.callCount)
        assertFalse(r.failed)
        assertEquals("", r.summary)
    }

    @Test fun summarizeUsesLayerTemperature() = runBlocking {
        val gen = FakeLayerGenerator(text = "摘要")
        LayerSummarizer.summarize(gen, "", "", "第1~30章", listOf("第1章" to "摘要一"))
        assertEquals(LayerSummarizer.TEMPERATURE, gen.lastTemperature)
        assertEquals(0.3, LayerSummarizer.TEMPERATURE, 1e-9)
    }

    @Test fun summarizePassesRangeLabelAndSummariesIntoPrompt() = runBlocking {
        val gen = FakeLayerGenerator(text = "摘要")
        LayerSummarizer.summarize(gen, "凡人修仙传", "忘语", "第1~30章", listOf("第1章" to "韩立出场", "第2章" to "七玄门考核"))
        val user = gen.lastMessages!!.last().content
        assertTrue(user.contains("凡人修仙传"))
        assertTrue(user.contains("第1~30章"))
        assertTrue(user.contains("韩立出场"))
        assertTrue(user.contains("七玄门考核"))
    }

    @Test fun featureConstantMatchesPlanName() {
        assertEquals("layer_summarize", LayerSummarizer.FEATURE)
    }
}

/** B5：[LayerPrompts] 的纯函数部分——去装饰、拼提示词。 */
class LayerPromptsTest {

    @Test fun parseStripsMarkdownBold() {
        assertEquals("这是重点", LayerPrompts.parse("**这是重点**"))
    }

    @Test fun parseStripsLeadingBullet() {
        assertEquals("第一条", LayerPrompts.parse("- 第一条"))
        assertEquals("第二条", LayerPrompts.parse("• 第二条"))
    }

    @Test fun parseStripsWrappingQuotes() {
        assertEquals("这是摘要", LayerPrompts.parse("“这是摘要”"))
        assertEquals("这是摘要", LayerPrompts.parse("\"这是摘要\""))
    }

    @Test fun parseTrimsWhitespace() {
        assertEquals("摘要正文", LayerPrompts.parse("  \n摘要正文\n  "))
    }

    @Test fun parseOnPlainTextIsUnchanged() {
        assertEquals("这一层讲了很多事情。", LayerPrompts.parse("这一层讲了很多事情。"))
    }

    @Test fun messagesIncludeAllChapterLabelsInOrder() {
        val messages = LayerPrompts.messages("书名", "作者", "第1~30章", listOf("第1章" to "摘要一", "第2章" to "摘要二"))
        assertEquals(2, messages.size)
        assertEquals("system", messages[0].role)
        val user = messages[1].content
        assertTrue(user.indexOf("摘要一") < user.indexOf("摘要二")) // 顺序不能打乱
    }

    @Test fun messagesOmitBlankTitleAndAuthorLines() {
        val messages = LayerPrompts.messages("", "", "第1~30章", listOf("第1章" to "摘要一"))
        val user = messages[1].content
        assertFalse(user.contains("书名："))
        assertFalse(user.contains("作者："))
    }
}
