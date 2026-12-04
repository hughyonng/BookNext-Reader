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

    // 文本长度特意控制在预算（4000）以内——只测试"调用成功但没抽到内容"触发的降材料量重试，
    // 不触碰"超过预算走分块"这条另外的路径（分块有专门的测试组，见下面 ── 长章节分块 ──）
    @Test fun emptyExtractionOnLongChapterTriggersRetryWithHalvedMaterial() = runBlocking {
        val gen = FakeChapterGenerator(responses = listOf(false to "模型瞎说了一堆没有格式的话", false to wellFormed))
        val longText = "字".repeat(3000)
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
        val r = ChapterExtractor.extract(gen, "", "", "", "字".repeat(3000), budget = 4000)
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
        val r = ChapterExtractor.extract(gen, "", "", "", "字".repeat(3000), budget = 4000)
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

    // 文本长度控制在 EPIC_BUDGET（4000）以内，不触发分块——专门测试"超长篇不重试"这条规则本身
    @Test fun epicScaleSkipsRetryEvenWhenEmptyAndBudgetAboveThreshold() = runBlocking {
        val gen = FakeChapterGenerator(responses = listOf(false to "瞎说", false to wellFormed))
        val r = ChapterExtractor.extract(gen, "", "", "", "字".repeat(3000), scale = BookScale.EPIC)
        assertFalse(r.retried)
        assertFalse(r.failed)
        assertTrue(r.extraction.isEmpty)
        assertEquals(1, gen.callCount)
        assertEquals(3000, r.materialChars) // 文本本来就没超预算，没有被截断
    }

    // 文本长度正好等于 EPIC_BUDGET：验证"不显式传 budget 时默认值确实是 EPIC_BUDGET"，
    // 且恰好等于预算时不会被判定为"超预算"从而误触发分块
    @Test fun scaleDefaultsBudgetWhenNotExplicitlyPassed() = runBlocking {
        val gen = FakeChapterGenerator(responses = listOf(false to wellFormed))
        val text = "字".repeat(ChapterExtractor.EPIC_BUDGET)
        val r = ChapterExtractor.extract(gen, "", "", "", text, scale = BookScale.EPIC)
        assertEquals(ChapterExtractor.EPIC_BUDGET, r.materialChars)
        assertEquals(1, gen.callCount) // 刚好不超预算，没有走分块
    }

    // ── 长章节分块（2026-12-05 A7 复核修复新增）：超过预算的章节不再截断丢弃后半段 ──

    @Test fun chapterLongerThanBudgetIsSplitIntoMultipleChunksAndAllAreSent() = runBlocking {
        // budget=100，文本 260 字（三个用句号分开的小节），应该被切成不止一块
        val text = "甲".repeat(90) + "。" + "乙".repeat(90) + "。" + "丙".repeat(70) + "。"
        val gen = FakeChapterGenerator(responses = listOf(false to "SUMMARY: 块一\nCHARS: 甲｜出场"))
        val r = ChapterExtractor.extract(gen, "", "", "", text, budget = 100)
        assertTrue("应该分成不止一块", gen.callCount > 1)
        // 每一块实际发出去的材料拼起来应该覆盖全部原文长度（允许因为按句末切分产生的±0 误差，这里精确相等）
        assertEquals(text.length, gen.materialsSeen.sumOf { msg ->
            // materialsSeen 里存的是完整提示词，不是裸材料；用【这一章原文】标记截取出真正发给模型的那一段
            msg.substringAfter("【这一章原文】\n").length
        })
    }

    @Test fun chunkedCharactersAreDedupedAcrossChunks() = runBlocking {
        val text = "甲".repeat(60) + "。" + "乙".repeat(60) + "。"
        // 两块都提到"韩立"，应该合并成一条，不是两条重复记录
        val gen = FakeChapterGenerator(
            responses = listOf(
                false to "SUMMARY: 第一块\nCHARS: 韩立｜主角",
                false to "SUMMARY: 第二块\nCHARS: 韩立｜继续赶路",
            ),
        )
        val r = ChapterExtractor.extract(gen, "", "", "", text, budget = 60)
        assertTrue(gen.callCount >= 2)
        val hanLi = r.extraction.characters.filter { it.name == "韩立" }
        assertEquals(1, hanLi.size) // 合并成一条，没有重复
    }

    @Test fun chunkedSummariesAreConcatenatedInOrderNotDropped() = runBlocking {
        val text = "甲".repeat(60) + "。" + "乙".repeat(60) + "。"
        val gen = FakeChapterGenerator(
            responses = listOf(false to "SUMMARY: 第一段讲的事", false to "SUMMARY: 第二段讲的事"),
        )
        val r = ChapterExtractor.extract(gen, "", "", "", text, budget = 60)
        assertTrue(r.extraction.summary.contains("第一段讲的事"))
        assertTrue(r.extraction.summary.contains("第二段讲的事")) // 后半段的摘要没有被丢弃
    }

    @Test fun oneChunkFailureMarksOverallFailedButKeepsOtherChunksData() = runBlocking {
        val text = "甲".repeat(60) + "。" + "乙".repeat(60) + "。"
        val gen = FakeChapterGenerator(
            responses = listOf(false to "SUMMARY: 第一块成功", true to ""),
        )
        val r = ChapterExtractor.extract(gen, "", "", "", text, budget = 60)
        assertTrue(r.failed) // 有一块调用本身失败，整章标记失败，调度器不会当作完成
        assertTrue(r.extraction.summary.contains("第一块成功")) // 但第一块成功抽到的内容仍然保留，不整章作废
    }

    @Test fun charsExplicitlyEmptyOnlyWhenEveryChunkConfirmsEmpty() = runBlocking {
        val text = "甲".repeat(60) + "。" + "乙".repeat(60) + "。"
        // 两块都明确写"CHARS: 无" → 整章才算真的确认为空
        val gen = FakeChapterGenerator(
            responses = listOf(false to "SUMMARY: 一\nCHARS: 无", false to "SUMMARY: 二\nCHARS: 无"),
        )
        val r = ChapterExtractor.extract(gen, "", "", "", text, budget = 60)
        assertTrue(r.extraction.charsExplicitlyEmpty)
        assertTrue(r.extraction.sawCharsLine)
    }

    @Test fun charsNotExplicitlyEmptyWhenOneChunkForgotTheLine() = runBlocking {
        val text = "甲".repeat(60) + "。" + "乙".repeat(60) + "。"
        // 第一块明确写"无"，第二块压根没提 CHARS 这一行（漏写）——不能确认整章为空，宁可保守
        val gen = FakeChapterGenerator(
            responses = listOf(false to "SUMMARY: 一\nCHARS: 无", false to "SUMMARY: 二"),
        )
        val r = ChapterExtractor.extract(gen, "", "", "", text, budget = 60)
        assertFalse(r.extraction.charsExplicitlyEmpty)
    }

    @Test fun splitIntoChunksBreaksAtSentenceEndNotMidWord() {
        // 断句算法从硬切点往后找最近的句末标点（和 BookCorpus.split 同一个思路，只往后找、不往前找），
        // 所以句末标点要落在硬切点之后、且在"半块"搜索范围以内才会被找到——这里把第一个"。"安排在
        // 硬切点（索引10）之后两个字符（索引12），确保落在搜索范围内
        val text = "甲".repeat(12) + "。" + "乙".repeat(12) + "。"
        val chunks = ChapterExtractor.splitIntoChunks(text, 10)
        // 每一块都应该以句号结尾（除了可能的最后一块），不是硬切在字中间
        for (c in chunks.dropLast(1)) assertTrue("块应该在句末断开：$c", c.endsWith("。"))
        assertEquals(text, chunks.joinToString("")) // 拼回去和原文一字不差，没有丢字也没有重复
    }

    @Test fun splitIntoChunksHardCutsWhenNoSentenceEndFound() {
        // 整段没有任何句末标点（测试里常见的重复单字场景），不能卡死，要硬切
        val text = "字".repeat(25)
        val chunks = ChapterExtractor.splitIntoChunks(text, 10)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.size >= 2)
    }

    @Test fun splitIntoChunksReturnsSingleChunkWhenWithinSize() {
        val text = "不超过预算的一小段文字"
        assertEquals(listOf(text), ChapterExtractor.splitIntoChunks(text, 100))
    }
}
