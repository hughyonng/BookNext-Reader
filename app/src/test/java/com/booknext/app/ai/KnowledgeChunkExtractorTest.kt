package com.booknext.app.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.currentCoroutineContext

class KnowledgeChunkExtractorTest {
    @Test
    fun acceptsEvidenceBackedStructuredOutput() = kotlinx.coroutines.runBlocking {
        val raw = """
            <BLOCK_SUMMARY>林风进入青云宗。</BLOCK_SUMMARY>
            <CH id="0">
              <SUMMARY>林风拜入青云宗。</SUMMARY>
              <EVENT evidence="林风拜入青云宗">林风成为外门弟子</EVENT>
              <CHAR name="林风" role="外门弟子"/>
            </CH>
        """.trimIndent()
        val result = KnowledgeChunkExtractor.extract(
            generator = FakeGenerator(raw),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", "林风拜入青云宗，成为外门弟子。")),
            includeBlockSummary = true,
        )
        assertFalse(result.failed)
        assertTrue(result.draft?.chapters?.single()?.characters?.single()?.name == "林风")
        assertEquals(setOf(0), result.completeChapterIds)
    }

    @Test
    fun blankSummaryStillFailsChapter() = kotlinx.coroutines.runBlocking {
        val raw = """
            <CH id="0">
              <SUMMARY> </SUMMARY>
            </CH>
        """.trimIndent()
        val result = KnowledgeChunkExtractor.extract(
            generator = FakeGenerator(raw),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", "林风只是外门弟子。")),
            includeBlockSummary = false,
        )
        assertTrue(result.failed)
        assertTrue(result.errorMessage.orEmpty().contains("SUMMARY 为空"))
        assertEquals(setOf(0), result.failedChapterIds)
    }

    @Test
    fun charTagIsNotMistakenForChapterTag() = kotlinx.coroutines.runBlocking {
        val raw = """<CHAR name="林风" evidence="林风"/>"""
        val result = KnowledgeChunkExtractor.extract(
            generator = FakeGenerator(raw),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", "林风")),
            includeBlockSummary = false,
        )
        assertTrue(result.failed)
        assertEquals(KnowledgeCallFailure.FORMAT, result.failureType)
        assertEquals(setOf(0), result.failedChapterIds)
    }

    @Test
    fun invalidOnlyEventStaysPendingWithoutDiscardingValidEntities() = kotlinx.coroutines.runBlocking {
        val raw = """
            <CH id="0">
              <SUMMARY>林风拜入青云宗。</SUMMARY>
              <EVENT evidence="林风成为掌门">模型编造的事件</EVENT>
              <NO_EVENTS/>
              <CHAR name="林风"/>
            </CH>
        """.trimIndent()
        val result = KnowledgeChunkExtractor.extract(
            generator = FakeGenerator(raw),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", "林风拜入青云宗，成为外门弟子。")),
            includeBlockSummary = false,
        )
        assertTrue(result.failed)
        assertEquals("evidence_mismatch", result.resultCategory)
        assertEquals(KnowledgeCallFailure.EVIDENCE_MISMATCH, result.failureType)
        assertTrue(result.draft?.chapters?.single()?.events.isNullOrEmpty())
        assertEquals(KnowledgeExtractionCompletion.PARTIAL, result.eventStates[0])
        assertEquals("林风", result.draft?.chapters?.single()?.characters?.single()?.name)
    }

    @Test
    fun nearVerbatimEventEvidenceIsRepairedToSourceQuote() = kotlinx.coroutines.runBlocking {
        val raw = """
            <CH id="0">
              <SUMMARY>许秀云拒绝离开葫芦坝。</SUMMARY>
              <EVENT evidence="许秀云不愿意离开这葫芦坝">许秀云拒绝离开葫芦坝</EVENT>
            </CH>
        """.trimIndent()
        val source = "许秀云擦干眼泪，对三姐说，我实实地不愿意离开这葫芦坝。"
        val result = KnowledgeChunkExtractor.extract(
            generator = FakeGenerator(raw),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", source)),
            includeBlockSummary = false,
        )
        val event = result.draft?.chapters?.single()?.events?.single()
        assertFalse(result.failed)
        assertTrue(event?.quote?.endsWith("不愿意离开这葫芦坝") == true)
        assertTrue(source.contains(event?.quote.orEmpty()))
        assertTrue((event?.charEnd ?: 0L) > (event?.charStart ?: 0L))
    }

