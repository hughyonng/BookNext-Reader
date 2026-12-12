package com.booknext.app.ai

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeSemanticChunkerTest {
    private fun passage(text: String) = KnowledgePassage(
        passageId = "parent",
        bookId = "book",
        stableChapterId = "chapter",
        chapterIndex = 0,
        chapterTitle = "第一章",
        sourceKind = KnowledgeChapterSourceKind.BODY,
        sourceHref = "chapter.xhtml",
        passageIndex = 0,
        charStart = 100,
        charEnd = 100 + text.length,
        contentHash = "hash",
        text = text,
    )

    @Test
    fun similarSentencesMergeAndLowSimilarityStartsNewChunk() = runBlocking {
        val first = "甲".repeat(20) + "。"
        val second = "乙".repeat(20) + "。"
        val third = "丙".repeat(20) + "。"
        val source = passage(first + second + third)
        val chunks = KnowledgeSemanticChunker.split(
            passage = source,
            budget = KnowledgeEmbeddingChunker.Budget(
                targetTokens = 30,
                hardTokens = 60,
                minTokens = 10,
            ),
            countTokens = { it.length },
            embedUnit = { text ->
                if (text.startsWith("丙")) floatArrayOf(0f, 1f) else floatArrayOf(1f, 0f)
            },
        )

        assertEquals(2, chunks.size)
        assertEquals(first + second, chunks[0].text)
        assertEquals(third, chunks[1].text)
        assertTrue(chunks.all { it.tokenCount <= 60 })
        assertTrue(chunks.all { source.text.substring(it.charStart - 100, it.charEnd - 100) == it.text })
    }

    @Test
    fun semanticChunksStillHonorHardTokenLimit() = runBlocking {
        val sentence = "甲".repeat(24) + "。"
        val source = passage(sentence.repeat(6))
        val chunks = KnowledgeSemanticChunker.split(
            passage = source,
            budget = KnowledgeEmbeddingChunker.Budget(
                targetTokens = 30,
                hardTokens = 40,
                minTokens = 8,
            ),
            countTokens = { it.length },
            embedUnit = { floatArrayOf(1f, 0f) },
        )

        assertTrue(chunks.size >= 3)
        assertTrue(chunks.all { it.tokenCount <= 40 })
        assertEquals(
            source.text.filterNot { it.isWhitespace() },
            chunks.joinToString("") { it.text }.filterNot { it.isWhitespace() },
        )
    }

    @Test
    fun shortPassageRemainsOneChunk() = runBlocking {
        val source = passage("短句。")
        val chunks = KnowledgeSemanticChunker.split(
            passage = source,
            budget = KnowledgeEmbeddingChunker.Budget(
                targetTokens = 30,
                hardTokens = 40,
                minTokens = 8,
            ),
            countTokens = { it.length },
            embedUnit = { floatArrayOf(1f, 0f) },
        )

        assertEquals(1, chunks.size)
        assertEquals("短句。", chunks.single().text)
    }
}
