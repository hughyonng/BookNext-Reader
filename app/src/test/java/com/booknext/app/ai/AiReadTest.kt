package com.booknext.app.ai

import com.booknext.app.ui.reader.MdBlock
import com.booknext.app.ui.reader.MdBlocks
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 第 3 轮第二批：AI 解读完整版、问这本书、章节工具、自定义指令、保存对话 */
class BookCorpusTest {
    private fun chapters() = listOf(
        BookChapter(0, "第一回", "贾宝玉衔玉而生。林黛玉进贾府，见过外祖母。"),
        BookChapter(1, "第二回", "刘姥姥进大观园，闹出许多笑话。众人大笑。"),
        BookChapter(2, "第三回", "宝玉挨打，众人来探望。"),
    )

    @Test fun nearPositionFallsBackToRecentlyRead() {
        val ps = BookCorpus.split(chapters(), 40)
        // 读到第二回末尾：取已读部分的最后几段，不含第三回（防剧透）
        val near = BookCorpus.nearPosition(ps, ReadPos(1, 1.0), 2)
        assertEquals(2, near.size)
        assertTrue(near.all { it.chapter <= 1 })
        assertEquals(1, near.last().chapter)
        // 没有已读位置时不能暴露开头正文；只有不限制进度时才取开头
        assertTrue(BookCorpus.nearPosition(ps, ReadPos(-1, 0.0), 2).isEmpty())
        assertEquals(ps.take(3), BookCorpus.nearPosition(ps, null, 3))
        // 边界：空书、k=0
        assertTrue(BookCorpus.nearPosition(emptyList(), ReadPos(0, 0.5)).isEmpty())
        assertTrue(BookCorpus.nearPosition(ps, ReadPos(0, 0.5), 0).isEmpty())
        // 笼统问题关键词检索搜不到，正是要用兜底的场景
        assertTrue(BookCorpus.search("到目前为止讲了什么？", ps).isEmpty())
    }

    @Test fun cleanTextDecodesEntities() {
        assertEquals("a & b “c” 中", BookCorpus.cleanText("a &amp;  b &ldquo;c&rdquo;\n&#20013;"))
        assertEquals("x", BookCorpus.cleanText("  x &#99999999; "))
        assertEquals("", BookCorpus.cleanText("   "))
    }

    @Test fun knowledgeTextKeepsParagraphBoundaries() {
        assertEquals(
            "第一段 & 说明\n\n第二段 “引文”",
            BookCorpus.cleanTextPreservingParagraphs(
                "  第一段 &amp;   说明 \r\n\r\n\r\n 第二段 &ldquo;引文&rdquo;  ",
            ),
        )
    }

    @Test fun splitKeepsAllTextAndBreaksAtSentenceEnd() {
        val text = "一二三四五六七八九。".repeat(100)
        val ps = BookCorpus.split(listOf(BookChapter(0, "", text)), 360)
        assertEquals(text, ps.joinToString("") { it.text })
        assertTrue(ps.all { it.text.length <= 360 + 180 })
        assertTrue(ps.dropLast(1).all { it.text.endsWith("。") })
        assertEquals(ps.indices.toList(), ps.map { it.id })
        assertEquals(0.0, ps.first().progression, 1e-9)
    }

    @Test fun splitSkipsEmptyChaptersAndRejectsTinySize() {
        assertTrue(BookCorpus.split(listOf(BookChapter(0, "", "  "))).isEmpty())
        assertTrue(BookCorpus.split(emptyList()).isEmpty())
        val failed = runCatching { BookCorpus.split(chapters(), 10) }.isFailure
        assertTrue(failed)
    }

    @Test fun spoilerGuardOnlyKeepsReadPassages() {
        val ps = BookCorpus.split(chapters())
        val pos = ReadPos(1, 0.0)
        val read = BookCorpus.readOnly(ps, pos)
        assertTrue(read.all { it.chapter < 1 })
        assertTrue(read.any { it.chapter == 0 })
        assertFalse(read.any { it.chapter == 1 })
        assertFalse(read.any { it.chapter == 2 })
        assertEquals(ps, BookCorpus.readOnly(ps, null))
        assertFalse(BookCorpus.isRead(ps.last(), ReadPos(0, 1.0)))
    }

    @Test fun tokensChineseBigramsAndWords() {
        assertEquals(listOf("红楼", "楼梦"), BookCorpus.tokens("红楼梦"))
        assertEquals(listOf("人"), BookCorpus.tokens("人"))
        assertEquals(listOf("hello", "world", "cat"), BookCorpus.tokens("Hello, World! the cat"))
        assertEquals(listOf("2026"), BookCorpus.tokens("2026"))
        assertTrue(BookCorpus.tokens("？！，。").isEmpty())
        assertFalse("什么" in BookCorpus.tokens("这是什么"))
    }

    @Test fun searchRanksRelevantPassageFirst() {
        val ps = BookCorpus.split(chapters())
        assertEquals(0, BookCorpus.search("林黛玉进贾府", ps).first().chapter)
        assertEquals(1, BookCorpus.search("刘姥姥", ps).first().chapter)
        assertTrue(BookCorpus.search("火星探测器", ps).isEmpty())
        assertTrue(BookCorpus.search("", ps).isEmpty())
        assertTrue(BookCorpus.search("宝玉", emptyList()).isEmpty())
        assertEquals(1, BookCorpus.search("宝玉", ps, 1).size)
        // 防剧透：只在第一回里搜，第三回的「宝玉挨打」不会出现
        val guarded = BookCorpus.search("宝玉挨打", BookCorpus.readOnly(ps, ReadPos(0, 1.0)))
        assertTrue(guarded.all { it.chapter == 0 })
    }

