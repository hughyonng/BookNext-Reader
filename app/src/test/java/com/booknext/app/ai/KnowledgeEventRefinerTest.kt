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
    fun underExtractionTriggersOneRecallRepairCall() = runBlocking {
        val many = (1..8).map {
            KnowledgeEvidenceCandidate("第${it}项重要变化发生", "第${it}项重要变化发生")
        }
        val chapterSource = many.joinToString("。") { it.quote } + "。"
        val first = """
            <EVENT_LIST>
              <EVENT evidence="第1项重要变化发生" participants="甲">第1项变化</EVENT>
            </EVENT_LIST>
        """.trimIndent()
        val repaired = """
            <EVENT_LIST>
              <EVENT evidence="第1项重要变化发生" participants="甲">第1项变化</EVENT>
              <EVENT evidence="第2项重要变化发生" participants="乙">第2项变化</EVENT>
              <EVENT evidence="第3项重要变化发生" participants="丙">第3项变化</EVENT>
            </EVENT_LIST>
        """.trimIndent()
        val generator = SequenceGenerator(listOf(first, repaired))
        val result = KnowledgeEventRefiner.refine(
            generator = generator,
            bookTitle = "测试书",
            chapter = BookChapter(0, "第一章", chapterSource),
            chapterSummary = "本章连续发生多项状态变化。",
            candidates = many,
            softMax = 5,
            attempt = 1,
        )
        assertFalse(result.failed)
        assertEquals(3, result.events.size)
        assertEquals(2, generator.calls)
    }

    @Test
    fun usesDeterministicFallbackWhenRepairStillUnderExtracts() = runBlocking {
        val many = (1..12).map {
            KnowledgeEvidenceCandidate(
                quote = "发现第${it}条重要线索",
                text = "发现第${it}条重要线索",
                eventType = "discovery",
                participants = listOf("甲", "乙"),
            )
        }
        val chapterSource = many.joinToString("。") { it.quote } + "。"
        val first = """
            <EVENT_LIST>
              <EVENT evidence="发现第1条重要线索" participants="甲|乙">发现第1条线索</EVENT>
            </EVENT_LIST>
        """.trimIndent()
        val repaired = """
            <EVENT_LIST>
              <EVENT evidence="发现第1条重要线索" participants="甲|乙">发现第1条线索</EVENT>
              <EVENT evidence="发现第2条重要线索" participants="甲|乙">发现第2条线索</EVENT>
            </EVENT_LIST>
        """.trimIndent()
        val generator = SequenceGenerator(listOf(first, repaired))
        val result = KnowledgeEventRefiner.refine(
            generator = generator,
            bookTitle = "测试书",
            chapter = BookChapter(0, "第一章", chapterSource),
            chapterSummary = "本章发现多条线索。",
            candidates = many,
            softMax = 5,
            attempt = 1,
        )
        assertFalse(result.failed)
        assertEquals("heuristic_fallback", result.method)
        assertEquals(5, result.events.size)
        assertEquals(2, generator.calls)
    }

    @Test
    fun heuristicRecognizesMicroActionsAfterParticipantPrefix() {
        val candidates = listOf(
            KnowledgeEvidenceCandidate(
                quote = "许琴进入会议室",
                text = "许琴进入会议室",
                participants = listOf("许琴"),
            ),
            KnowledgeEvidenceCandidate(
                quote = "许秀云拒绝郑百如复婚",
                text = "许秀云拒绝郑百如复婚",
                participants = listOf("许秀云", "郑百如"),
                eventType = "state_change",
            ),
        )
        val selected = KnowledgeEventRefiner.heuristicSelect(candidates, softMax = 1)
        assertEquals(listOf("许秀云拒绝郑百如复婚"), selected.map { it.text })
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
}
