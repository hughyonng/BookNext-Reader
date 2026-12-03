package com.booknext.app.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 按调用次数（第几次调用）取对应的「失败与否 + 要发的文字」；文字非空时先发 Text 再发 Done/Failed */
// 名字特意和 RequestGatewayTest.kt 里的假生成器区分开：Kotlin 顶层类即使标了 private，
// JVM 上仍按包名生成类文件，同包两个文件各写一个同名 FakeGenerator 会被编译器判定重名冲突。
private class FakeChapterGenerator(
    override val label: String = "fake",
    override val cacheTag: String = "fake/1",
    private val responses: List<Pair<Boolean, String>>,
) : TextGenerator {
    var callCount = 0
    val materialsSeen = ArrayList<String>()
    val temperaturesSeen = ArrayList<Double?>()
    override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = flow {
        materialsSeen.add(messages.last().content)
        temperaturesSeen.add(temperature)
        val idx = callCount.coerceAtMost(responses.size - 1)
        callCount++
        val (failed, text) = responses[idx]
        if (text.isNotEmpty()) emit(AiChunk.Text(text))
        emit(if (failed) AiChunk.Failed("出错了", text.isNotEmpty()) else AiChunk.Done)
    }
}

/** B2：逐章一次调用提取——「调用成功但没抽到内容」才降材料量重试一次；调用本身失败不在这里重试 */
class ChapterExtractorTest {
    private val wellFormed = "SUMMARY: 摘要\nEVENT: 事件一\nCHARS: 韩立｜主角"

    @Test fun successfulFirstCallNeedsNoRetry() = runBlocking {
        val gen = FakeChapterGenerator(responses = listOf(false to wellFormed))
        val r = ChapterExtractor.extract(gen, "书名", "作者", "第一章", "随便一段原文")
        assertFalse(r.retried)
        assertFalse(r.failed)
        assertEquals("摘要", r.extraction.summary)
        assertEquals(1, gen.callCount)
    }

    @Test fun emptyExtractionOnLongChapterTriggersRetryWithHalvedMaterial() = runBlocking {
        val gen = FakeChapterGenerator(responses = listOf(false to "模型瞎说了一堆没有格式的话", false to wellFormed))
        val longText = "字".repeat(5000)
        val r = ChapterExtractor.extract(gen, "书名", "作者", "第一章", longText, budget = 4000)
        assertTrue(r.retried)
        assertFalse(r.failed)
        assertEquals("摘要", r.extraction.summary)
        assertEquals(2, gen.callCount)
        assertEquals(2000, r.materialChars) // 4000 / 2
        // 第二次材料确实比第一次短——不是原样重发
        assertTrue(gen.materialsSeen[1].length < gen.materialsSeen[0].length)
    }

    @Test fun bothCallsEmptyStillReportsNotFailed() = runBlocking {
        val gen = FakeChapterGenerator(responses = listOf(false to "瞎说一", false to "瞎说二"))
        val r = ChapterExtractor.extract(gen, "", "", "", "字".repeat(5000), budget = 4000)
        assertTrue(r.retried)
        assertFalse(r.failed) // 两次都「调用成功」，只是没抽到东西——不算 failed
        assertTrue(r.extraction.isEmpty)
        assertEquals(2, gen.callCount)
    }

    @Test fun callFailureDoesNotRetryHere() = runBlocking {
        val gen = FakeChapterGenerator(responses = listOf(true to ""))
        val r = ChapterExtractor.extract(gen, "", "", "", "随便一段原文")
        assertTrue(r.failed)
        assertFalse(r.retried)
        assertEquals(1, gen.callCount) // A1 网关自己会重试超时类错误，这里不重复重试
    }

    @Test fun shortChapterSkipsRetryEvenWhenEmpty() = runBlocking {
        val gen = FakeChapterGenerator(responses = listOf(false to "瞎说"))
        val shortText = "字".repeat(800) // 小于 MIN_RETRY_BUDGET(1500)，减半没意义
        val r = ChapterExtractor.extract(gen, "", "", "", shortText)
        assertFalse(r.retried)
        assertFalse(r.failed)
        assertEquals(1, gen.callCount)
    }