    private fun hundreds(n: Int) = (0 until n).map { Passage(it, 0, "", it * 100, "字".repeat(100), n * 100) }

    @Test fun sampleEvenlyRespectsBudgetAndOrder() {
        val ps = hundreds(10)
        val s = BookCorpus.sampleEvenly(ps, 300)
        assertEquals(listOf(0, 3, 6), s.map { it.id })
        assertTrue(s.sumOf { it.text.length } <= 300)
        assertEquals(ps, BookCorpus.sampleEvenly(ps, 5000))
        assertTrue(BookCorpus.sampleEvenly(emptyList(), 100).isEmpty())
        assertTrue(BookCorpus.sampleEvenly(ps, 0).isEmpty())
    }

    @Test fun recapKeepsMostRecentPassage() {
        val r = BookCorpus.recapMaterial(hundreds(10), 400)
        assertEquals(9, r.last().id)
        assertEquals(listOf(0, 3, 6, 9), r.map { it.id })
        assertTrue(BookCorpus.recapMaterial(emptyList(), 400).isEmpty())
    }

    @Test fun chapterMaterialStopsAtReadPosition() {
        val ps = hundreds(10)
        val m = BookCorpus.chapterMaterial(ps, 0, ReadPos(0, 0.5), 10_000)
        assertTrue(m.all { it.progression <= 0.5 })
        assertEquals(5, m.size)
        assertTrue(m.none { it.start == 500 })
        assertEquals(10, BookCorpus.chapterMaterial(ps, 0, null, 10_000).size)
        assertTrue(BookCorpus.chapterMaterial(ps, 3, null, 10_000).isEmpty())
    }

    @Test fun txtBlocksAndPositions() {
        val lines = (0 until 250).map { "第 $it 行。" }
        val ch = BookCorpus.txtChapters(lines, listOf(0 to "第一章", 130 to "第二章"), 120)
        assertEquals(3, ch.size)
        assertEquals(listOf("第一章", "第一章", "第二章"), ch.map { it.title })
        assertTrue(ch[0].text.startsWith("第 0 行。"))
        val pos = BookCorpus.txtPos(130, 120)
        assertEquals(1, pos.chapter)
        assertEquals(130, BookCorpus.txtLine(pos.chapter, pos.progression, 250, 120))
        assertEquals(249, BookCorpus.txtLine(9, 1.0, 250, 120))
        assertEquals(0, BookCorpus.txtLine(0, 0.0, 0, 120))
        assertEquals("开头", BookCorpus.txtChapters(listOf("a"), emptyList()).first().title)
    }

    // B1 新增：统一的章节标题识别——和 TxtToEpubConverter 原来那套正则覆盖的样式保持一致
    @Test fun isChapterTitleLineMatchesKnownStyles() {
        assertTrue(BookCorpus.isChapterTitleLine("第一章 雾茫茫"))
        assertTrue(BookCorpus.isChapterTitleLine("第 123 章"))
        assertTrue(BookCorpus.isChapterTitleLine("第一回"))
        assertTrue(BookCorpus.isChapterTitleLine("Chapter 5"))
        assertTrue(BookCorpus.isChapterTitleLine("CHAPTER 12"))
        assertTrue(BookCorpus.isChapterTitleLine("Part 2"))
        assertTrue(BookCorpus.isChapterTitleLine("卷三"))
        assertTrue(BookCorpus.isChapterTitleLine("序章"))
        assertTrue(BookCorpus.isChapterTitleLine("终章"))
        assertTrue(BookCorpus.isChapterTitleLine("尾声"))
        assertTrue(BookCorpus.isChapterTitleLine("楔子"))
        assertTrue(BookCorpus.isChapterTitleLine("番外一"))
        // 不该命中的普通正文行、纯数字编号（这两种 TxtToEpubConverter 原来的正则也不认，统一后行为不变）
        assertFalse(BookCorpus.isChapterTitleLine("他走进了房间，心里有些紧张。"))
        assertFalse(BookCorpus.isChapterTitleLine("1. 开篇"))
        assertFalse(BookCorpus.isChapterTitleLine("一、开篇"))
        assertFalse(BookCorpus.isChapterTitleLine(""))
    }

    // ── 2026-12-05 第三轮复核修复新增：章节标题反查真实下标 + 位置型定位的就近回退 ──

    @Test fun chineseNumeralParsesCommonForms() {
        assertEquals(15, ChineseNumeral.parse("十五"))
        assertEquals(23, ChineseNumeral.parse("二十三"))
        assertEquals(1999, ChineseNumeral.parse("一千九百九十九"))
        assertEquals(1500, ChineseNumeral.parse("一千五百"))
        assertEquals(117, ChineseNumeral.parse("一百十七"))
        assertEquals(107, ChineseNumeral.parse("107"))
        assertEquals(0, ChineseNumeral.parse("零"))
        assertEquals(null, ChineseNumeral.parse(""))
        assertEquals(null, ChineseNumeral.parse("abc"))
    }

    @Test fun parseChapterTitleNumberHandlesArabicAndChinese() {
        assertEquals(107, BookCorpus.parseChapterTitleNumber("第107章 风起"))
        assertEquals(1999, BookCorpus.parseChapterTitleNumber("第一千九百九十九章"))
        assertEquals(23, BookCorpus.parseChapterTitleNumber("第二十三回"))
        assertEquals(null, BookCorpus.parseChapterTitleNumber("序章"))
        assertEquals(null, BookCorpus.parseChapterTitleNumber("风起云涌"))
    }

