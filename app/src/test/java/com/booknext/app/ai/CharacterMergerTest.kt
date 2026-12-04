package com.booknext.app.ai

import com.booknext.app.data.local.db.ChapterCharacterEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** B4：跨章节人物合并/别名标注的纯函数测试，不用起 Room 就能测对不对。 */
class CharacterMergerTest {

    // ── mergeWithinChapter（存库前，同一章内去重） ──

    @Test
    fun mergeWithinChapterDedupesSameNameAndJoinsNotes() {
        val rows = listOf(
            ExtractPrompts.NamedNote("韩立", "七玄门新人"),
            ExtractPrompts.NamedNote("韩立", "对墨大夫警惕"),
            ExtractPrompts.NamedNote("墨大夫", "韩立的师父"),
        )
        val merged = CharacterMerger.mergeWithinChapter(rows)
        assertEquals(2, merged.size)
        assertEquals("韩立", merged[0].name)
        assertEquals("七玄门新人；对墨大夫警惕", merged[0].note)
        assertEquals("墨大夫", merged[1].name)
    }

    @Test
    fun mergeWithinChapterTrimsNamesAndDropsBlank() {
        val rows = listOf(
            ExtractPrompts.NamedNote("  韩立  ", "新人"),
            ExtractPrompts.NamedNote("", "没名字"),
            ExtractPrompts.NamedNote("   ", "也没名字"),
        )
        val merged = CharacterMerger.mergeWithinChapter(rows)
        assertEquals(1, merged.size)
        assertEquals("韩立", merged[0].name)
    }

    @Test
    fun mergeWithinChapterDoesNotDuplicateIdenticalNote() {
        val rows = listOf(
            ExtractPrompts.NamedNote("韩立", "七玄门新人"),
            ExtractPrompts.NamedNote("韩立", "七玄门新人"),
        )
        val merged = CharacterMerger.mergeWithinChapter(rows)
        assertEquals(1, merged.size)
        assertEquals("七玄门新人", merged[0].note)
    }

    @Test
    fun mergeWithinChapterOnEmptyListReturnsEmpty() {
        assertTrue(CharacterMerger.mergeWithinChapter(emptyList()).isEmpty())
    }

    // ── merge（查询时，跨章节合并） ──

    @Test
    fun mergeCountsDistinctChaptersAsAppearances() {
        val rows = listOf(
            ChapterCharacterEntity("book1", 0, "韩立", "七玄门新人"),
            ChapterCharacterEntity("book1", 1, "韩立", "炼骨崖考核"),
            ChapterCharacterEntity("book1", 1, "墨大夫", "韩立的师父"),
        )
        val merged = CharacterMerger.merge(rows)
        val hanLi = merged.first { it.name == "韩立" }
        assertEquals(2, hanLi.appearances)
        assertEquals(0, hanLi.firstChapter)
        assertEquals(1, hanLi.lastChapter)
        assertEquals(2, hanLi.notes.size)
        assertEquals(0, hanLi.notes[0].chapterIndex)
        assertEquals("七玄门新人", hanLi.notes[0].note)
    }

    @Test
    fun mergeSameChapterRepeatedRowCountsAsOneAppearance() {
        // replaceChapter 已经保证同一章同一名字只有一行，但这里单独验证 appearances 不会按行数算、按章数算
        val rows = listOf(
            ChapterCharacterEntity("book1", 0, "韩立", "新人"),
            ChapterCharacterEntity("book1", 0, "墨大夫", "师父"),
        )
        val merged = CharacterMerger.merge(rows)
        assertEquals(1, merged.first { it.name == "韩立" }.appearances)
    }

    @Test
    fun mergeSortsByAppearancesDescending() {
        val rows = listOf(
            ChapterCharacterEntity("book1", 0, "孙二狗", "打酱油"),
            ChapterCharacterEntity("book1", 0, "韩立", "主角"),
            ChapterCharacterEntity("book1", 1, "韩立", "主角"),
            ChapterCharacterEntity("book1", 2, "韩立", "主角"),
        )
        val merged = CharacterMerger.merge(rows)
        assertEquals("韩立", merged[0].name)
        assertEquals(3, merged[0].appearances)
        assertEquals("孙二狗", merged[1].name)
    }

    @Test
    fun mergeDropsBlankNotesFromTimeline() {
        val rows = listOf(
            ChapterCharacterEntity("book1", 0, "韩立", ""),
            ChapterCharacterEntity("book1", 1, "韩立", "炼骨崖考核"),
        )
        val merged = CharacterMerger.merge(rows)
        val hanLi = merged.first { it.name == "韩立" }
        assertEquals(2, hanLi.appearances)
        assertEquals(1, hanLi.notes.size)
        assertEquals("炼骨崖考核", hanLi.notes[0].note)
    }

    @Test
    fun mergeFlagsPossibleAliasWhenCoreNameMatchesAndOtherAppearsMoreOften() {
        // "唐戴斯" 出场多，"唐戴斯先生" 出场少且核心名字相同 → 标到出场更多的那个
        val rows = listOf(
            ChapterCharacterEntity("book1", 0, "唐戴斯", "水手"),
            ChapterCharacterEntity("book1", 1, "唐戴斯", "被诬陷"),
            ChapterCharacterEntity("book1", 2, "唐戴斯先生", "入狱"),
        )
        val merged = CharacterMerger.merge(rows)
        val alias = merged.first { it.name == "唐戴斯先生" }
        assertEquals("唐戴斯", alias.possibleAliasOf)
        val main = merged.first { it.name == "唐戴斯" }
        assertNull(main.possibleAliasOf)
    }

