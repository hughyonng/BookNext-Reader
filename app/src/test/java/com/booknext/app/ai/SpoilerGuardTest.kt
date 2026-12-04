package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** B8：防剧透加强——「未读人名地名自动标注」纯函数扫描逻辑的测试。 */
class SpoilerGuardTest {

    private fun e(name: String, firstChapter: Int) = SpoilerGuard.KnownEntity(name, firstChapter)

    @Test
    fun flagsNameThatFirstAppearsAfterReadChapter() {
        val entities = listOf(e("韩立", 0), e("南宫婉", 5))
        val result = SpoilerGuard.unreadMentions("韩立在山门外遇到了南宫婉", entities, readChapter = 2)
        assertEquals(listOf("南宫婉"), result)
    }

    @Test
    fun doesNotFlagNameAlreadyIntroduced() {
        val entities = listOf(e("韩立", 0), e("南宫婉", 1))
        val result = SpoilerGuard.unreadMentions("韩立和南宫婉一起修炼", entities, readChapter = 3)
        assertTrue(result.isEmpty())
    }

    @Test
    fun onlyFlagsNamesActuallyMentionedInAnswer() {
        val entities = listOf(e("韩立", 0), e("南宫婉", 5), e("厉飞雨", 8))
        // 答案里只提到了厉飞雨，南宫婉虽然也还没读到但没被提及，不该出现
        val result = SpoilerGuard.unreadMentions("厉飞雨后来成了他的朋友", entities, readChapter = 2)
        assertEquals(listOf("厉飞雨"), result)
    }

    @Test
    fun sortsByFirstAppearanceChapterAscending() {
        // 用两字名字——单字名字（像下面skips测试里的"他"）会被过滤规则挡住，不能用来测排序
        val entities = listOf(e("甲方", 10), e("乙方", 3))
        val result = SpoilerGuard.unreadMentions("甲方和乙方都出现在答案里", entities, readChapter = 1)
        assertEquals(listOf("乙方", "甲方"), result)
    }

    @Test
    fun skipsSingleCharacterNamesToAvoidFalsePositives() {
        val entities = listOf(e("他", 5))
        val result = SpoilerGuard.unreadMentions("他来了", entities, readChapter = 1)
        assertTrue(result.isEmpty())
    }

    @Test
    fun deduplicatesSameNameListedTwice() {
        val entities = listOf(e("南宫婉", 5), e("南宫婉", 5))
        val result = SpoilerGuard.unreadMentions("南宫婉出现了", entities, readChapter = 1)
        assertEquals(listOf("南宫婉"), result)
    }

    @Test
    fun emptyAnswerOrEntitiesReturnsEmpty() {
        assertTrue(SpoilerGuard.unreadMentions("", listOf(e("韩立", 0)), 1).isEmpty())
        assertTrue(SpoilerGuard.unreadMentions("韩立来了", emptyList(), 1).isEmpty())
    }

    @Test
    fun entityFirstAppearingAtReadChapterIsNotFlagged() {
        // firstChapter == readChapter 算「刚好读到」，不算未读
        val entities = listOf(e("南宫婉", 3))
        val result = SpoilerGuard.unreadMentions("南宫婉登场了", entities, readChapter = 3)
        assertTrue(result.isEmpty())
    }

    // ── 本轮新增：Aho-Corasick 实现细节的专项测试 ──

    @Test
    fun matchesOverlappingPatternsWhereOneIsPrefixOfAnother() {
        // 两个候选名字互为前缀关系时，自动机的 fail 链收集不能漏掉较短的那个
        val entities = listOf(e("韩立", 5), e("韩立锋", 5))
        val result = SpoilerGuard.unreadMentions("韩立锋突然出现", entities, readChapter = 1)
        assertEquals(listOf("韩立", "韩立锋"), result)
    }

    @Test
    fun matchesManyCandidatesInOnePass() {
        // 候选数量较多（模拟超长篇全书实体表的规模），确认批量匹配结果和逐个匹配预期一致
        val entities = (1..50).map { e("角色$it", it) } + e("南宫婉", 5) + e("厉飞雨", 40)
        val result = SpoilerGuard.unreadMentions("这段提到了南宫婉和厉飞雨，其余角色都没出现", entities, readChapter = 0)
        assertEquals(listOf("南宫婉", "厉飞雨"), result)
    }

    @Test
    fun noFalsePositiveWhenPatternIsNotASubstring() {
        val entities = listOf(e("南宫婉", 5))
        val result = SpoilerGuard.unreadMentions("这里只提到了南宫家的老祖", entities, readChapter = 1)
        assertTrue(result.isEmpty())
    }
}