    @Test fun findChapterIndexByNumberPrefersTitleParseOverPositionalGuess() {
        // 真实案例：基督山伯爵因为前面插了扉页/版权页，"第一章"的下标是4不是0，偏移量还随章节递增
        val chapters = listOf(
            BookChapter(0, "扉页", ""), BookChapter(1, "版权页", ""), BookChapter(2, "译者序", ""), BookChapter(3, "目录", ""),
            BookChapter(4, "第一章 马赛来客", ""), BookChapter(5, "第二章 父与子", ""),
        )
        assertEquals(4, BookCorpus.findChapterIndexByNumber(chapters, 1))
        assertEquals(5, BookCorpus.findChapterIndexByNumber(chapters, 2))
        assertEquals(null, BookCorpus.findChapterIndexByNumber(chapters, 99))
    }

    @Test fun isThinOrNonContentDetectsEmptyShortAndNonContentTitles() {
        val thin = listOf(Passage(0, 0, "第一章", 0, "字".repeat(50), 50))
        assertTrue(BookCorpus.isThinOrNonContent(thin, "第一章"))
        assertTrue(BookCorpus.isThinOrNonContent(emptyList(), "第一章"))
        val thick = listOf(Passage(0, 0, "第一章", 0, "字".repeat(400), 400))
        assertFalse(BookCorpus.isThinOrNonContent(thick, "第一章"))
        // 内容本身足够长，但标题是非正文板块——译后记这个真实案例（基督山伯爵"结局有何不同"误取到这里）
        assertTrue(BookCorpus.isThinOrNonContent(thick, "译后记"))
        assertTrue(BookCorpus.isThinOrNonContent(thick, "版权声明"))
        assertTrue(BookCorpus.isThinOrNonContent(thick, "附录一"))
    }

    @Test fun chapterMaterialWithFallbackReturnsTargetWhenItHasContent() {
        val chapters = (0..5).map { BookChapter(it, "第${it + 1}章", "正文".repeat(200)) }
        val ps = BookCorpus.split(chapters)
        val m = BookCorpus.chapterMaterialWithFallback(ps, chapters, 2, BookCorpus.RetreatDirection.DECREASING_ONLY, null, 4000)
        assertNotNull(m)
        assertTrue(m!!.all { it.chapter == 2 })
    }

    @Test fun chapterMaterialWithFallbackRetreatsWhenTargetIsThin() {
        // 第3章（下标2）是空的版权页性质章节，往前退应该找到第2章（下标1）
        val chapters = listOf(
            BookChapter(0, "第一章", "正文".repeat(200)),
            BookChapter(1, "第二章", "正文".repeat(200)),
            BookChapter(2, "版权声明", ""),
        )
        val ps = BookCorpus.split(chapters)
        val m = BookCorpus.chapterMaterialWithFallback(ps, chapters, 2, BookCorpus.RetreatDirection.DECREASING_ONLY, null, 4000)
        assertNotNull(m)
        assertTrue(m!!.all { it.chapter == 1 })
    }

    @Test fun chapterMaterialWithFallbackRespectsGuardLimit() {
        // 防剧透：已读到第1章（下标0），目标在第3章（下标2）且是薄内容——往后找不能越过 guardLimit
        val chapters = listOf(
            BookChapter(0, "第一章", "正文".repeat(200)),
            BookChapter(1, "第二章", ""),
            BookChapter(2, "第三章", "正文".repeat(200)),
        )
        val ps = BookCorpus.split(chapters)
        val m = BookCorpus.chapterMaterialWithFallback(ps, chapters, 1, BookCorpus.RetreatDirection.INCREASING_ONLY, 0, 4000)
        assertNull(m) // 第三章内容虽然够，但越过了已读边界（guardLimit=0），不能用
    }

    @Test fun chapterMaterialWithFallbackReturnsNullWhenRadiusExhausted() {
        // 全部章节都是薄内容，回退半径（5章）内找不到，应该返回 null 而不是拼出不相关的结果
        val chapters = (0..3).map { BookChapter(it, "第${it + 1}章", "") }
        val ps = BookCorpus.split(chapters)
        val m = BookCorpus.chapterMaterialWithFallback(ps, chapters, 1, BookCorpus.RetreatDirection.DECREASING_THEN_INCREASING, null, 4000)
        assertNull(m)
    }
}

class AiCorpusTest {
    @Test fun publishPositionTitlesAndClear() {
        AiCorpus.clear()
        AiCorpus.publish("book1", listOf(BookChapter(0, "", "甲&amp;乙。", "ch1.xhtml"), BookChapter(1, "", "丙。")))
        val s = AiCorpus.state.value
        assertNotNull(s)
        assertEquals("甲&乙。", s!!.chapters[0].text)
        assertEquals("第 1 节", s.chapterTitle(0))
        assertEquals("ch1.xhtml", s.href(0))
        assertEquals("", s.href(1))
        AiCorpus.setTitles(mapOf(0 to "楔子"))
        assertEquals("楔子", AiCorpus.state.value!!.chapterTitle(0))
        assertEquals("楔子", AiCorpus.state.value!!.passages.first().title)
        AiCorpus.position(1, 1.7)
        assertEquals(ReadPos(1, 1.0), AiCorpus.state.value!!.pos)
        AiCorpus.clear("other")
        assertNotNull(AiCorpus.state.value)
        AiCorpus.clear("book1")
        assertNull(AiCorpus.state.value)
    }

