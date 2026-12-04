package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** B9：人物卡——命中/别名规范化/别名收集的纯函数测试，不用起 Room。 */
class CharacterCardTest {

    private fun char(name: String, appearances: Int, alias: String? = null) =
        CharacterMerger.MergedCharacter(name, appearances, 0, appearances - 1, emptyList(), alias)

    // ── findHit ──

    @Test
    fun findHitMatchesExactName() {
        val list = listOf(char("韩立", 10), char("墨大夫", 3))
        val hit = CharacterCard.findHit("韩立", list)
        assertEquals("韩立", hit?.character?.name)
    }

    @Test
    fun findHitReturnsNullWhenTextBlank() {
        val list = listOf(char("韩立", 10))
        assertNull(CharacterCard.findHit("", list))
        assertNull(CharacterCard.findHit("   ", list))
    }

    @Test
    fun findHitReturnsNullWhenNoCharacters() {
        assertNull(CharacterCard.findHit("韩立", emptyList()))
    }

    @Test
    fun findHitReturnsNullWhenNameNotFound() {
        val list = listOf(char("韩立", 10))
        assertNull(CharacterCard.findHit("张三", list))
    }

    @Test
    fun findHitTrimsSurroundingWhitespace() {
        val list = listOf(char("韩立", 10))
        val hit = CharacterCard.findHit("  韩立  ", list)
        assertEquals("韩立", hit?.character?.name)
    }

    @Test
    fun findHitOnAliasEntryResolvesToCanonicalWithMoreAppearances() {
        // "韩哥"是别名条目（possibleAliasOf 指向"韩立"），命中它要规范化到"韩立"
        val list = listOf(char("韩立", 10), char("韩哥", 2, alias = "韩立"))
        val hit = CharacterCard.findHit("韩哥", list)
        assertEquals("韩立", hit?.character?.name)
        assertEquals(10, hit?.character?.appearances)
    }

    @Test
    fun findHitOnAliasWhoseTargetMissingReturnsAliasItself() {
        // possibleAliasOf 指向的名字在列表里找不到（比如数据被截断）时，原样返回命中的那条，不崩
        val list = listOf(char("韩哥", 2, alias = "韩立"))
        val hit = CharacterCard.findHit("韩哥", list)
        assertEquals("韩哥", hit?.character?.name)
    }

    @Test
    fun findHitOnCanonicalItselfIsUnchanged() {
        val list = listOf(char("韩立", 10), char("韩哥", 2, alias = "韩立"))
        val hit = CharacterCard.findHit("韩立", list)
        assertEquals("韩立", hit?.character?.name)
        assertEquals(10, hit?.character?.appearances)
    }

    // ── build：收集指向某个主条目的别名列表 ──

    @Test
    fun buildCollectsAliasesPointingAtCharacter() {
        val main = char("韩立", 10)
        val list = listOf(main, char("韩哥", 2, alias = "韩立"), char("立哥", 1, alias = "韩立"), char("墨大夫", 3))
        val view = CharacterCard.build(main, list)
        assertEquals("韩立", view.character.name)
        assertEquals(setOf("韩哥", "立哥"), view.aliases.toSet())
    }

    @Test
    fun buildWithNoAliasesReturnsEmptyList() {
        val main = char("墨大夫", 3)
        val view = CharacterCard.build(main, listOf(main, char("韩立", 10)))
        assertTrue(view.aliases.isEmpty())
    }

    @Test
    fun findHitEndToEndIncludesAliasesInResultingView() {
        val list = listOf(char("韩立", 10), char("韩哥", 2, alias = "韩立"))
        val hit = CharacterCard.findHit("韩哥", list)
        assertEquals(listOf("韩哥"), hit?.aliases)
    }
}