    @Test
    fun invalidEventsCannotHideBehindNoEventsMarker() = kotlinx.coroutines.runBlocking {
        val raw = """
            <CH id="0">
              <SUMMARY>本章发生关键变化。</SUMMARY>
              <EVENT evidence="完全不存在的证据句子">模型编造的事件</EVENT>
              <NO_EVENTS/>
            </CH>
        """.trimIndent()
        val result = KnowledgeChunkExtractor.extract(
            generator = FakeGenerator(raw),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", "林风拜入青云宗，成为外门弟子。")),
            includeBlockSummary = false,
        )
        assertEquals("evidence_mismatch", result.resultCategory)
        assertEquals(KnowledgeCallFailure.EVIDENCE_MISMATCH, result.failureType)
        assertEquals(KnowledgeExtractionCompletion.PARTIAL, result.eventStates[0])
        assertEquals(setOf(0), result.failedChapterIds)
        assertFalse(result.draft?.chapters?.single()?.eventsConfirmedEmpty == true)
    }

    @Test
    fun tooShortOnlyEventEvidenceStaysPendingForFocusedRepair() = kotlinx.coroutines.runBlocking {
        val raw = """
            <CH id="0">
              <SUMMARY>林风拜入青云宗。</SUMMARY>
              <EVENT evidence="林风">太短的事件证据</EVENT>
              <NO_EVENTS/>
            </CH>
        """.trimIndent()
        val result = KnowledgeChunkExtractor.extract(
            generator = FakeGenerator(raw),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", "林风拜入青云宗，成为外门弟子。")),
            includeBlockSummary = false,
        )
        assertTrue(result.failed)
        assertEquals("evidence_mismatch", result.resultCategory)
        assertEquals(KnowledgeExtractionCompletion.PARTIAL, result.eventStates[0])
        assertTrue(result.draft?.chapters?.single()?.events.isNullOrEmpty())
    }

    @Test
    fun lengthFinishReasonRejectsWholeBatchEvenWhenXmlParsed() = kotlinx.coroutines.runBlocking {
        val raw = """
            <CH id="1">
              <SUMMARY>第一章摘要完整。</SUMMARY>
              <NO_EVENTS/>
            </CH>
            <CH id="2">
              <SUMMARY>第二章可能在输出边界被截断。</SUMMARY>
              <NO_EVENTS/>
        """.trimIndent()
        val result = KnowledgeChunkExtractor.extract(
            generator = FakeGenerator(raw, finishReason = "length"),
            title = "测试书",
            author = "作者",
            chapters = listOf(
                BookChapter(0, "第一章", "第一章完整原文。"),
                BookChapter(1, "第二章", "第二章完整原文。"),
            ),
            includeBlockSummary = false,
        )
        assertEquals("output_truncated", result.resultCategory)
        assertTrue(result.failed)
        assertEquals(KnowledgeExtractionCompletion.INVALID, result.chapterStates[0]?.status)
        assertEquals(KnowledgeExtractionCompletion.INVALID, result.chapterStates[1]?.status)
        assertEquals(emptySet<Int>(), result.completeChapterIds)
        assertEquals(setOf(0, 1), result.failedChapterIds)
        assertEquals("length", result.finishReason)
    }

    @Test
    fun lengthAfterClosedChapterStillRejectsWholeBatch() = kotlinx.coroutines.runBlocking {
        val raw = """
            <CH id="1">
              <SUMMARY>第一章已经完整闭合。</SUMMARY>
              <NO_EVENTS/>
            </CH>
        """.trimIndent()
        val result = KnowledgeChunkExtractor.extract(
            generator = FakeGenerator(raw, finishReason = "length"),
            title = "测试书",
            author = "作者",
            chapters = listOf(
                BookChapter(0, "第一章", "第一章完整原文。"),
                BookChapter(1, "第二章", "第二章完整原文。"),
            ),
            includeBlockSummary = false,
        )
        assertEquals(KnowledgeExtractionCompletion.INVALID, result.chapterStates[0]?.status)
        assertEquals(KnowledgeExtractionCompletion.INVALID, result.chapterStates[1]?.status)
        assertEquals(emptySet<Int>(), result.completeChapterIds)
        assertEquals(setOf(0, 1), result.failedChapterIds)
    }