    @Test fun unavailableGeneratorFails() = runBlocking {
        val chunks = UnavailableGenerator("没连接").stream(emptyList()).toList()
        assertEquals(listOf<AiChunk>(AiChunk.Failed("没连接", false)), chunks)
    }
}

class ReadPromptsTest {
    @Test fun detectKinds() {
        assertEquals(ContentKind.FOREIGN, ReadPrompts.detectKind("To be, or not to be, that is the question."))
        assertEquals(ContentKind.CLASSICAL, ReadPrompts.detectKind("学而时习之，不亦说乎？有朋自远方来，不亦乐乎？"))
        assertEquals(ContentKind.CLASSICAL, ReadPrompts.detectKind("床前明月光，疑是地上霜。举头望明月，低头思故乡。"))
        assertEquals(ContentKind.NOVEL, ReadPrompts.detectKind("“你来了？”他笑道。“我等你很久了。”她说道。"))
        assertEquals(ContentKind.NONFICTION, ReadPrompts.detectKind("因此，市场的本质是一种信息机制，经济学家认为价格反映了供求。"))
        assertEquals(ContentKind.GENERAL, ReadPrompts.detectKind("今天天气很好"))
        assertEquals(ContentKind.GENERAL, ReadPrompts.detectKind("   "))
        assertEquals(ContentKind.NOVEL, ReadPrompts.detectKind("他走了。", title = "三国演义"))
    }

    @Test fun verseNeedsEvenShortLines() {
        assertTrue(ReadPrompts.isVerse("白日依山尽，黄河入海流。"))
        assertFalse(ReadPrompts.isVerse("白日依山尽"))
        assertFalse(ReadPrompts.isVerse("我们今天去了公园，玩得很开心。"))
    }

    @Test fun explainMessagesFormat() {
        val ctx = Prompts.BookCtx("红楼梦", "曹雪芹", "第三回", "前文".repeat(1000), "所在段落")
        val msgs = ReadPrompts.explainMessages("满纸荒唐言", ctx, ContentKind.CLASSICAL, ExplainDepth.DETAILED, "多讲背景")
        assertEquals(2, msgs.size)
        val sys = msgs[0].content
        val user = msgs[1].content
        assertTrue(sys.contains("不透露"))
        assertTrue(sys.contains("多讲背景"))
        assertTrue(user.contains("《红楼梦》"))
        assertTrue(user.contains("**一句话**"))
        assertTrue(user.contains(ReadPrompts.FOLLOW_MARK))
        assertTrue(user.contains(ReadPrompts.angles(ContentKind.CLASSICAL)))
        assertTrue(user.contains("500～800"))
        assertTrue(user.contains("【所在段落】"))
        // 前文最多约 1500 字
        assertTrue(user.length < 2500)
        val brief = ReadPrompts.explainMessages("x", Prompts.BookCtx(), ContentKind.GENERAL, ExplainDepth.BRIEF)
        assertTrue(brief[1].content.contains("220 字"))
        assertFalse(brief[0].content.contains("长期要求"))
    }

    @Test fun parseAnswerSplitsParts() {
        val raw = "**一句话**：人生在于选择。\n\n**人物**\n内容A\n\n【追问】\n- 问题一？\n- 问题二？\n3. 问题三？\n- 问题四"
        val p = ReadPrompts.parseAnswer(raw)
        assertEquals("人生在于选择。", p.oneLine)
        assertTrue(p.body.startsWith("**人物**"))
        assertFalse(p.body.contains("追问"))
        assertEquals(listOf("问题一？", "问题二？", "问题三？"), p.followUps)
    }

    @Test fun parseAnswerVariants() {
        val p = ReadPrompts.parseAnswer("**一句话：**要点\n正文\n**追问**：\n1、甲问题\n2）乙问题")
        assertEquals("要点", p.oneLine)
        assertEquals("正文", p.body)
        assertEquals(listOf("甲问题", "乙问题"), p.followUps)
        val none = ReadPrompts.parseAnswer("只有正文")
        assertEquals("", none.oneLine)
        assertEquals("只有正文", none.body)
        assertTrue(none.followUps.isEmpty())
        assertEquals(ParsedAnswer("", "", emptyList()), ReadPrompts.parseAnswer(""))
    }

    @Test fun visiblePartHidesFollowUps() {
        assertEquals("abc", ReadPrompts.visiblePart("abc\n【追"))
        assertEquals("abc", ReadPrompts.visiblePart("abc\n【追问】\n- x"))
        assertEquals("abc", ReadPrompts.visiblePart("abc"))
    }

    @Test fun followUpMessagesAppendQuestion() {
        val h = listOf(ChatMessage("system", "s"), ChatMessage("user", "u"), ChatMessage("assistant", "a"))
        val m = ReadPrompts.followUpMessages(h, " 为什么？ ")
        assertEquals(4, m.size)
        assertTrue(m.last().content.startsWith("为什么？"))
        assertTrue(ReadPrompts.instructionMessages(h, "说简单点").last().content.contains(ReadPrompts.FOLLOW_MARK))
    }

    @Test fun citationsParsed() {
        assertEquals(listOf(1, 3, 2), ReadPrompts.citations("如[1]所说，又见【3】和[2,5]、[1]", 4))
        assertEquals(listOf(2, 4), ReadPrompts.citations("[2、4]", 4))
        assertTrue(ReadPrompts.citations("没有引用", 4).isEmpty())
        assertTrue(ReadPrompts.citations("[1]", 0).isEmpty())
    }

