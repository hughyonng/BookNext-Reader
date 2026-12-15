package com.booknext.app.ai

import com.booknext.app.data.local.db.ChapterIdentityEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgePassageChunkerTest {
    private fun chapter(text: String, index: Int = 3) = BookChapter(
        index = index,
        title = "第${index + 1}章 测试",
        text = text,
        href = "chapter-$index.xhtml",
    )

    private fun identity(chapter: BookChapter, hash: String = "hash") = ChapterIdentityEntity(
        bookId = "book",
        stableChapterId = "stable-${chapter.index}",
        chapterIndex = chapter.index,
        title = chapter.title,
        normalizedContentHash = hash,
        normalizedCharCount = chapter.text.length,
        sourceHref = chapter.href,
        charStart = 0,
        charEnd = chapter.text.length.toLong(),
    )

    @Test
    fun chunksStayInsideChapterAndKeepExactOffsets() {
        val raw = buildString {
            repeat(600) { append("工作组在村里调查。") }
        }
        val source = chapter(raw)
        val chunks = KnowledgePassageChunker.split(source, identity(source))
        assertTrue(chunks.size >= 5)
        assertTrue(chunks.all { it.chapterIndex == source.index })
        assertTrue(chunks.all { raw.substring(it.charStart, it.charEnd) == it.text })
        assertTrue(chunks.zipWithNext().all { (a, b) -> a.charEnd <= b.charStart })
    }

    @Test
    fun chunkIdsAreStableForSameChapterContent() {
        val source = chapter("第一段。".repeat(500))
        val first = KnowledgePassageChunker.split(source, identity(source))
        val second = KnowledgePassageChunker.split(source, identity(source))
        assertEquals(first.map { it.passageId }, second.map { it.passageId })
    }

    @Test
    fun changedChapterHashChangesPassageIds() {
        val source = chapter("第一段。".repeat(500))
        val first = KnowledgePassageChunker.split(source, identity(source, "hash-a"))
        val second = KnowledgePassageChunker.split(source, identity(source, "hash-b"))
        assertNotEquals(first.first().passageId, second.first().passageId)
    }

    @Test
    fun sentenceBoundaryIsPreferredInsideHardLimit() {
        val text = "甲".repeat(580) + "。" + "乙".repeat(400) + "。"
        val chunks = KnowledgePassageChunker.split(chapter(text), identity(chapter(text)))
        assertTrue(chunks.first().text.endsWith("。"))
    }

    @Test
    fun shortNaturalParagraphsAreMergedWithoutBeingSplit() {
        val paragraphs = listOf(
            "甲".repeat(280) + "。",
            "乙".repeat(280) + "。",
            "丙".repeat(280) + "。",
        )
        val source = chapter(paragraphs.joinToString("\n"))
        val chunks = KnowledgePassageChunker.split(source, identity(source))
        assertEquals(2, chunks.size)
        assertEquals(paragraphs[0] + "\n" + paragraphs[1], chunks[0].text)
        assertEquals(paragraphs[2], chunks[1].text)
    }

    @Test
    fun oversizedParagraphSplitsOnlyAtSentenceBoundariesWithinHardLimit() {
        val sentence = "工作组在村里调查生产情况。"
        val raw = sentence.repeat(120)
        val source = chapter(raw)
        val chunks = KnowledgePassageChunker.split(source, identity(source))
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.text.length <= KnowledgePassageChunker.MAX_CHARS })
        assertTrue(chunks.dropLast(1).all { it.text.endsWith("。") })
        assertTrue(chunks.all { raw.substring(it.charStart, it.charEnd) == it.text })
    }

    @Test
    fun boundedOverlapAndSurrogatePairsKeepRawSpans() {
        val raw = "甲".repeat(599) + "🌙" + "乙".repeat(290)
        val source = chapter(raw)
        val hits = KnowledgePassageChunker.split(source, identity(source), overlapChars = 60)
        assertTrue(hits.size >= 2)
        assertTrue(hits[0].charEnd > hits[1].charStart)
        assertTrue(hits.all { !it.text.first().isLowSurrogate() && !it.text.last().isHighSurrogate() })
        assertTrue(hits.all { it.text == raw.substring(it.charStart, it.charEnd) && it.text.length <= 600 })
    }
}