    @Test
    fun lengthRejectsWholeBatchEvenWhenClosedChapterHasEndAnchor() = kotlinx.coroutines.runBlocking {
        val raw = """
            <CH id="1" end_anchor="第一章完整原文">
              <SUMMARY>第一章已经完整闭合。</SUMMARY>
              <NO_EVENTS/>
            </CH>
            <CH id="2">
              <SUMMARY>第二章输出在边界处截断。</SUMMARY>
              <NO_EVENTS/>
        """.trimIndent()
        val result = KnowledgeChunkExtractor.extract(
            generator = FakeGenerator(raw, finishReason = "length"),
            title = "测试书",
            author = "作者",
            chapters = listOf(
                BookChapter(0, "第一章", "第一章完整原文。"),
                BookChapter(1, "第二章", "第二章完整原文。"),
            ),
            includeBlockSummary = false,
        )
        assertEquals(KnowledgeExtractionCompletion.INVALID, result.chapterStates[0]?.status)
        assertEquals(KnowledgeExtractionCompletion.INVALID, result.chapterStates[1]?.status)
        assertTrue(result.completeChapterIds.isEmpty())
        assertEquals(setOf(0, 1), result.failedChapterIds)
        assertTrue(result.failed)
    }

    @Test
    fun eventDensityHardLimitRejectsChapterForRetry() = kotlinx.coroutines.runBlocking {
        val quotes = (0 until 17).map { "第${it}项重要变化发生" }
        val source = quotes.joinToString("。") + "。"
        val events = quotes.mapIndexed { index, quote ->
            """<EVENT evidence="$quote" participants="林风">第${index}个事件</EVENT>"""
        }.joinToString("\n")
        val raw = """
            <CH id="0">
              <SUMMARY>本章事件密度过高。</SUMMARY>
              $events
            </CH>
        """.trimIndent()
        val result = KnowledgeChunkExtractor.extract(
            generator = FirstThenRawGenerator(raw, events),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", source)),
            includeBlockSummary = false,
        )
        assertEquals("event_overdense", result.resultCategory)
        assertEquals(KnowledgeCallFailure.EVENT_OVERDENSE, result.failureType)
        assertEquals(setOf(0), result.failedChapterIds)
    }

    @Test
    fun refinementAuthFailureIsPreservedInsteadOfOverwrittenByDensity() = kotlinx.coroutines.runBlocking {
        val source = (0 until 900).joinToString("") { "事件${it}发生变化。" }
        val result = KnowledgeChunkExtractor.extract(
            generator = SplitRefinementAuthGenerator(),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", source)),
            includeBlockSummary = false,
        )

        assertEquals(KnowledgeCallFailure.AUTH, result.failureType)
        assertTrue(result.errorMessage.orEmpty().contains("余额或免费额度用完"))
    }

    @Test
    fun parsesParticipantHintsAndEventTypeWithoutChangingKnowledgeType() = kotlinx.coroutines.runBlocking {
        val raw = """
            <CH id="0">
              <SUMMARY>林风拜入青云宗。</SUMMARY>
              <EVENT evidence="林风拜入青云宗" participants="林风|苏晴" actor="林风" patient="苏晴"
                     event_type="dialogue" type="inferred" confidence="medium">林风与苏晴交谈</EVENT>
              <CHAR name="林风"/>
              <CHAR name="苏晴"/>
            </CH>
        """.trimIndent()
        val result = KnowledgeChunkExtractor.extract(
            generator = FakeGenerator(raw),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", "林风拜入青云宗，苏晴在旁。")),
            includeBlockSummary = false,
        )
        val event = result.draft?.chapters?.single()?.events?.single()
        assertEquals("林风", event?.actorMention)
        assertEquals("苏晴", event?.patientMention)
        assertEquals("DIALOGUE", event?.eventType)
        assertEquals("INFERRED", event?.knowledgeType)
        assertEquals("MEDIUM", event?.confidence)
    }

    @Test
    fun focusedPresenceCheckParsesNoneAndPresent() = kotlinx.coroutines.runBlocking {
        val chapter = BookChapter(0, "第一章", "清晨的村庄很安静。")
        val none = KnowledgeChunkExtractor.confirmEventPresence(
            generator = FakeGenerator("<EVENT_STATUS>NONE</EVENT_STATUS>"),
            title = "测试书",
            author = "作者",
            chapter = chapter,
        )
        val present = KnowledgeChunkExtractor.confirmEventPresence(
            generator = FakeGenerator("<EVENT_STATUS>PRESENT</EVENT_STATUS>"),
            title = "测试书",
            author = "作者",
            chapter = chapter,
        )
        assertEquals(KnowledgeChunkExtractor.EventPresence.NONE, none.status)
        assertFalse(none.failed)
        assertEquals(KnowledgeChunkExtractor.EventPresence.PRESENT, present.status)
        assertFalse(present.failed)
    }