    @Test fun askBookMessagesGuardAndHistory() {
        val ps = BookCorpus.split(listOf(BookChapter(0, "第一回", "林黛玉进贾府。")))
        val history = (1..6).map { "问$it" to "答$it" }
        val m = ReadPrompts.askBookMessages("红楼梦", "曹雪芹", "黛玉是谁", ps, history, spoilerGuard = true)
        assertEquals(2, m.size)
        assertTrue(m[0].content.contains("不能透露后文"))
        assertTrue(m.none { it.content == "问3" || it.content.contains("答6") })
        assertTrue(m.last().content.contains("[1]（第一回）林黛玉进贾府。"))
        assertTrue(m.last().content.contains("【问题】\n黛玉是谁"))
        val open = ReadPrompts.askBookMessages("", "", "q", emptyList(), emptyList(), spoilerGuard = false)
        assertFalse(open[0].content.contains("不能透露后文"))
        assertTrue(open.last().content.contains("没有检索到相关段落"))
    }

    // ── 2026-12-05 A7 复核修复新增（P2）：整体性问题拼接知识库辅助材料 ──

    @Test fun askBookMessagesIncludesKnowledgeContextWhenProvided() {
        val m = ReadPrompts.askBookMessages("凡人修仙传", "忘语", "从头到尾讲了什么",
            emptyList(), emptyList(), spoilerGuard = true, knowledgeContext = listOf("第一层综合摘要", "第二层综合摘要"))
        val user = m.last().content
        assertTrue(user.contains("已整理的全书材料"))
        assertTrue(user.contains("第一层综合摘要"))
        assertTrue(user.contains("第二层综合摘要"))
    }

    // ── 2026-12-05 第三轮复核修复新增：覆盖范围说明 + 全书性问题覆盖不足提示 + 防剧透禁止书外常识 ──

    @Test fun askBookMessagesIncludesCoverageNoteWhenProvided() {
        val m = ReadPrompts.askBookMessages("凡人修仙传", "忘语", "从头到尾讲了什么",
            emptyList(), emptyList(), spoilerGuard = true, knowledgeContext = listOf("第一章摘要"),
            knowledgeCoverageNote = "基于已整理的第1~2章")
        val user = m.last().content
        assertTrue(user.contains("基于已整理的第1~2章"))
    }

    @Test fun askBookMessagesWarnsModelWhenOverviewCoverageInsufficient() {
        val m = ReadPrompts.askBookMessages("凡人修仙传", "忘语", "韩立最后的结局是什么",
            emptyList(), emptyList(), spoilerGuard = true, overviewInsufficientCoverage = true)
        assertTrue(m[0].content.contains("不能给出确定性答案"))
    }

    @Test fun askBookMessagesOmitsOverviewWarningByDefault() {
        val m = ReadPrompts.askBookMessages("", "", "q", emptyList(), emptyList(), spoilerGuard = true)
        assertFalse(m[0].content.contains("不能给出确定性答案"))
    }

    @Test fun askBookMessagesForbidsOutsideKnowledgeWhenSpoilerGuardOn() {
        // 2026-12-05 第三轮复核修复（漏项二）：防剧透开启时绝对禁止书外常识补答案——这是南宫婉/厉飞雨
        // 被模型凭预训练常识编造身份和结局的入口，旧版"再给出一般性说明，并标明那是书外的常识"不分
        // 防剧透开没开都生效，没有守住这个边界
        val guarded = ReadPrompts.askBookMessages("", "", "q", emptyList(), emptyList(), spoilerGuard = true)
        assertTrue(guarded[0].content.contains("禁止用书外知识"))
        assertFalse(guarded[0].content.contains("再给出一般性的说明，并标明那是书外的常识"))
        val open = ReadPrompts.askBookMessages("", "", "q", emptyList(), emptyList(), spoilerGuard = false)
        assertTrue(open[0].content.contains("摘录里找不到答案时说明材料不足"))
    }

    @Test fun askBookMessagesAllowsClearlyLabeledModelSupplementWhenKnowledgeIncomplete() {
        val messages = ReadPrompts.askBookMessages(
            title = "天龙八部",
            author = "金庸",
            question = "这本书讲了什么故事",
            excerpts = emptyList(),
            history = emptyList(),
            spoilerGuard = false,
            knowledgeCoverageNote = "知识库已完成 17/54 章，本次没有检索到可用知识库证据",
            allowModelSupplement = true,
        )
        val system = messages.first().content

        assertTrue(system.contains("【来自知识库】"))
        assertTrue(system.contains("【来自通用模型补充（非知识库）】"))
        assertTrue(system.contains("不代表已经实时联网搜索"))
        assertTrue(system.contains("不得声称已经搜索网页"))
        assertFalse(system.contains("禁止用书外知识"))
    }

    @Test fun toolMessagesIncludeMaterial() {
        val ps = BookCorpus.split(listOf(BookChapter(0, "第一回", "林黛玉进贾府。")))
        for (t in ReadPrompts.Tool.entries) {
            val m = ReadPrompts.toolMessages(t, "红楼梦", "", "第一回", ps)
            assertTrue(m.last().content.contains("林黛玉进贾府。"))
        }
        assertTrue(ReadPrompts.toolMessages(ReadPrompts.Tool.RECAP, "", "", "", ps).last().content.contains("不要提后面"))
        assertTrue(ReadPrompts.toolMessages(ReadPrompts.Tool.PEOPLE, "", "", "", ps).last().content.contains("表格"))
    }

    // B7：前情提要/人物关系改读 B4/B5 知识库后新增的提示词

