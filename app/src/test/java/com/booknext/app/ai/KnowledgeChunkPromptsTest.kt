package com.booknext.app.ai

import com.booknext.app.data.local.db.KnowledgeConfidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeChunkPromptsTest {
    @Test
    fun localBasicPromptOmitsEvents() {
        val messages = KnowledgeChunkPrompts.messages(
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", "韩立走进山洞。")),
            includeBlockSummary = false,
            includeEvents = false,
        )

        assertEquals(false, messages[0].content.contains("<EVENT evidence="))
        assertEquals(false, messages[1].content.contains("<EVENT evidence="))
        assertEquals(true, messages[0].content.contains("不要输出 EVENT"))
    }

    @Test
    fun parsesPerChapterStructuredOutputAndBlockSummary() {
        val raw = """
            <BLOCK_SUMMARY>主角进入宗门并结识师兄。</BLOCK_SUMMARY>
            <CH id="0">
              <SUMMARY>林风拜入青云宗。</SUMMARY>
              <EVENT evidence="林风拜入青云宗" participants="林风|张师兄" type="explicit" confidence="high">林风成为外门弟子</EVENT>
              <CHAR name="林风" role="外门弟子"/>
            </CH>
            <CH id="1">
              <SUMMARY>张师兄带林风熟悉宗门。</SUMMARY>
              <CHAR name="张师兄" role="师兄"/>
            </CH>
        """.trimIndent()
        val parsed = KnowledgeChunkPrompts.parse(raw, listOf(0, 1))
        assertTrue(parsed.issues.isEmpty())
        assertEquals(2, parsed.chapters.size)
        assertEquals("林风", parsed.chapters[0].characters.single().name)
        assertEquals(KnowledgeConfidence.HIGH.name, parsed.chapters[0].characters.single().confidence)
        assertEquals(listOf("林风", "张师兄"), parsed.chapters[0].events.single().participants)
        assertEquals("林风拜入青云宗", parsed.chapters[0].events.single().quote)
        assertEquals("林风成为外门弟子", parsed.chapters[0].events.single().text)
        assertEquals("主角进入宗门并结识师兄。", parsed.blockSummary)
    }

    @Test
    fun reportsMissingAndRepeatedChapters() {
        val raw = """
            <CH id="0"><SUMMARY>摘要</SUMMARY></CH>
            <CH id="0"><SUMMARY>重复</SUMMARY></CH>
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

    @Test
    fun parsesChapterTagWithAdditionalAttributesAndChineseSeparators() {
        val raw = """
            <CH title="第一章" id="0" confidence="high">
              <SUMMARY>摘要</SUMMARY>
              <EVENT evidence="林风拜入青云宗" participants="林风、张师兄">入门</EVENT>
              <CHAR name="林风" aliases="小林、风哥"/>
            </CH>
        """.trimIndent()
        val parsed = KnowledgeChunkPrompts.parse(raw, listOf(0))
        assertTrue(parsed.issues.isEmpty())
        assertEquals(listOf("林风", "张师兄"), parsed.chapters.single().events.single().participants)
        assertEquals(listOf("小林", "风哥"), parsed.chapters.single().characters.single().aliases)
    }

    @Test
    fun parsesEndAnchorFromChapterTag() {
        val raw = """
            <CH id="1" end_anchor="本章最后一句原文">
              <SUMMARY>摘要</SUMMARY>
              <NO_EVENTS/>
            </CH>
        """.trimIndent()
        val parsed = KnowledgeChunkPrompts.parse(raw, listOf(0))
        assertEquals("本章最后一句原文", parsed.chapters.single().endAnchor)
    }

    @Test
    fun promptOnlyRequiresEvidenceForEvents() {
        val prompt = KnowledgeChunkPrompts.messages(
            title = "测试书",
            author = "作者",
            chapters = listOf(BookChapter(0, "第一章", "林风拜入青云宗。")),
            includeBlockSummary = false,
        ).joinToString("\n") { it.content }
        assertTrue(prompt.contains("<SUMMARY>"))
        assertTrue(prompt.contains("<CHAR name=\"人物名\""))
        assertFalse(prompt.contains("<SUMMARY evidence="))
        assertFalse(Regex("<CHAR name=\"人物名\"[^>]*evidence=").containsMatchIn(prompt))
        assertTrue(prompt.contains("<EVENT evidence="))
        assertTrue(prompt.contains("单一专名"))
        assertTrue(prompt.contains("逐字复制"))
        assertTrue(prompt.contains("ITEM 输出剧情物品候选"))
        assertTrue(prompt.contains("而不是在第一次出现时判定它是否重要"))
        assertTrue(prompt.contains("后续由质量分级决定是否进入核心图谱"))
        assertTrue(prompt.contains("普通物件，只要发生了上述状态动作"))
        assertTrue(prompt.contains("事件数量不是配额"))
        assertFalse(prompt.contains("3～8"))
        assertTrue(prompt.contains("end_anchor=\"本章末尾6～30字的连续原文\""))
        assertTrue(prompt.contains("不要把一个场景拆成走路、坐下、看人"))
    }

    @Test
    fun localBatchIdsMapBackToRealChapterIndices() {
        val raw = """
            <CH id="1"><SUMMARY>第一段摘要</SUMMARY></CH>
            <CH id="2"><SUMMARY>第二段摘要</SUMMARY></CH>
        """.trimIndent()
        val parsed = KnowledgeChunkPrompts.parse(raw, listOf(270, 271))
        assertTrue(parsed.issues.isEmpty())
        assertEquals(listOf(270, 271), parsed.chapters.map { it.chapterIndex })
    }

    @Test
    fun promptUsesLocalSourceIds() {
        val prompt = KnowledgeChunkPrompts.messages(
            title = "测试书",
            author = "作者",
            chapters = listOf(
                BookChapter(270, "第271章", "甲"),
                BookChapter(271, "第272章", "乙"),
            ),
            includeBlockSummary = false,
        ).joinToString("\n") { it.content }
        assertTrue(prompt.contains("<SOURCE id=\"1\" title=\"第271章\">"))
        assertTrue(prompt.contains("<SOURCE id=\"2\" title=\"第272章\">"))
        assertFalse(prompt.contains("<SOURCE id=\"270\""))
    }

    @Test
    fun localPassPromptsKeepEachPassSmall() {
        val chapter = BookChapter(0, "第一章", "林风拜入青云宗。张师兄带他走进大殿。")
        val first = KnowledgeChunkPrompts.localPassMessages(
            title = "测试书",
            author = "作者",
            chapter = chapter,
            pass = KnowledgeLocalPass.SUMMARY_AND_CHARACTERS,
        ).joinToString("\n") { it.content }
        val second = KnowledgeChunkPrompts.localPassMessages(
            title = "测试书",
            author = "作者",
            chapter = chapter,
            pass = KnowledgeLocalPass.WORLD_ENTITIES,
            knownCharacters = listOf("林风"),
        ).joinToString("\n") { it.content }
        val third = KnowledgeChunkPrompts.localPassMessages(
            title = "测试书",
            author = "作者",
            chapter = chapter,
            pass = KnowledgeLocalPass.EVENTS,
            knownCharacters = listOf("林风"),
        ).joinToString("\n") { it.content }

        assertTrue(first.contains("<SUMMARY>"))
        assertTrue(first.contains("<CHAR name="))
        assertTrue(first.contains("如果本章采用第一人称叙述，必须输出叙述者"))
        assertFalse(first.contains("<EVENT evidence="))
        assertTrue(second.contains("<PLACE name="))
        assertTrue(second.contains("<FACTION name="))
        assertTrue(second.contains("<ITEM name=\"具体物品候选或专名\""))
        assertTrue(second.contains("普通物件只要被获得、失去、交接"))
        assertTrue(second.contains("上一轮已提取的主要人物：林风"))
        assertFalse(second.contains("<EVENT evidence="))
        assertTrue(third.contains("<EVENT evidence="))
        assertTrue(third.contains("至少有一个本章原文出现的有名人物参与"))
        assertTrue(third.contains("人物关系、人物认知、目标或决定"))
        assertTrue(third.contains("单人做出的决定"))
        assertTrue(third.contains("不设每章事件数量配额"))
        assertFalse(third.contains("3～8"))
        assertTrue(third.contains("participants 填归一后的人物名"))
        assertTrue(third.contains("上一轮已提取的主要人物：林风"))
        assertFalse(third.contains("<SUMMARY>"))
    }

    @Test
    fun eventPresenceUsesStateChangeInsteadOfGenericActions() {
        val prompt = KnowledgeChunkPrompts.eventPresenceMessages(
            title = "测试书",
            author = "作者",
            chapter = BookChapter(0, "第一章", "林风拜入青云宗。"),
        ).joinToString("\n") { it.content }

        assertTrue(prompt.contains("至少改变一项"))
        assertTrue(prompt.contains("人物关系、人物认知"))
        assertFalse(prompt.contains("动作、对话、冲突、发现、旅行或状态变化"))
    }
}