    @Test
    fun focusedPresenceCheckRejectsUnstructuredAnswer() = kotlinx.coroutines.runBlocking {
        val result = KnowledgeChunkExtractor.confirmEventPresence(
            generator = FakeGenerator("本章可能有事件"),
            title = "测试书",
            author = "作者",
            chapter = BookChapter(0, "第一章", "测试正文。"),
        )
        assertEquals(KnowledgeChunkExtractor.EventPresence.UNKNOWN, result.status)
        assertTrue(result.failed)
    }

    @Test
    fun sentenceIdFallbackReturnsExactSourceQuote() = kotlinx.coroutines.runBlocking {
        val chapter = BookChapter(0, "第一章", "甲在屋里等待消息。乙快步走进来。")
        val result = KnowledgeChunkExtractor.extractEventCandidates(
            generator = FakeGenerator(
                """<EVENT sentence="2" participants="乙" actor="乙" event_type="travel">乙走进来</EVENT>""",
            ),
            title = "测试书",
            author = "作者",
            chapter = chapter,
        )
        assertFalse(result.failed)
        assertEquals(1, result.events.size)
        assertEquals("乙快步走进来。", result.events.single().quote)
        assertEquals(9L, result.events.single().charStart)
    }

    @Test
    fun suspiciousTailTriggersOneTargetedEventRepair() = kotlinx.coroutines.runBlocking {
        val early = "许秀云接过密信并决定暂时离开村里。"
        val source = buildString {
            append(early)
            append("山谷里的雾气慢慢升起来。".repeat(220))
            append("颜少春忽然发现密信上的印记。")
            append("他终于认出那是郑家的旧印。")
            append("许茂得知消息后决定返回。")
            append("众人开始商量下一步该怎么办。")
        }
        val initialRaw = """
            <CH id="0">
              <SUMMARY>许秀云先收到密信，之后众人发现新的线索。</SUMMARY>
              <EVENT evidence="$early" participants="许秀云" event_type="state_change">许秀云决定暂时离开</EVENT>
            </CH>
        """.trimIndent()
        val generator = CoverageRepairGenerator(initialRaw)

        val result = KnowledgeChunkExtractor.extract(
            generator = generator,
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", source)),
            includeBlockSummary = false,
        )

        assertFalse(result.failed)
        assertEquals(2, result.draft?.chapters?.single()?.events?.size)
        assertEquals(1, generator.coverageRepairCalls)
        val repaired = result.draft?.chapters?.single()?.events?.last()
        assertTrue(repaired?.quote?.contains("发现密信上的印记") == true)
        assertTrue((repaired?.charStart ?: 0L) > early.length.toLong())
        assertTrue(result.draft?.issues.orEmpty().any { it.contains("尾部补抽新增 1 个事件") })
    }

    @Test
    fun missingEventMarkerMakesEventAspectPartial() = kotlinx.coroutines.runBlocking {
        val raw = """
            <CH id="0">
              <SUMMARY>本章只有人物对话。</SUMMARY>
            </CH>
        """.trimIndent()
        val result = KnowledgeChunkExtractor.extract(
            generator = FakeGenerator(raw),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", "两个人简单交谈。")),
            includeBlockSummary = false,
        )
        assertEquals(KnowledgeExtractionCompletion.PARTIAL, result.eventStates[0])
        assertTrue(result.failed)
        assertTrue(result.errorMessage.orEmpty().contains("NO_EVENTS"))
    }

    @Test
    fun noEventsMarkerConfirmsEmptyEventAspect() = kotlinx.coroutines.runBlocking {
        val raw = """
            <CH id="0">
              <SUMMARY>本章交代环境。</SUMMARY>
              <NO_EVENTS/>
            </CH>
        """.trimIndent()
        val result = KnowledgeChunkExtractor.extract(
            generator = FakeGenerator(raw),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", "清晨的村庄很安静。")),
            includeBlockSummary = false,
        )
        assertEquals(KnowledgeExtractionCompletion.EMPTY_CONFIRMED, result.eventStates[0])
        assertTrue(result.chapterStates[0]?.countsAsComplete == true)
        assertFalse(result.failed)
    }