    @Test fun recapMessagesUsesGivenSummariesNotRawText() {
        val m = ReadPrompts.recapMessages("红楼梦", "曹雪芹", listOf("第一层摘要内容", "第二段摘要内容"))
        assertEquals(2, m.size)
        assertTrue(m[0].content.contains("不编造"))
        val user = m.last().content
        assertTrue(user.contains("《红楼梦》"))
        assertTrue(user.contains("第一层摘要内容"))
        assertTrue(user.contains("第二段摘要内容"))
        assertTrue(user.contains("不是原文"))
        assertTrue(user.contains("绝对不要提后面的情节"))
    }

    @Test fun peopleMaterialLineFormatsAppearanceAndAlias() {
        val plain = CharacterMerger.MergedCharacter("林黛玉", appearances = 3, firstChapter = 0, lastChapter = 4, notes = emptyList())
        assertEquals("林黛玉：出场 3 章（第 1～5 章）", ReadPrompts.peopleMaterialLine(plain))
        val aliased = plain.copy(name = "颦儿", possibleAliasOf = "林黛玉", notes = listOf(CharacterMerger.IndexedNote(2, "寄居贾府")))
        val line = ReadPrompts.peopleMaterialLine(aliased)
        assertTrue(line.contains("可能和「林黛玉」是同一人，待确认"))
        assertTrue(line.contains("第3章：寄居贾府"))
    }

    @Test fun peopleMessagesListsRecordsNotRawText() {
        val people = listOf(CharacterMerger.MergedCharacter("贾宝玉", appearances = 5, firstChapter = 0, lastChapter = 9, notes = emptyList()))
        val m = ReadPrompts.peopleMessages("红楼梦", "", people)
        val user = m.last().content
        assertTrue(user.contains("贾宝玉：出场 5 章"))
        assertTrue(user.contains("待确认"))
        assertTrue(user.contains("表格"))
        assertTrue(user.contains("不要编造记录之外的细节"))
    }

    @Test fun characterSummaryMessagesUsesOnlyThisCharactersRecord() {
        val c = CharacterMerger.MergedCharacter("贾宝玉", appearances = 5, firstChapter = 0, lastChapter = 9,
            notes = listOf(CharacterMerger.IndexedNote(0, "出场")), possibleAliasOf = null)
        val card = CharacterCard.View(c, aliases = listOf("宝二爷"))
        val m = ReadPrompts.characterSummaryMessages("红楼梦", "", card)
        val user = m.last().content
        assertTrue(user.contains("贾宝玉"))
        assertTrue(user.contains("宝二爷"))
        assertTrue(user.contains("待确认"))
        assertTrue(user.contains("不要编"))
    }

    @Test fun depthFromKey() {
        assertEquals(ExplainDepth.DETAILED, ExplainDepth.of("detailed"))
        assertEquals(ExplainDepth.BRIEF, ExplainDepth.of(null))
        assertEquals(ExplainDepth.BRIEF, ExplainDepth.of("nope"))
    }
}

class AiInstructionsTest {
    @Test fun decodeFallsBackToBuiltins() {
        assertEquals(AiInstructions.BUILTIN, AiInstructions.decode(null))
        assertEquals(AiInstructions.BUILTIN, AiInstructions.decode(""))
        assertEquals(AiInstructions.BUILTIN, AiInstructions.decode("not json"))
        assertTrue(AiInstructions.decode("[]").isEmpty())
    }

    @Test fun roundTrip() {
        val list = AiInstructions.upsert(AiInstructions.BUILTIN, null, "考点梳理", "整理成考点")
        val back = AiInstructions.decode(AiInstructions.encode(list))
        assertEquals(list, back)
        assertFalse(back.last().builtin)
        assertTrue(back.first().builtin)
    }

    @Test fun decodeSkipsBrokenItems() {
        val raw = """[{"id":"a","name":"好","prompt":"做"},{"id":"b","name":"","prompt":"x"},{"name":"无id","prompt":"x"},{"id":"a","name":"重复","prompt":"y"}]"""
        val l = AiInstructions.decode(raw)
        assertEquals(listOf("a"), l.map { it.id })
    }

    @Test fun validateRules() {
        val l = AiInstructions.BUILTIN
        assertEquals("请填写名称", AiInstructions.validate(" ", "x", l, null))
        assertEquals("请填写要 AI 做什么", AiInstructions.validate("名", " ", l, null))
        assertNotNull(AiInstructions.validate("一二三四五六七八九十一二三", "x", l, null))
        assertEquals("已经有同名的指令了", AiInstructions.validate("讲讲背景", "x", l, null))
        assertNull(AiInstructions.validate("讲讲背景", "x", l, "b.background"))
        val full = (1..AiInstructions.MAX_COUNT).fold(emptyList<AiInstruction>()) { acc, i -> AiInstructions.upsert(acc, null, "n$i", "p") }
        assertNotNull(AiInstructions.validate("新的", "p", full, null))
        assertNull(AiInstructions.validate("新的", "p", full, full.first().id))
    }

    @Test fun editMoveRemoveRestore() {
        val l = AiInstructions.BUILTIN
        val edited = AiInstructions.upsert(l, "b.simple", "  更简单 ", " 简单点 ")
        assertEquals("更简单", edited.first().name)
        assertEquals("简单点", edited.first().prompt)
        val moved = AiInstructions.move(l, 0, 99)
        assertEquals("b.simple", moved.last().id)
        assertEquals(l, AiInstructions.move(l, -1, 2))
        assertEquals(l, AiInstructions.move(l, 2, 2))
        val removed = AiInstructions.remove(l, "b.style")
        assertEquals(l.size - 1, removed.size)
        val restored = AiInstructions.restoreBuiltins(removed)
        assertEquals(l.size, restored.size)
        assertEquals("b.style", restored.last().id)
    }
}