    @Test
    fun mergeFlagsPossibleAliasForTruncatedForeignNameSuffix() {
        // 本轮新增：没有共享称谓，但"唐戴斯"是"埃德蒙·唐戴斯"的后缀——翻译小说里全名/简称很常见的情况
        val rows = listOf(
            ChapterCharacterEntity("book1", 0, "埃德蒙·唐戴斯", "水手"),
            ChapterCharacterEntity("book1", 1, "埃德蒙·唐戴斯", "被诬陷"),
            ChapterCharacterEntity("book1", 2, "唐戴斯", "入狱"),
        )
        val merged = CharacterMerger.merge(rows)
        val alias = merged.first { it.name == "唐戴斯" }
        assertEquals("埃德蒙·唐戴斯", alias.possibleAliasOf)
        val main = merged.first { it.name == "埃德蒙·唐戴斯" }
        assertNull(main.possibleAliasOf)
    }

    @Test
    fun mergeFlagsPossibleAliasForTruncatedNamePrefix() {
        // 前缀关系（而不是后缀）也要能命中："司徒"是"司徒远山"的前缀
        val rows = listOf(
            ChapterCharacterEntity("book1", 0, "司徒远山", "大师兄"),
            ChapterCharacterEntity("book1", 1, "司徒远山", "剑法高深"),
            ChapterCharacterEntity("book1", 2, "司徒", "对话里的简称"),
        )
        val merged = CharacterMerger.merge(rows)
        val alias = merged.first { it.name == "司徒" }
        assertEquals("司徒远山", alias.possibleAliasOf)
    }

    @Test
    fun mergeDoesNotFlagTruncatedAliasWhenShortNameIsSingleChar() {
        // "墨大夫"剥去称谓后核心名字是单字"墨"，单字太容易误报，不该触发截断式别名判断
        val rows = listOf(
            ChapterCharacterEntity("book1", 0, "墨大夫", "师父"),
            ChapterCharacterEntity("book1", 1, "墨大夫", "师父"),
            ChapterCharacterEntity("book1", 2, "墨大夫", "师父"),
            ChapterCharacterEntity("book1", 0, "墨七", "路人"),
        )
        val merged = CharacterMerger.merge(rows)
        assertNull(merged.first { it.name == "墨七" }.possibleAliasOf)
    }

    @Test
    fun mergeDoesNotFlagWhenCoreNamesDiffer() {
        val rows = listOf(
            ChapterCharacterEntity("book1", 0, "韩立", "主角"),
            ChapterCharacterEntity("book1", 0, "墨大夫", "师父"),
        )
        val merged = CharacterMerger.merge(rows)
        merged.forEach { assertNull(it.possibleAliasOf) }
    }

    @Test
    fun mergeDoesNotFlagWhenAppearancesAreEqual() {
        // 核心名字相同、出场次数一样多时不标注——无法判断谁是"主名"
        val rows = listOf(
            ChapterCharacterEntity("book1", 0, "伯爵", "身份神秘"),
            ChapterCharacterEntity("book1", 1, "伯爵夫人", "贵妇"),
        )
        val merged = CharacterMerger.merge(rows)
        merged.forEach { assertNull(it.possibleAliasOf) }
    }

    @Test
    fun mergeOnEmptyRowsReturnsEmpty() {
        assertTrue(CharacterMerger.merge(emptyList()).isEmpty())
    }

    @Test
    fun mergeIgnoresBlankNames() {
        val rows = listOf(ChapterCharacterEntity("book1", 0, "", "没名字"))
        assertTrue(CharacterMerger.merge(rows).isEmpty())
    }

    // ── mergeNames（B8，地点等没有备注/别名逻辑的简单实体） ──

    @Test
    fun mergeNamesTakesEarliestChapterAsFirstAppearance() {
        val entries = listOf(2 to "青云门", 0 to "青云门", 5 to "青云门")
        val merged = CharacterMerger.mergeNames(entries)
        assertEquals(1, merged.size)
        assertEquals("青云门", merged[0].name)
        assertEquals(0, merged[0].firstChapter)
        assertEquals(3, merged[0].appearances)
    }

    @Test
    fun mergeNamesCountsDistinctChaptersOnly() {
        // 同一章出现两次（比如模型重复写了一遍）只算一次出场
        val entries = listOf(0 to "黄枫谷", 0 to "黄枫谷", 1 to "黄枫谷")
        val merged = CharacterMerger.mergeNames(entries)
        assertEquals(2, merged[0].appearances)
    }

    @Test
    fun mergeNamesSortsByFirstChapterAscending() {
        val entries = listOf(5 to "乱星海", 1 to "七玄门", 3 to "黄枫谷")
        val merged = CharacterMerger.mergeNames(entries)
        assertEquals(listOf("七玄门", "黄枫谷", "乱星海"), merged.map { it.name })
    }

    @Test
    fun mergeNamesSkipsBlankNamesAndEmptyInput() {
        val entries = listOf(0 to "", 1 to "   ")
        assertTrue(CharacterMerger.mergeNames(entries).isEmpty())
        assertTrue(CharacterMerger.mergeNames(emptyList()).isEmpty())
    }
}
