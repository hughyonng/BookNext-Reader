package com.booknext.app.ui.reader

import com.booknext.app.ai.MiniJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 书摘：出处、复制文字、位置信息里的章节和页码、按页分组 */
class ExcerptsTest {
    @Test fun sourceFormats() {
        assertEquals("——《三体》刘慈欣 · 第一章", Excerpts.source("三体", "刘慈欣", "第一章"))
        assertEquals("——《三体》刘慈欣", Excerpts.source(" 三体 ", " 刘慈欣 ", ""))
        assertEquals("——《三体》 · 第一章", Excerpts.source("三体", "", "第一章"))
        // 章节和书名一样不重复
        assertEquals("——《三体》", Excerpts.source("三体", "", "三体"))
        assertEquals("——刘慈欣", Excerpts.source("", "刘慈欣", ""))
        assertEquals("", Excerpts.source("", "", ""))
    }

    @Test fun copyTextWithNoteAndPage() {
        assertEquals("「一句话」\n——《书》作者 · 第二章", Excerpts.copyText(" 一句话 ", "", "书", "作者", "第二章"))
        assertEquals("「一句话」\n想法：很好\n——《书》作者 · 第二章 · 第 12 页",
            Excerpts.copyText("一句话", " 很好 ", "书", "作者", "第二章", page = 12))
        assertEquals("「一句话」\n——《书》 · 第 3 页", Excerpts.copyText("一句话", "", "书", "", "", page = 3))
        // 页码不合法就不写
        assertEquals("「一句话」\n——《书》", Excerpts.copyText("一句话", "", "书", "", "", page = 0))
        // 只有想法、没有原文
        assertEquals("想法：只有想法\n——《书》", Excerpts.copyText("", "只有想法", "书", "", ""))
        assertEquals("", Excerpts.copyText("", "", "", "", ""))
    }

    @Test fun tagLocatorAddsChapterAndPage() {
        val loc = """{"href":"ch2.xhtml","type":"application/xhtml+xml","locations":{"progression":0.5},"text":{"highlight":"他说\"好\""}}"""
        val tagged = Excerpts.tagLocator(loc, "第二节", 7)
        val m = MiniJson.obj(MiniJson.parse(tagged))!!
        assertEquals("ch2.xhtml", m["href"])
        assertEquals("第二节", m[Excerpts.KEY_CHAPTER])
        assertEquals(7L, m[Excerpts.KEY_PAGE])
        // 原来的内容（含转义的引号）原样保留
        assertEquals("他说\"好\"", MiniJson.str(MiniJson.path(m, "text", "highlight")))
        assertEquals("第二节", Excerpts.chapterOf(tagged))
        assertEquals(7, Excerpts.pageOf(tagged))
        // 没有页码时不写页码
        assertNull(MiniJson.obj(MiniJson.parse(Excerpts.tagLocator(loc, "第二节", null)))!![Excerpts.KEY_PAGE])
        // TXT 的位置、坏掉的 JSON 原样返回
        assertEquals("txt_line_3_0_5", Excerpts.tagLocator("txt_line_3_0_5", "第一章", 1))
        assertEquals("{bad", Excerpts.tagLocator("{bad", "第一章", 1))
    }

    @Test fun chapterOfFallsBackToReadiumTitle() {
        assertEquals("序", Excerpts.chapterOf("""{"href":"a.xhtml","title":" 序 "}"""))
        assertEquals("", Excerpts.chapterOf("txt_line_1_0_2"))
        assertEquals("", Excerpts.chapterOf("""{"href":"a.xhtml"}"""))
    }

    @Test fun pageOfFromParagraphIdOrSection() {
        // Readium 选区位置里的段落编号 #b页码_序号
        assertEquals(15, Excerpts.pageOf("""{"href":"ch2.xhtml","locations":{"cssSelector":"#b15_3"}}"""))
        // 没有段落编号：按第几节换成这一节的起始页（starts 从 0 开始）
        assertEquals(11, Excerpts.pageOf("""{"href":"OEBPS/ch3.xhtml"}""", listOf(0, 4, 10)))
        assertNull(Excerpts.pageOf("""{"href":"OEBPS/ch9.xhtml"}""", listOf(0, 4, 10)))
        assertNull(Excerpts.pageOf("""{"href":"OEBPS/ch1.xhtml"}"""))
        assertNull(Excerpts.pageOf("txt_line_1_0_2"))
        assertNull(Excerpts.pageOf("""{"href":"a.xhtml","bnPage":0}"""))
    }

    @Test fun groupByPageSortsAndKeepsOrder() {
        val items = listOf("a" to 5, "b" to null, "c" to 2, "d" to 5, "e" to null)
        val g = Excerpts.groupByPage(items) { it.second }
        assertEquals(listOf(2, 5, null), g.map { it.page })
        assertEquals(listOf("a", "d"), g[1].items.map { it.first })
        assertEquals(listOf("b", "e"), g[2].items.map { it.first })
        assertTrue(Excerpts.groupByPage(emptyList<String>()) { null }.isEmpty())
    }
}

/** 从「笔记」页打开书时要跳的页 */
class ReaderJumpTest {
    @Test fun takeOnlyForSameBook() {
        ReaderJump.clear()
        assertNull(ReaderJump.take("b1"))
        ReaderJump.set("b1", 9)
        assertNull(ReaderJump.take("b2")) // 别的书不取
        assertEquals(9, ReaderJump.take("b1"))
        assertNull(ReaderJump.take("b1")) // 只取一次
        ReaderJump.set("b1", -3)
        assertEquals(0, ReaderJump.take("b1"))
        ReaderJump.set("", 2)
        assertNull(ReaderJump.take(""))
    }
}

/** 金句卡片：比例、字体、日期 */
class QuoteOptionsTest {
    @Test fun ratiosAndFonts() {
        assertEquals(QuoteRatio.SQUARE, QuoteRatio.byKey("1:1"))
        assertEquals(QuoteRatio.STORY, QuoteRatio.byKey("9:16"))
        assertEquals(QuoteRatio.PORTRAIT, QuoteRatio.byKey(null))
        assertEquals(QuoteRatio.PORTRAIT, QuoteRatio.byKey("16:9"))
        assertEquals(1440, QuoteRatio.PORTRAIT.h)
        assertEquals(QuoteCards.W, QuoteRatio.SQUARE.h)
        assertEquals(1920, QuoteRatio.STORY.h)
        assertEquals(QuoteFont.SERIF, QuoteFont.byKey("serif"))
        assertEquals(QuoteFont.AUTO, QuoteFont.byKey("bogus"))
    }

    @Test fun dateLabel() {
        assertEquals("2026.11.26", QuoteCards.dateLabel(2026, 11, 26))
        assertEquals("2026.01.05", QuoteCards.dateLabel(2026, 1, 5))
        assertEquals("2026.12.01", QuoteCards.dateLabel(2026, 13, 0)) // 越界夹到合法范围
    }
}
