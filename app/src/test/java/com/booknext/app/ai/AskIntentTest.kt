package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-12-05 A7 复核修复新增：问这本书的轻量意图路由——纯启发式、不做语义分类。
 * 2026-12-05 第三轮复核修复：新增范围型路由（Route.RANGE）及其优先级测试；
 * explicitChapterIndex 改名为 explicitChapterNumber 并改为返回原始编号（1-based），
 * 不再在这里直接减一当下标（下标反查交给 BookCorpus.findChapterIndexByNumber，见 BookCorpusTest）。 */
class AskIntentTest {

    @Test fun routesOverviewWords() {
        assertEquals(AskIntent.Route.OVERVIEW, AskIntent.route("从头到尾讲了什么故事"))
        assertEquals(AskIntent.Route.OVERVIEW, AskIntent.route("这本书的主线是什么"))
        assertEquals(AskIntent.Route.OVERVIEW, AskIntent.route("整体人物关系是怎样的"))
        assertEquals(AskIntent.Route.OVERVIEW, AskIntent.route("全书一共多少章"))
        assertEquals(AskIntent.Route.OVERVIEW, AskIntent.route("到目前为止讲了什么？"))
        assertEquals(AskIntent.Route.OVERVIEW, AskIntent.route("帮我看看目前剧情"))
    }

    @Test fun routesPositionWords() {
        assertEquals(AskIntent.Route.POSITIONAL, AskIntent.route("开头讲了什么"))
        assertEquals(AskIntent.Route.POSITIONAL, AskIntent.route("结尾是怎么收的"))
        assertEquals(AskIntent.Route.POSITIONAL, AskIntent.route("最后发生了什么"))
    }

    @Test fun routesExplicitChapterReference() {
        assertEquals(AskIntent.Route.POSITIONAL, AskIntent.route("第107章讲了什么"))
        assertEquals(AskIntent.Route.POSITIONAL, AskIntent.route("第二十三回发生了什么事"))
    }

    @Test fun chapterCountQuestionIsOverviewNotPositional() {
        // "一共多少章"里有"章"字但不是"第N章"这种具体引用，应该走概括而不是位置
        assertEquals(AskIntent.Route.OVERVIEW, AskIntent.route("这本书一共多少章"))
    }

    @Test fun routesSearchForOrdinaryQuestions() {
        assertEquals(AskIntent.Route.SEARCH, AskIntent.route("韩立为什么要去七玄门"))
        assertEquals(AskIntent.Route.SEARCH, AskIntent.route("墨大夫是谁"))
    }

    @Test fun emptyQuestionRoutesToSearch() {
        assertEquals(AskIntent.Route.SEARCH, AskIntent.route(""))
        assertEquals(AskIntent.Route.SEARCH, AskIntent.route("   "))
    }

    @Test fun overviewTakesPriorityOverPositionalWhenBothKindsOfWordsPresent() {
        // "人物关系"命中 OVERVIEW，但句子里也有"最后"——OVERVIEW 优先（按设计顺序先判概括词）
        assertEquals(AskIntent.Route.OVERVIEW, AskIntent.route("最后整理一下人物关系"))
    }

    // ── 2026-12-05 第三轮复核修复：范围型路由必须优先于 OVERVIEW/POSITIONAL ──

    @Test fun rangeTakesPriorityOverOverviewWhenBothPresent() {
        // "1500章之后的重要人物关系"同时含范围词和"人物关系"（OVERVIEW词），必须先走范围路由，
        // 否则范围限定就没有意义了——这是本轮要修的真实案例（凡人修仙传"1500章之后的重要人物"答偏）
        assertEquals(AskIntent.Route.RANGE, AskIntent.route("1500章之后的重要人物关系有哪些"))
        assertEquals(AskIntent.Route.RANGE, AskIntent.route("第1500章之后的重要人物有哪些"))
    }

    @Test fun rangeTakesPriorityOverPositionalChapterRef() {
        // "1500章之后"字面上也含"第...章"的模式，不能被误判成"问第1500章"这个具体位置
        assertEquals(AskIntent.Route.RANGE, AskIntent.route("第1500章之后发生了什么"))
    }

    @Test fun rangeRefParsesWithAndWithoutDi() {
        assertEquals(AskIntent.ChapterRangeRef(1500, AskIntent.RangeDirection.AFTER), AskIntent.rangeRef("1500章之后的重要人物"))
        assertEquals(AskIntent.ChapterRangeRef(1500, AskIntent.RangeDirection.AFTER), AskIntent.rangeRef("第1500章以后的重要人物"))
        assertEquals(AskIntent.ChapterRangeRef(800, AskIntent.RangeDirection.BEFORE), AskIntent.rangeRef("800章之前发生了什么"))
        assertEquals(AskIntent.ChapterRangeRef(800, AskIntent.RangeDirection.BEFORE), AskIntent.rangeRef("第800章以前发生了什么"))
    }

    @Test fun rangeRefParsesChineseNumerals() {
        assertEquals(AskIntent.ChapterRangeRef(1500, AskIntent.RangeDirection.AFTER), AskIntent.rangeRef("第一千五百章之后发生了什么"))
    }

    @Test fun rangeRefReturnsNullWithoutRangeWords() {
        assertNull(AskIntent.rangeRef("第1500章讲了什么"))
        assertNull(AskIntent.rangeRef("韩立是谁"))
    }

    // ── explicitChapterNumber / wantsOpening / wantsEnding：POSITIONAL 具体怎么定位 ──

    @Test fun explicitChapterNumberReturnsRawOneBasedNumber() {
        // 2026-12-05 第三轮复核修复：改名后不再在这里减一——下标反查交给
        // BookCorpus.findChapterIndexByNumber（真实案例：基督山伯爵"第一章"的下标是4不是0）
        assertEquals(107, AskIntent.explicitChapterNumber("第107章讲了什么"))
        assertEquals(23, AskIntent.explicitChapterNumber("第23回发生了什么"))
    }

    @Test fun explicitChapterNumberParsesChineseNumerals() {
        assertEquals(23, AskIntent.explicitChapterNumber("第二十三回发生了什么事"))
        assertEquals(1999, AskIntent.explicitChapterNumber("第一千九百九十九章讲了什么"))
    }

    @Test fun explicitChapterNumberReturnsNullWithoutReference() {
        assertNull(AskIntent.explicitChapterNumber("韩立是谁"))
    }

    @Test fun wantsOpeningAndEndingDetectWords() {
        assertTrue(AskIntent.wantsOpening("开头讲了什么"))
        assertTrue(AskIntent.wantsEnding("结局是什么"))
        assertFalse(AskIntent.wantsOpening("结局是什么"))
        assertFalse(AskIntent.wantsEnding("开头讲了什么"))
    }
}
