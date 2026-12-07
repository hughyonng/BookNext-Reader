package com.booknext.app.ai

import org.junit.Assert.assertFalse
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
              <SUMMARY evidence="林风拜入青云宗">林风拜入青云宗。</SUMMARY>
              <EVENT evidence="林风拜入青云宗">林风成为外门弟子</EVENT>
              <CHAR name="林风" role="外门弟子" evidence="林风拜入青云宗"/>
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
    fun rejectsEvidenceNotPresentInSource() = kotlinx.coroutines.runBlocking {
        val raw = """
            <CH id="0">
              <SUMMARY evidence="林风成为掌门">摘要</SUMMARY>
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
        assertTrue(result.errorMessage.orEmpty().contains("不在原文"))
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
