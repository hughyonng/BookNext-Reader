package com.booknext.app.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeEventRefinerTest {
    private val source = "许茂把密信交给许秀云。颜少春来到村里。郑百如打了许秀云。"
    private val candidates = listOf(
        KnowledgeEvidenceCandidate("许茂把密信交给许秀云", "许茂把密信交给许秀云"),
        KnowledgeEvidenceCandidate("颜少春来到村里", "颜少春来到村里"),
        KnowledgeEvidenceCandidate("郑百如打了许秀云", "郑百如打了许秀云"),
    )

    @Test
    fun selectsAndMergesOnlyCandidateBackedNarrativeEvents() {
        val raw = """
            <EVENT_LIST>
              <EVENT candidate_ids="1" evidence="许茂把密信交给许秀云"
                     participants="许茂|许秀云" actor="许茂" patient="许秀云"
                     event_type="state_change" importance="high">密信由许茂转交给许秀云</EVENT>
            </EVENT_LIST>
        """.trimIndent()
        val result = KnowledgeEventRefiner.parse(raw, source, candidates)
        assertFalse(result.failed)
        assertEquals(1, result.events.size)
        assertEquals("许茂把密信交给许秀云", result.events.single().quote)
        assertEquals("state_change", result.events.single().eventType)
        assertEquals(listOf("许茂", "许秀云"), result.events.single().participants)
    }

    @Test
    fun rejectsEvidenceThatWasNotInTheCandidateSet() {
        val raw = """
            <EVENT_LIST>
              <EVENT evidence="许茂偷偷烧掉密信" participants="许茂">许茂烧掉密信</EVENT>
            </EVENT_LIST>
        """.trimIndent()
        val result = KnowledgeEventRefiner.parse(raw, source, candidates)
        assertTrue(result.failed)
        assertEquals(KnowledgeCallFailure.PARSE_ERROR, result.failureType)
    }

    @Test
    fun allowsTransitionChaptersToConfirmZeroEvents() {
        val result = KnowledgeEventRefiner.parse("<NO_EVENTS/>", source, candidates)
        assertFalse(result.failed)
        assertTrue(result.confirmedEmpty)
        assertTrue(result.events.isEmpty())
    }

    @Test
    fun longChapterCanRetainMoreThanSixteenImportantEvents() {
        val many = (1..24).map {
            KnowledgeEvidenceCandidate(
                quote = "第${it}项重要状态变化发生",
                text = "第${it}项重要状态变化",
            )
        }
        val source = many.joinToString("。") { it.quote } + "。"
        val raw = buildString {
            appendLine("<EVENT_LIST>")
            many.forEach {
                appendLine(
                    """<EVENT evidence="${it.quote}" participants="甲">${it.text}</EVENT>""",
                )
            }
            appendLine("</EVENT_LIST>")
        }
        val result = KnowledgeEventRefiner.parse(raw, source, many, hardMax = 36)
        assertFalse(result.failed)
        assertEquals(24, result.events.size)
    }

    @Test
    fun parsesSingleCandidateSelectionForRecallRepair() {
        val many = (1..8).map {
            KnowledgeEvidenceCandidate("第${it}项变化发生", "第${it}项变化发生")
        }
        val source = many.joinToString("。") { it.quote } + "。"
        val raw = """
            <EVENT_LIST>
              <EVENT evidence="第1项变化发生" participants="甲">只有一项变化</EVENT>
            </EVENT_LIST>
        """.trimIndent()
        val result = KnowledgeEventRefiner.parse(raw, source, many)
        assertFalse(result.failed)
        assertEquals(1, result.events.size)
    }

    @Test
    fun acceptsSingleValidRefinementWithoutRecallQuota() = runBlocking {
        val many = (1..12).map {
            KnowledgeEvidenceCandidate("第${it}项重要变化发生", "第${it}项重要变化发生")
        }
        val chapterSource = many.joinToString("。") { it.quote } + "。"
        val first = """
            <EVENT_LIST>
              <EVENT evidence="第1项重要变化发生" participants="甲">第1项变化</EVENT>
            </EVENT_LIST>
        """.trimIndent()
        val generator = SequenceGenerator(listOf(first))
        val result = KnowledgeEventRefiner.refine(
            generator = generator,
            bookTitle = "测试书",
            chapter = BookChapter(0, "第一章", chapterSource),
            chapterSummary = "本章连续发生多项状态变化。",
            candidates = many,
            attempt = 1,
        )
        assertFalse(result.failed)
        assertEquals(1, result.events.size)
        assertEquals(1, generator.calls)
    }

    @Test
    fun acceptsConfirmedNoEventsWithoutForcingTheCandidateCountBack() = runBlocking {
        val many = (1..8).map {
            KnowledgeEvidenceCandidate("第${it}项似是而非的动作", "第${it}项似是而非的动作")
        }
        val chapterSource = many.joinToString("。") { it.quote } + "。"
        val generator = SequenceGenerator(listOf("<NO_EVENTS/>"))
        val result = KnowledgeEventRefiner.refine(
            generator = generator,
            bookTitle = "测试书",
            chapter = BookChapter(0, "第一章", chapterSource),
            chapterSummary = "本章只有普通动作。",
            candidates = many,
            attempt = 1,
        )
        assertFalse(result.failed)
        assertTrue(result.confirmedEmpty)
        assertTrue(result.events.isEmpty())
        assertEquals(1, generator.calls)
    }

    @Test
    fun recallGuardRestoresAStrongStateChangeDroppedByTheModel() = runBlocking {
        val candidate = KnowledgeEvidenceCandidate(
            quote = "单仲山天灵盖碎裂，死于非命。",
            text = "乔峰杀死单仲山",
            participants = listOf("乔峰", "单仲山"),
            eventType = "conflict",
        )
        val generator = SequenceGenerator(listOf("<NO_EVENTS/>"))

        val result = KnowledgeEventRefiner.refine(
            generator = generator,
            bookTitle = "测试书",
            chapter = BookChapter(0, "第一章", candidate.quote),
            chapterSummary = "乔峰杀死单仲山。",
            candidates = listOf(candidate),
            attempt = 1,
        )

        assertFalse(result.failed)
        assertEquals(listOf(candidate), result.events)
        assertEquals("llm_guard_scene", result.method)
    }

    @Test
    fun largeCandidateSetIsRefinedInBoundedBatches() = runBlocking {
        val many = (1..80).map {
            KnowledgeEvidenceCandidate(
                quote = "发现第${it}条重要线索",
                text = "发现第${it}条重要线索",
                eventType = "discovery",
                participants = listOf("甲", "乙"),
            )
        }
        val chapterSource = many.joinToString("。") { it.quote } + "。"
        val responses = listOf(
            listOf(1, 2),
            listOf(37, 38),
            listOf(73, 74),
        ).map { indexes ->
            buildString {
                appendLine("<EVENT_LIST>")
                indexes.forEach { index ->
                    appendLine(
                        """<EVENT evidence="发现第${index}条重要线索" participants="甲|乙">发现第${index}条线索</EVENT>""",
                    )
                }
                appendLine("</EVENT_LIST>")
            }
        }
        val generator = SequenceGenerator(responses)
        val result = KnowledgeEventRefiner.refine(
            generator = generator,
            bookTitle = "测试书",
            chapter = BookChapter(0, "第一章", chapterSource),
            chapterSummary = "本章发现多条线索。",
            candidates = many,
            attempt = 1,
        )
        assertFalse(result.failed)
        assertEquals("llm_batched_scene", result.method)
        assertEquals(6, result.events.size)
        assertEquals(3, generator.calls)
    }

    @Test
    fun failedLargeBatchFallsBackToSmallerBatches() = runBlocking {
        val many = (1..54).map {
            KnowledgeEvidenceCandidate(
                quote = "发现第${it}条重要线索",
                text = "发现第${it}条重要线索",
                eventType = "discovery",
                participants = listOf("甲", "乙"),
            )
        }
        val chapterSource = many.joinToString("。") { it.quote } + "。"
        val generator = FallbackBatchGenerator()
        val result = KnowledgeEventRefiner.refine(
            generator = generator,
            bookTitle = "测试书",
            chapter = BookChapter(0, "第一章", chapterSource),
            chapterSummary = "本章发现多条线索。",
            candidates = many,
            attempt = 1,
        )
        assertFalse(result.errorMessage.orEmpty(), result.failed)
        assertEquals("llm_batched_scene", result.method)
        assertTrue(result.confirmedEmpty)
        assertTrue(result.events.isEmpty())
        assertEquals(4, generator.calls)
    }

    private class SequenceGenerator(
        private val responses: List<String>,
    ) : TextGenerator {
        var calls = 0
            private set
        override val label = "fake"
        override val cacheTag = "fake"

        override fun stream(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiChunk> = flow {
            val response = responses[calls.coerceAtMost(responses.lastIndex)]
            calls++
            emit(AiChunk.Text(response))
            emit(AiChunk.Done)
        }
    }

    private class FallbackBatchGenerator : TextGenerator {
        override val label = "fake-fallback"
        override val cacheTag = "fake-fallback"
        var calls = 0
            private set

        override fun stream(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiChunk> = flow {
            calls++
            val response = if (calls == 1) "<INVALID/>" else "<NO_EVENTS/>"
            emit(AiChunk.Text(response))
            emit(AiChunk.Done)
        }
    }
}