class AiChatsTest {
    @Test fun roundTripWithCites() {
        val c = SavedChat("id1", "黛玉是谁", listOf(
            ChatTurn(
                "黛玉是谁",
                "林黛玉 [1]",
                listOf(CiteRef(1, 0, 0.5, "第三回", "林黛玉进贾府"), CiteRef(2, 1, 1.0, "", "")),
                knowledgeCites = listOf(KnowledgeCite("k1", "fact:PERSON", 0, 0, "林黛玉进贾府", "e1")),
            ),
        ), 123L)
        val back = AiChats.decode(AiChats.encode(listOf(c)))
        assertEquals(listOf(c), back)
    }

    /** 第八批：每条回答记下用的 AI 引擎；老记录没有这一项时读成空 */
    @Test fun roundTripKeepsEngine() {
        val c = SavedChat("id2", "q", listOf(ChatTurn("q", "a", emptyList(), "离线 AI（本机模型 · Gemma 4 E4B）")), 5L)
        assertEquals("离线 AI（本机模型 · Gemma 4 E4B）", AiChats.decode(AiChats.encode(listOf(c))).first().turns.first().engine)
        assertEquals("", AiChats.decode("""[{"id":"x","turns":[{"q":"问","a":"答"}]}]""").first().turns.first().engine)
    }

    @Test fun roundTripKeepsKindAndOldRecordsDefaultToBook() {
        val general = SavedChat(
            "g1", "普通聊天", listOf(ChatTurn("你好", "你好")), 1L, ChatKind.GENERAL,
        )
        assertEquals(ChatKind.GENERAL, AiChats.decode(AiChats.encode(listOf(general))).first().kind)

        val old = AiChats.decode("""[{"id":"x","turns":[{"q":"问","a":"答"}]}]""").first()
        assertEquals(ChatKind.BOOK, old.kind)
    }

    @Test fun decodeGarbage() {
        assertTrue(AiChats.decode(null).isEmpty())
        assertTrue(AiChats.decode("{}").isEmpty())
        assertTrue(AiChats.decode("""[{"id":"x","turns":[]}, 3]""").isEmpty())
        val one = AiChats.decode("""[{"id":"x","turns":[{"q":"问"}]}]""")
        assertEquals("问", one.first().title)
        assertEquals("", one.first().turns.first().answer)
    }

    @Test fun upsertKeepsNewestFirstAndLimit() {
        var list = emptyList<SavedChat>()
        for (i in 1..5) list = AiChats.upsert(list, SavedChat("c$i", "t", listOf(ChatTurn("q", "a")), i.toLong()), keep = 3)
        assertEquals(listOf("c5", "c4", "c3"), list.map { it.id })
        list = AiChats.upsert(list, SavedChat("c3", "t", listOf(ChatTurn("q", "a")), 99), keep = 3)
        assertEquals("c3", list.first().id)
        assertEquals(3, list.size)
        assertEquals(2, AiChats.remove(list, "c4").size)
    }

    @Test fun pinnedAndRenamedChatsRoundTripAndSortFirst() {
        val pinned = SavedChat(
            "p", "原名", listOf(ChatTurn("q", "a")), 1L,
            pinned = true,
        )
        val back = AiChats.decode(AiChats.encode(listOf(pinned))).single()
        assertTrue(back.pinned)

        var list = listOf(
            SavedChat("new", "新", listOf(ChatTurn("q", "a")), 99L),
            pinned,
        )
        list = AiChats.upsert(list, chat = SavedChat("newer", "更新", listOf(ChatTurn("q", "a")), 100L), keep = 3)
        assertEquals("p", list.first().id)

        list = AiChats.rename(list, "p", "  新标题  ")
        assertEquals("新标题", list.first { it.id == "p" }.title)
        list = AiChats.setPinned(list, "p", false)
        assertEquals("newer", list.first().id)
        assertFalse(list.first { it.id == "p" }.pinned)
    }

    @Test fun titles() {
        assertEquals("短问题", AiChats.titleFor(" 短问题 "))
        assertEquals("未命名对话", AiChats.titleFor(""))
        assertEquals(19, AiChats.titleFor("一".repeat(30)).length)
    }
}

class MdBlocksTest {
    @Test fun tablesAndParagraphs() {
        val b = MdBlocks.parse("前言\n| 人物 | 身份 |\n|---|:---:|\n| 宝玉 | 公子 |\n结尾")
        assertEquals(3, b.size)
        assertEquals(MdBlock.Para("前言"), b[0])
        assertEquals(MdBlock.Table(listOf(listOf("人物", "身份"), listOf("宝玉", "公子"))), b[1])
        assertEquals(MdBlock.Para("结尾"), b[2])
        assertTrue(MdBlocks.parse("").isEmpty())
        assertEquals(listOf(MdBlock.Para("普通 | 竖线")), MdBlocks.parse("普通 | 竖线"))
    }
}

/** B2：逐章提取的提示词和容错解析——不碰协程/网络，纯函数测试 */
class ExtractPromptsTest {
    private val sample = """
        SUMMARY: 韩立在七玄门拜入墨大夫门下，开始学习炼药。
        EVENT: 韩立通过考核进入七玄门
        EVENT: 墨大夫收韩立为徒
        CHARS: 韩立｜本书主角，七玄门新弟子
        CHARS: 墨大夫 | 韩立的师傅，炼药师
        PLACES: 七玄门
        PLACES: 落云山
        FACTIONS: 七玄门
        ITEMS: 青元丹｜疗伤用的丹药
    """.trimIndent()

