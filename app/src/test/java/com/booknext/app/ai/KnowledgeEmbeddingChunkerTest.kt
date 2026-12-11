package com.booknext.app.ai

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeEmbeddingChunkerTest {
    private val passage = KnowledgePassage(
        passageId = "passage-1",
        bookId = "book",
        stableChapterId = "chapter-1",
        chapterIndex = 0,
        chapterTitle = "第一章",
        sourceKind = KnowledgeChapterSourceKind.BODY,
        sourceHref = "chapter-1.xhtml",
        passageIndex = 0,
        charStart = 100,
        charEnd = 500,
        contentHash = "parent-hash",
        text = "",
    )

    @Test
    fun shortPassageStaysWhole() = runBlocking {
        val text = "工作组进村调查生产情况。"
        val chunks = KnowledgeEmbeddingChunker.split(
            passage.copy(text = text, charEnd = 100 + text.length),
            KnowledgeEmbeddingChunker.Budget(targetTokens = 20, hardTokens = 30, minTokens = 5),
        ) { it.length }

        assertEquals(1, chunks.size)
        assertEquals(text, chunks.single().text)
        assertEquals(100, chunks.single().charStart)
        assertEquals(100 + text.length, chunks.single().charEnd)
    }

    @Test
    fun longPassageSplitsAtSentenceBoundariesAndKeepsCoverage() = runBlocking {
        val text = buildString {
            repeat(12) { append("第${it + 1}句：工作组在村里调查粮食生产情况。") }
        }
        val budget = KnowledgeEmbeddingChunker.Budget(
            targetTokens = 28,
            hardTokens = 36,
            minTokens = 8,
        )
        val chunks = KnowledgeEmbeddingChunker.split(
            passage.copy(text = text, charEnd = 100 + text.length),
            budget,
        ) { it.length }

        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.tokenCount <= budget.hardTokens })
        assertTrue(chunks.dropLast(1).all { it.text.endsWith("。") })
        assertEquals(
            text.filterNot { it.isWhitespace() },
            chunks.joinToString("") { it.text }.filterNot { it.isWhitespace() },
        )
    }

    @Test
    fun aSingleOversizedSentenceIsSplitWithoutLosingCharacters() = runBlocking {
        val text = "甲".repeat(120)
        val chunks = KnowledgeEmbeddingChunker.split(
            passage.copy(text = text, charEnd = 100 + text.length),
            KnowledgeEmbeddingChunker.Budget(targetTokens = 20, hardTokens = 28, minTokens = 6),
        ) { it.length }

        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.text.length <= 28 })
        assertEquals(text, chunks.joinToString("") { it.text })
    }

    @Test
    fun vectorIdsAreStableAndModelIndependent() = runBlocking {
        val text = "甲".repeat(80)
        val source = passage.copy(text = text, charEnd = 100 + text.length)
        val budget = KnowledgeEmbeddingChunker.Budget(targetTokens = 20, hardTokens = 30, minTokens = 6)
        val first = KnowledgeEmbeddingChunker.split(source, budget) { it.length }
        val second = KnowledgeEmbeddingChunker.split(source, budget) { it.length }

        assertEquals(first.map { it.vectorId }, second.map { it.vectorId })
        assertEquals(first.size, first.map { it.vectorId }.distinct().size)
        assertNotEquals(first.first().vectorId, source.passageId)
    }
}
