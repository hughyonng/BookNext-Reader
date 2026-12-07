package com.booknext.app.ai

import com.booknext.app.data.local.db.KnowledgeConfidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeChunkPromptsTest {
    @Test
    fun parsesPerChapterStructuredOutputAndBlockSummary() {
        val raw = """
            <BLOCK_SUMMARY>主角进入宗门并结识师兄。</BLOCK_SUMMARY>
            <CH id="0">
              <SUMMARY evidence="林风拜入青云宗">林风拜入青云宗。</SUMMARY>
              <EVENT evidence="林风拜入青云宗" participants="林风|张师兄" type="explicit" confidence="high">林风成为外门弟子</EVENT>
              <CHAR name="林风" role="外门弟子" evidence="林风拜入青云宗"/>
            </CH>
            <CH id="1">
              <SUMMARY evidence="张师兄带他熟悉山路">张师兄带林风熟悉宗门。</SUMMARY>
              <CHAR name="张师兄" role="师兄" evidence="张师兄带他熟悉山路"/>
            </CH>
        """.trimIndent()
        val parsed = KnowledgeChunkPrompts.parse(raw, listOf(0, 1))
        assertTrue(parsed.issues.isEmpty())
        assertEquals(2, parsed.chapters.size)
        assertEquals("林风", parsed.chapters[0].characters.single().name)
        assertEquals(KnowledgeConfidence.MEDIUM.name, parsed.chapters[0].characters.single().confidence)
        assertEquals(listOf("林风", "张师兄"), parsed.chapters[0].events.single().participants)
        assertEquals("林风拜入青云宗", parsed.chapters[0].events.single().quote)
        assertEquals("林风成为外门弟子", parsed.chapters[0].events.single().text)
        assertEquals("主角进入宗门并结识师兄。", parsed.blockSummary)
    }

    @Test
    fun reportsMissingAndRepeatedChapters() {
        val raw = """
            <CH id="0"><SUMMARY evidence="原文">摘要</SUMMARY></CH>
            <CH id="0"><SUMMARY evidence="原文">重复</SUMMARY></CH>
        """.trimIndent()
        val parsed = KnowledgeChunkPrompts.parse(raw, listOf(0, 1))
        assertTrue(parsed.issues.any { it.contains("重复") })
        assertTrue(parsed.issues.any { it.contains("章节集合不一致") })
    }

    @Test
    fun evidenceMustExistInOriginalText() {
        val source = "林风拜入青云宗，成为外门弟子。"
        assertTrue(KnowledgeEvidenceMatcher.verify(source, "林风拜入青云宗").found)
        assertFalse(KnowledgeEvidenceMatcher.verify(source, "林风成为掌门").found)
    }
}