    @Test fun parsesAllCategories() {
        val e = ExtractPrompts.parse(sample)
        assertEquals("韩立在七玄门拜入墨大夫门下，开始学习炼药。", e.summary)
        assertEquals(listOf("韩立通过考核进入七玄门", "墨大夫收韩立为徒"), e.events)
        assertEquals(
            listOf(ExtractPrompts.NamedNote("韩立", "本书主角，七玄门新弟子"), ExtractPrompts.NamedNote("墨大夫", "韩立的师傅，炼药师")),
            e.characters,
        )
        assertEquals(listOf("七玄门", "落云山"), e.places)
        assertEquals(listOf("七玄门"), e.factions)
        assertEquals(listOf(ExtractPrompts.NamedNote("青元丹", "疗伤用的丹药")), e.items)
        assertEquals(0, e.droppedLines)
        assertFalse(e.isEmpty)
    }

    @Test fun badLineOnlyDropsItself() {
        val raw = "SUMMARY: 正常摘要\nEVENT: \nCHARS: 韩立｜主角\nPLACES:\n乱七八糟的一行不该被认出来\n"
        val e = ExtractPrompts.parse(raw)
        assertEquals("正常摘要", e.summary)
        assertTrue(e.events.isEmpty())
        assertEquals(1, e.characters.size)
        assertTrue(e.places.isEmpty())
        assertEquals(2, e.droppedLines) // EVENT: 和 PLACES: 两行冒号后面是空的，各丢一行
    }

    @Test fun ignoresUnrecognizedLinesWithoutCountingAsDropped() {
        val raw = "好的，以下是整理结果：\n\nSUMMARY: 摘要\n（完）"
        val e = ExtractPrompts.parse(raw)
        assertEquals("摘要", e.summary)
        assertEquals(0, e.droppedLines)
    }

    @Test fun toleratesFullwidthPunctuationBulletsAndCase() {
        val raw = "- summary：小写加全角冒号\n**EVENT：** 加粗加全角\n1. chars：张三｜全角竖线"
        val e = ExtractPrompts.parse(raw)
        assertEquals("小写加全角冒号", e.summary)
        assertEquals(listOf("加粗加全角"), e.events)
        assertEquals(listOf(ExtractPrompts.NamedNote("张三", "全角竖线")), e.characters)
    }

    @Test fun charsWithoutSeparatorKeepsWholeAsName() {
        val e = ExtractPrompts.parse("CHARS: 韩立")
        assertEquals(listOf(ExtractPrompts.NamedNote("韩立", "")), e.characters)
    }

    @Test fun emptyInputIsEmptyExtraction() {
        val e = ExtractPrompts.parse("")
        assertEquals(ExtractPrompts.ChapterExtraction(), e)
        assertTrue(e.isEmpty)
    }

    @Test fun messagesIncludeHeaderAndMaterial() {
        val msgs = ExtractPrompts.messages("凡人修仙传", "忘语", "第一章 山边小村", "韩立七岁那年...")
        assertEquals(2, msgs.size)
        assertTrue(msgs[0].content.contains("不要"))
        val user = msgs[1].content
        assertTrue(user.contains("《凡人修仙传》"))
        assertTrue(user.contains("忘语"))
        assertTrue(user.contains("第一章 山边小村"))
        assertTrue(user.contains("SUMMARY:"))
        assertTrue(user.contains("韩立七岁那年..."))
    }

    // ── 2026-12-05 A7 复核修复新增：CHARS 行的"漏写"和"明确表示为空"要能区分 ──

    @Test fun charsLinePresentWithContentSetsSawCharsLineButNotExplicitlyEmpty() {
        val e = ExtractPrompts.parse("SUMMARY: 摘要\nCHARS: 韩立｜主角")
        assertTrue(e.sawCharsLine)
        assertFalse(e.charsExplicitlyEmpty)
        assertEquals(1, e.characters.size)
    }

    @Test fun charsLineExplicitlyNoneSetsBothFlagsAndNoCharacters() {
        val e = ExtractPrompts.parse("SUMMARY: 摘要\nCHARS: 无")
        assertTrue(e.sawCharsLine)
        assertTrue(e.charsExplicitlyEmpty)
        assertTrue(e.characters.isEmpty())
    }

    @Test fun charsLineExplicitlyNoneRecognizesSeveralWordings() {
        for (token in listOf("无", "没有", "none", "NONE", "N/A", "n/a")) {
            val e = ExtractPrompts.parse("CHARS: $token")
            assertTrue("应该识别为明确表示为空：$token", e.charsExplicitlyEmpty)
            assertTrue(e.characters.isEmpty())
        }
    }

    @Test fun missingCharsLineEntirelyDoesNotSetSawCharsLine() {
        // 模型完全没提到人物这一行（大概率是漏写了整行格式），不能当成"确认为空"
        val e = ExtractPrompts.parse("SUMMARY: 摘要\nEVENT: 事件一")
        assertFalse(e.sawCharsLine)
        assertFalse(e.charsExplicitlyEmpty)
        assertTrue(e.characters.isEmpty())
    }

    @Test fun charsLineWithEmptyContentAfterColonCountsAsDroppedNotExplicitlyEmpty() {
        // "CHARS: "后面什么都没写——这违反了提示词里"没有就不写那一行"的要求，更像格式失误，
        // 不等同于模型主动写"无"表示确认为空
        val e = ExtractPrompts.parse("CHARS: ")
        assertTrue(e.sawCharsLine)
        assertFalse(e.charsExplicitlyEmpty)
        assertEquals(1, e.droppedLines)
    }
}
