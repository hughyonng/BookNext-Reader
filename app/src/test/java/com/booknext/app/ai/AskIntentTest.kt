package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-12-05 A7 复核修复新增：问这本书的轻量意图路由——纯启发式、不做语义分类 */
class AskIntentTest {

    @Test fun routesOverviewWords() {
        assertEquals(AskIntent.Route.OVERVIEW, AskIntent.route("从头到尾讲了什么故事"))
        assertEquals(AskIntent.Route.OVERVIEW, AskIntent.route("这本书的主线是什么"))
        assertEquals(AskIntent.Route.OVERVIEW, AskIntent.route("整体人物关系是怎样的"))
        assertEquals(AskIntent.Route.OVERVIEW, AskIntent.route("全书一共多少章"))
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

    @Test fun overviewTakesPriorityWhenBothKindsOfWordsPresent() {
        // "人物关系"命中 OVERVIEW，但句子里也有"最后"——OVERVIEW 优先（按设计顺序先判概括词）
        assertEquals(AskIntent.Route.OVERVIEW, AskIntent.route("最后整理一下人物关系"))
    }

    // ── explicitChapterIndex / wantsOpening / wantsEnding：POSITIONAL 具体怎么定位 ──

    @Test fun explicitChapterIndexParsesDigitsAsZeroBased() {
        assertEquals(106, AskIntent.explicitChapterIndex("第107章讲了什么"))
        assertEquals(22, AskIntent.explicitChapterIndex("第23回发生了什么"))
    }

    @Test fun explicitChapterIndexReturnsNullForChineseNumeralsOrNoReference() {
        assertEquals(null, AskIntent.explicitChapterIndex("第二十三回发生了什么"))
        assertEquals(null, AskIntent.explicitChapterIndex("韩立是谁"))
    }

    @Test fun wantsOpeningAndEndingDetectWords() {
        assertTrue(AskIntent.wantsOpening("开头讲了什么"))
        assertTrue(AskIntent.wantsEnding("结局是什么"))
        assertFalse(AskIntent.wantsOpening("结局是什么"))
        assertFalse(AskIntent.wantsEnding("开头讲了什么"))
    }
}
