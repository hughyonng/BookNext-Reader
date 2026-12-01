package com.booknext.app.ui.reader.epub

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * D6～D7 重新设计（阶段三）：切句是翻译请求和锚点生成唯一共用的入口，这里的用例必须覆盖
 * 「中文不需要空格也能切」「省略号不会被误切开」这两个曾经真机复现过的现象（见设计文档
 * 第九节），不能只测最简单的英文句号场景。
 */
class BilingualSentenceTest {

    @Test
    fun splitsEnglishSentencesOnTerminalPunctuation() {
        assertEquals(
            listOf("Hello world.", "This is a test."),
            BilingualSentence.split("Hello world. This is a test."),
        )
    }

    @Test
    fun splitsChineseSentencesWithoutRequiringWhitespace() {
        assertEquals(
            listOf("这是第一句。", "这是第二句！"),
            BilingualSentence.split("这是第一句。这是第二句！"),
        )
    }

    @Test
    fun doesNotSplitEllipsisFollowedByLowercaseContinuation() {
        // 真机复现过的场景：省略号后面接的是同一句的续写，不是新句子的开头
        assertEquals(
            listOf("Wait... really?"),
            BilingualSentence.split("Wait... really?"),
        )
    }

    @Test
    fun doesNotSplitAbbreviationFollowedByNumber() {
        // 真机复现过的真实 bug：「Bachelor No. 3 then delivered...」被错切成
        // 「Bachelor No.」和「3 then delivered...」——"No." 是序数缩写，后面的数字不是
        // 小写字母，原规则没有排除数字，误判成了新句子开头。
        assertEquals(
            listOf("Bachelor No. 3 then delivered the news."),
            BilingualSentence.split("Bachelor No. 3 then delivered the news."),
        )
    }

    @Test
    fun splitsAfterQuotedDialogueWhenNextSentenceStartsUppercase() {
        assertEquals(
            listOf("He said, \"Stop!\"", "Then left."),
            BilingualSentence.split("He said, \"Stop!\" Then left."),
        )
    }

    @Test
    fun paragraphWithoutTerminalPunctuationStaysAsOneSentence() {
        assertEquals(
            listOf("no ending here"),
            BilingualSentence.split("no ending here"),
        )
    }

    @Test
    fun blankParagraphReturnsEmptyList() {
        assertEquals(emptyList<String>(), BilingualSentence.split(""))
        assertEquals(emptyList<String>(), BilingualSentence.split("   "))
    }

    @Test
    fun trimsWhitespaceAroundEachSentence() {
        assertEquals(
            listOf("First.", "Second."),
            BilingualSentence.split("  First.   Second.  "),
        )
    }

    @Test
    fun sameInputAlwaysProducesTheSameSentenceCount() {
        // 新架构的关键保证：发模型和生成锚点必须拿到完全一样的结果，这里验证函数本身是纯函数、
        // 多次调用不会漂移（旧实现的句数对不上问题，根源之一就是两处各切一次、结果不稳定）。
        val text = "First sentence. Second one! Third?"
        val a = BilingualSentence.split(text)
        val b = BilingualSentence.split(text)
        assertEquals(a, b)
        assertEquals(3, a.size)
    }
}