    @Test fun blankChapterSkipsCallEntirely() = runBlocking {
        val gen = FakeChapterGenerator(responses = listOf(false to wellFormed))
        val r = ChapterExtractor.extract(gen, "", "", "", "   ")
        assertEquals(0, gen.callCount)
        assertFalse(r.failed)
        assertFalse(r.retried)
        assertTrue(r.extraction.isEmpty)
        assertEquals(0, r.materialChars)
    }

    @Test fun secondCallFailureKeepsFirstExtractionButReportsFailed() = runBlocking {
        val gen = FakeChapterGenerator(responses = listOf(false to "瞎说", true to ""))
        val r = ChapterExtractor.extract(gen, "", "", "", "字".repeat(5000), budget = 4000)
        assertTrue(r.retried)
        assertTrue(r.failed)
        assertTrue(r.extraction.isEmpty) // 保留的是第一次（空）的结果，不是第二次失败的结果
        assertEquals(2, gen.callCount)
    }

    @Test fun featureConstantMatchesPlanName() {
        assertEquals("chapter_extract", ChapterExtractor.FEATURE)
    }

    @Test fun usesLowerTemperatureForStructuredExtraction() = runBlocking {
        val gen = FakeChapterGenerator(responses = listOf(false to wellFormed))
        ChapterExtractor.extract(gen, "", "", "", "随便一段原文")
        assertEquals(listOf(ChapterExtractor.TEMPERATURE), gen.temperaturesSeen)
        assertEquals(0.2, ChapterExtractor.TEMPERATURE, 1e-9)
    }

    // ── B3：按量级细化材料量/重试次数 ──

    @Test fun budgetForEpicIsSmallerThanRegularAndMedium() {
        assertEquals(ChapterExtractor.EPIC_BUDGET, ChapterExtractor.budgetFor(BookScale.EPIC))
        assertEquals(ChapterExtractor.DEFAULT_BUDGET, ChapterExtractor.budgetFor(BookScale.REGULAR))
        assertEquals(ChapterExtractor.DEFAULT_BUDGET, ChapterExtractor.budgetFor(BookScale.MEDIUM))
        assertTrue(ChapterExtractor.EPIC_BUDGET < ChapterExtractor.DEFAULT_BUDGET)
    }

    @Test fun retryAllowedOnlyFalseForEpic() {
        assertFalse(ChapterExtractor.retryAllowed(BookScale.EPIC))
        assertTrue(ChapterExtractor.retryAllowed(BookScale.REGULAR))
        assertTrue(ChapterExtractor.retryAllowed(BookScale.MEDIUM))
    }

    @Test fun epicScaleSkipsRetryEvenWhenEmptyAndBudgetAboveThreshold() = runBlocking {
        // 用超长篇默认预算（4000，减半后 2000，仍然 >= MIN_RETRY_BUDGET），
        // 若是常规/中篇这组条件本该触发重试；超长篇要直接跳过，不打第二次调用
        val gen = FakeChapterGenerator(responses = listOf(false to "瞎说", false to wellFormed))
        val r = ChapterExtractor.extract(gen, "", "", "", "字".repeat(5000), scale = BookScale.EPIC)
        assertFalse(r.retried)
        assertFalse(r.failed)
        assertTrue(r.extraction.isEmpty)
        assertEquals(1, gen.callCount)
        assertEquals(ChapterExtractor.EPIC_BUDGET, r.materialChars)
    }

    @Test fun scaleDefaultsBudgetWhenNotExplicitlyPassed() = runBlocking {
        val gen = FakeChapterGenerator(responses = listOf(false to wellFormed))
        val r = ChapterExtractor.extract(gen, "", "", "", "字".repeat(10000), scale = BookScale.EPIC)
        assertEquals(ChapterExtractor.EPIC_BUDGET, r.materialChars)
    }
}
