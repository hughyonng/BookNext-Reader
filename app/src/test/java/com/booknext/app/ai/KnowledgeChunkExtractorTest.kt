package com.booknext.app.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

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
    fun invalidEventIsDroppedWithoutDiscardingValidChapter() = kotlinx.coroutines.runBlocking {
        val raw = """
            <CH id="0">
              <SUMMARY>林风拜入青云宗。</SUMMARY>
              <EVENT evidence="林风成为掌门">模型编造的事件</EVENT>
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
        assertFalse(result.failed)
        assertEquals("success_with_drops", result.resultCategory)
        assertTrue(result.draft?.chapters?.single()?.events.isNullOrEmpty())
        assertEquals("林风", result.draft?.chapters?.single()?.characters?.single()?.name)
    }

    @Test
    fun tooShortEventEvidenceIsDropped() = kotlinx.coroutines.runBlocking {
        val raw = """
            <CH id="0">
              <SUMMARY>林风拜入青云宗。</SUMMARY>
              <EVENT evidence="林风">太短的事件证据</EVENT>
            </CH>
        """.trimIndent()
        val result = KnowledgeChunkExtractor.extract(
            generator = FakeGenerator(raw),
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", "林风拜入青云宗，成为外门弟子。")),
            includeBlockSummary = false,
        )
        assertFalse(result.failed)
        assertEquals("success_with_drops", result.resultCategory)
        assertTrue(result.draft?.chapters?.single()?.events.isNullOrEmpty())
    }

    private class FakeGenerator(private val raw: String) : TextGenerator {
        override val label = "fake"
        override val cacheTag = "fake"
        override fun stream(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiChunk> = flow {
            emit(AiChunk.Text(raw))
            emit(AiChunk.Done)
        }
    }
}