    @Test
    fun awardNameIsNotAcceptedAsPerson() = kotlinx.coroutines.runBlocking {
        val raw = """
            <CH id="0">
              <SUMMARY>作品获得奖项。</SUMMARY>
              <CHAR name="茅盾"/>
              <NO_EVENTS/>
            </CH>
        """.trimIndent()
        val result = KnowledgeChunkExtractor.extract(
            generator = FakeGenerator(raw),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "版权页", "本书获得茅盾文学奖。")),
            includeBlockSummary = false,
        )
        assertTrue(result.draft?.chapters?.single()?.characters.isNullOrEmpty())
        assertEquals("success_with_drops", result.resultCategory)
        assertTrue(result.errorMessage.orEmpty().contains("奖项或出版机构"))
    }

    @Test
    fun extractorSplitsOversizedChapterAndMergesUnderOriginalIndex() = kotlinx.coroutines.runBlocking {
        val source = (1..800).joinToString("") { "第${it}句用于组成超长章节。" }
        val result = KnowledgeChunkExtractor.extract(
            generator = SegmentFakeGenerator(),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(17, "超长章", source)),
            includeBlockSummary = false,
        )
        assertFalse(result.failed)
        assertEquals("success_chunked_long_chapter", result.resultCategory)
        assertEquals(17, result.draft?.chapters?.single()?.chapterIndex)
        assertTrue(result.raw.contains("SEGMENT 2/"))
        assertEquals(KnowledgeExtractionCompletion.EMPTY_CONFIRMED, result.eventStates[17])
    }

    @Test
    fun missingSegmentSummaryIsRepairedWithoutReextractingEvents() = kotlinx.coroutines.runBlocking {
        val source = (1..800).joinToString("") { "第${it}句用于组成超长章节。" }
        val generator = SummaryRepairSegmentGenerator()
        val result = KnowledgeChunkExtractor.extract(
            generator = generator,
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(17, "超长章", source)),
            includeBlockSummary = false,
        )
        assertFalse(result.failed)
        assertTrue(result.raw.contains("SUMMARY_REPAIR"))
        val mergedSummary = result.draft?.chapters?.single()?.summary.orEmpty()
        assertTrue(
            "summary=$mergedSummary repairCalls=${generator.summaryRepairCalls}",
            mergedSummary.contains("补回的末段摘要"),
        )
        assertTrue(generator.summaryRepairCalls == 1)
        assertEquals(KnowledgeExtractionCompletion.EMPTY_CONFIRMED, result.eventStates[17])
    }

    @Test
    fun oversizedChapterIsSplitEvenWhenBatchedWithShortChapter() = kotlinx.coroutines.runBlocking {
        val longSource = (1..800).joinToString("") { "第${it}句用于组成超长章节。" }
        val result = KnowledgeChunkExtractor.extract(
            generator = SegmentFakeGenerator(),
            title = "测试书",
            author = "作者",
            chapters = listOf(
                BookChapter(20, "超长章", longSource),
                BookChapter(21, "短章", "短章只有一句话。"),
            ),
            includeBlockSummary = false,
        )
        assertFalse(result.failed)
        assertEquals("success_chapterwise_long_batch", result.resultCategory)
        assertEquals(listOf(20, 21), result.draft?.chapters?.map { it.chapterIndex })
        assertTrue(result.raw.contains("SEGMENT"))
        assertTrue(result.raw.contains("CHAPTER 2/2"))
    }

    @Test
    fun longChapterProducesDerivedBlockSummaryWhenRequested() = kotlinx.coroutines.runBlocking {
        val source = (1..800).joinToString("") { "第${it}句用于组成超长章节。" }
        val result = KnowledgeChunkExtractor.extract(
            generator = SegmentFakeGenerator(),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(30, "超长章", source)),
            includeBlockSummary = true,
        )
        assertFalse(result.failed)
        assertEquals("分段摘要。", result.draft?.blockSummary)
    }

    private class FakeGenerator(
        private val raw: String,
        private val finishReason: String? = null,
    ) : TextGenerator {
        override val label = "fake"
        override val cacheTag = "fake"
        override fun stream(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiChunk> = flow {
            currentCoroutineContext()[KnowledgeCallTrace]?.finishReason = finishReason
            emit(AiChunk.Text(raw))
            emit(AiChunk.Done)
        }
    }

    private class FirstThenRawGenerator(
        private val first: String,
        private val second: String,
    ) : TextGenerator {
        override val label = "fake-refine"
        override val cacheTag = "fake-refine"
        private var calls = 0

        override fun stream(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiChunk> = flow {
            calls++
            emit(AiChunk.Text(if (calls == 1) first else second))
            emit(AiChunk.Done)
        }
    }

    private class SplitRefinementAuthGenerator : TextGenerator {
        override val label = "fake-refine-auth"
        override val cacheTag = "fake-refine-auth"

        override fun stream(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiChunk> = flow {
            val prompt = messages.last().content
            if (prompt.contains("<CANDIDATES>")) {
                emit(
                    AiChunk.Failed(
                        "余额或免费额度用完了，请到服务商网站充值或换一个服务",
                        false,
                    ),
                )
                return@flow
            }
            val sourceId = Regex("""<SOURCE\s+id="(\d+)"""").find(prompt)?.groupValues?.get(1) ?: "1"
            val quotes = Regex("""事件\d+发生变化。""").findAll(prompt)
                .map { it.value }
                .distinct()
                .take(16)
                .toList()
            val events = quotes.mapIndexed { index, quote ->
                """<EVENT evidence="$quote" participants="林风">事件${index + 1}</EVENT>"""
            }.joinToString("\n")
            emit(AiChunk.Text("<CH id=\"$sourceId\"><SUMMARY>分段摘要。</SUMMARY>$events</CH>"))
            emit(AiChunk.Done)
        }
    }

    private class CoverageRepairGenerator(
        private val initialRaw: String,
    ) : TextGenerator {
        override val label = "fake-coverage-repair"
        override val cacheTag = "fake-coverage-repair"
        var coverageRepairCalls = 0
            private set

        override fun stream(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiChunk> = flow {
            val prompt = messages.last().content
            val response = if (prompt.contains("<SENTENCES")) {
                coverageRepairCalls++
                val sentenceId = Regex("""<S id="(\d+)">([^<]*)</S>""")
                    .findAll(prompt)
                    .first { it.groupValues[2].contains("发现密信上的印记") }
                    .groupValues[1]
                """<EVENT sentence="$sentenceId" participants="颜少春" actor="颜少春" event_type="discovery">颜少春发现密信上的旧印</EVENT>"""
            } else {
                initialRaw
            }
            emit(AiChunk.Text(response))
            emit(AiChunk.Done)
        }
    }

    private class SegmentFakeGenerator : TextGenerator {
        override val label = "fake-segment"
        override val cacheTag = "fake-segment"

        override fun stream(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiChunk> = flow {
            val sourceId = Regex("""<SOURCE\s+id="(\d+)"""")
                .find(messages.last().content)
                ?.groupValues
                ?.get(1)
                ?: "0"
            emit(AiChunk.Text("<CH id=\"$sourceId\"><SUMMARY>分段摘要。</SUMMARY><NO_EVENTS/></CH>"))
            emit(AiChunk.Done)
        }
    }

    private class SummaryRepairSegmentGenerator : TextGenerator {
        override val label = "fake-summary-repair"
        override val cacheTag = "fake-summary-repair"
        private var initialCalls = 0
        var summaryRepairCalls = 0
            private set

        override fun stream(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiChunk> = flow {
            val prompt = messages.last().content
            val summaryOnly = messages.first().content.contains("本轮只提取本章摘要和主要人物")
            val response = if (summaryOnly) {
                summaryRepairCalls++
                """<CH id="1"><SUMMARY>补回的末段摘要。</SUMMARY></CH>"""
            } else {
                val sourceId = Regex("""<SOURCE\s+id="(\d+)"""")
                    .find(prompt)
                    ?.groupValues
                    ?.get(1)
                    ?: "1"
                initialCalls++
                if (initialCalls == 1) {
                    """<CH id="$sourceId"><SUMMARY> </SUMMARY><NO_EVENTS/></CH>"""
                } else {
                    """<CH id="$sourceId"><SUMMARY>分段摘要。</SUMMARY><NO_EVENTS/></CH>"""
                }
            }
            emit(AiChunk.Text(response))
            emit(AiChunk.Done)
        }
    }
}
