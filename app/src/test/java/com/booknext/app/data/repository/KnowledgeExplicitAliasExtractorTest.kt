package com.booknext.app.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeExplicitAliasExtractorTest {
    @Test
    fun extractsImmediateAliasAfterExplicitCue() {
        val text = "次日清晨，这华赫艮本名阿根，出身贫贱。"

        val matches = KnowledgeExplicitAliasExtractor.extract(text, listOf("华赫艮"))

        val match = matches.single()
        assertEquals("华赫艮", match.canonicalName)
        assertEquals("阿根", match.aliasText)
        assertEquals("本名", match.cue)
        assertEquals(match.quote, text.substring(match.charStart, match.charEnd))
    }

    @Test
    fun extractsQuotedAliasAfterCopula() {
        val text = "甘宝宝有个外号叫作‘俏药叉’。"

        val matches = KnowledgeExplicitAliasExtractor.extract(text, listOf("甘宝宝"))

        val match = matches.single()
        assertEquals("甘宝宝", match.canonicalName)
        assertEquals("俏药叉", match.aliasText)
        assertEquals("外号", match.cue)
    }

    @Test
    fun rejectsSentenceWithMultiplePeopleBeforeCue() {
        val text = "这过彦之是伏牛派掌门柯百岁的大弟子，外号叫作‘追魂鞭’。"

        val matches = KnowledgeExplicitAliasExtractor.extract(
            text,
            listOf("过彦之", "柯百岁"),
        )

        assertTrue(matches.isEmpty())
    }

    @Test
    fun rejectsFalseCueInsideOrdinaryPhrase() {
        val text = "白嘉轩看到园里没一本名贵茶花能欣欣向荣。"

        val matches = KnowledgeExplicitAliasExtractor.extract(text, listOf("白嘉轩"))

        assertTrue(matches.isEmpty())
    }

    @Test
    fun prefersLongestNonOverlappingPersonName() {
        val text = "桐原亮司自称秋吉雄一。"

        val matches = KnowledgeExplicitAliasExtractor.extract(
            text,
            listOf("桐原", "桐原亮司"),
        )

        val match = matches.single()
        assertEquals("桐原亮司", match.canonicalName)
        assertEquals("秋吉雄一", match.aliasText)
        assertEquals("自称", match.cue)
    }

    @Test
    fun rejectsAliasWhoseSpeakerIsAnotherPerson() {
        val text = "谭公尚未答话，那骑驴客抢着说道：“我姓双，名歪，外号叫作‘铁屁股判官’。”"

        val matches = KnowledgeExplicitAliasExtractor.extract(text, listOf("谭公"))

        assertTrue(matches.isEmpty())
    }

    @Test
    fun rejectsPronounSubjectBetweenKnownPersonAndCue() {
        val text = "虚竹听她自称‘姥姥’，心中害怕。"

        val matches = KnowledgeExplicitAliasExtractor.extract(text, listOf("虚竹"))

        assertTrue(matches.isEmpty())
    }

    @Test
    fun rejectsFalseCueBoundaryAndCopulaFragment() {
        val text = "王夫人道：“我们没什么特别名称，就叫它五色茶花。”"

        val matches = KnowledgeExplicitAliasExtractor.extract(text, listOf("王夫人"))

        assertTrue(matches.isEmpty())
    }

    @Test
    fun extractsAliasAfterShortAdverbBeforeCue() {
        val text = "这中年人名叫全冠清，外号‘十方秀才’。"

        val matches = KnowledgeExplicitAliasExtractor.extract(text, listOf("全冠清"))

        val match = matches.single()
        assertEquals("全冠清", match.canonicalName)
        assertEquals("十方秀才", match.aliasText)
    }

    @Test
    fun extractsCoreferredAliasFromNameOfSentence() {
        val text = "乔峰之名，本来江湖上无人不知，但他既知本姓，此刻便自称萧峰，再带上“契丹人”三字。"

        val matches = KnowledgeExplicitAliasExtractor.extract(text, listOf("乔峰"))

        val match = matches.single()
        assertEquals("乔峰", match.canonicalName)
        assertEquals("萧峰", match.aliasText)
        assertEquals("自称", match.cue)
    }
}
