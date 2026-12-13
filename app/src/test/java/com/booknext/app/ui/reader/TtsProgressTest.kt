package com.booknext.app.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 听书：进度、预计听完时间、测速、句子定位、朗读标记 */
class TtsProgressTest {
    @Test fun cjkRatioDetectsLanguage() {
        assertEquals(1f, TtsEstimate.cjkRatio("天下大势分久必合"), 0.001f)
        assertEquals(0f, TtsEstimate.cjkRatio("Hello world"), 0.001f)
        assertEquals(0.5f, TtsEstimate.cjkRatio("中文ab"), 0.01f)
        // 空文字按中文算（不会除以 0）
        assertEquals(1f, TtsEstimate.cjkRatio("   "), 0.001f)
    }

    @Test fun baseCpsPrefersMeasuredValue() {
        assertEquals(6f, TtsEstimate.baseCps(6f, 1f), 0.001f)
        assertEquals(TtsEstimate.CJK_BASE_CPS, TtsEstimate.baseCps(null, 1f), 0.001f)
        assertEquals(TtsEstimate.LATIN_BASE_CPS, TtsEstimate.baseCps(null, 0f), 0.001f)
        // 明显不对的实测值不用
        assertEquals(TtsEstimate.CJK_BASE_CPS, TtsEstimate.baseCps(500f, 1f), 0.001f)
        assertEquals(8f, TtsEstimate.cps(4f, 2f), 0.001f)
        assertEquals(1.6f, TtsEstimate.cps(4f, 0.1f), 0.001f) // 语速限制在 0.4～2
    }

    @Test fun secondsRoundsUpAndHandlesEdges() {
        assertEquals(0, TtsEstimate.seconds(0, 4f))
        assertEquals(0, TtsEstimate.seconds(-5, 4f))
        assertEquals(3, TtsEstimate.seconds(9, 4f))
        assertTrue(TtsEstimate.seconds(10, 0f) > 0) // 速度为 0 也不会除以 0
    }

    @Test fun updateMeasuredSmoothsAndIgnoresNoise() {
        // 20 字用 5 秒、1.0 倍速 → 4 字 / 秒
        assertEquals(4f, TtsEstimate.updateMeasured(null, 20, 5000, 1f)!!, 0.001f)
        // 2 倍速下 20 字 2.5 秒 → 折算回 1.0 倍速还是 4
        assertEquals(4f, TtsEstimate.updateMeasured(null, 20, 2500, 2f)!!, 0.001f)
        // 平滑：旧 4、新 8 → 4*0.7 + 8*0.3
        assertEquals(5.2f, TtsEstimate.updateMeasured(4f, 40, 5000, 1f)!!, 0.001f)
        // 太短、字太少、离谱的值都不算
        assertEquals(4f, TtsEstimate.updateMeasured(4f, 20, 100, 1f))
        assertEquals(4f, TtsEstimate.updateMeasured(4f, 1, 5000, 1f))
        assertNull(TtsEstimate.updateMeasured(null, 500, 1000, 1f))
    }

    @Test fun statsWithoutScopeOnlySession() {
        val s = TtsEstimate.stats(1000, 250, null, 5f)
        assertEquals(0.25f, s.sessionPercent, 0.001f)
        assertEquals(150, s.sessionSecondsLeft)
        assertNull(s.chapterPercent)
        assertNull(s.bookPercent)
        // 读到的位置超出范围时夹在 0～总数之间
        assertEquals(1f, TtsEstimate.stats(100, 500, null, 5f).sessionPercent, 0.001f)
        assertEquals(1f, TtsEstimate.stats(0, 0, null, 5f).sessionPercent, 0.001f)
    }

    @Test fun statsWithScopeComputesChapterAndBook() {
        // 本章 2000 字，从第 1000 字读起；前面几章 8000 字；全书 20000 字
        val scope = TtsScope(chapterChars = 2000, startInChapter = 1000, charsBeforeChapter = 8000, bookChars = 20000)
        val s = TtsEstimate.stats(1000, 500, scope, 5f)
        assertEquals(0.75f, s.chapterPercent!!, 0.001f)
        assertEquals(100, s.chapterSecondsLeft)
        assertEquals((8000 + 1500) / 20000f, s.bookPercent!!, 0.001f)
        assertEquals(2100, s.bookSecondsLeft)
        // 没有全书字数：只给本章
        val noBook = TtsEstimate.stats(1000, 0, scope.copy(bookChars = 0), 5f)
        assertNotNull(noBook.chapterPercent)
        assertNull(noBook.bookPercent)
        // 章节字数为 0：当作没有范围
        assertNull(TtsEstimate.stats(1000, 0, scope.copy(chapterChars = 0), 5f).chapterPercent)
    }

    @Test fun formatDuration() {
        assertEquals("马上读完", TtsEstimate.formatDuration(0))
        assertEquals("不到 1 分钟", TtsEstimate.formatDuration(30))
        assertEquals("约 1 分钟", TtsEstimate.formatDuration(60))
        assertEquals("约 2 分钟", TtsEstimate.formatDuration(61))
        assertEquals("约 1 小时", TtsEstimate.formatDuration(3600))
        assertEquals("约 2 小时 5 分钟", TtsEstimate.formatDuration(2 * 3600 + 5 * 60))
        assertEquals("约 2 小时", TtsEstimate.formatDuration(3600 + 59 * 60 + 30)) // 59.5 分钟进位成整小时
    }

    @Test fun lineText() {
        assertEquals("已读 50% · 还要不到 1 分钟", TtsEstimate.line(TtsStats(0.5f, 20)))
        val l = TtsEstimate.line(TtsStats(0.1f, 100, chapterPercent = 0.45f, chapterSecondsLeft = 360, bookPercent = 0.12f, bookSecondsLeft = 5 * 3600))
        assertEquals("本章 45% · 还要约 6 分钟　全书 12% · 约 5 小时", l)
    }

    @Test fun chunkOffsetsFollowTrimmedSentences() {
        val text = "  第一句话写得比较长一些，超过二十个字才会切开。\n第二句也同样写得比较长一些才能单独成段！"
        val chunks = TtsChunks.split(text, 600)
        val off = TtsChunks.offsets(text, chunks)
        assertEquals(chunks.size, off.size)
        for (i in chunks.indices) assertEquals(chunks[i], text.substring(off[i], off[i] + chunks[i].length))
        // 找不到的句子用上一句的结尾，不越界
        val odd = TtsChunks.offsets("abc", listOf("abc", "zzz"))
        assertEquals(0, odd[0]); assertEquals(3, odd[1])
        assertEquals(0, TtsChunks.offsets("", emptyList()).size)
    }

    @Test fun groupedOfflineChunksCombineShortSentences() {
        val text = buildString {
            repeat(5) { append("这是第${it + 1}个短句，用来测试合并朗读分段。") }
        }
        val chunks = TtsChunks.split(text, max = 320, minSentenceChars = 80)
        assertTrue(chunks.size < 5)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { it.length <= 320 })
    }

    @Test fun contextBefore() {
        assertEquals("cde", TtsChunks.contextBefore("abcdefg", 5, 3))
        assertEquals("ab", TtsChunks.contextBefore("abcdefg", 2, 10))
        assertEquals("", TtsChunks.contextBefore("abc", -1, 5))
        assertEquals("abc", TtsChunks.contextBefore("abc", 99, 5))
    }

    @Test fun tagsRoundTrip() {
        val t = TtsTag("a1b2", 3, fromHere = true, cut = false)
        assertEquals(t, TtsTags.parse(TtsTags.build(t)))
        // 文件标记里的分隔符会被替换，不会把格式弄乱
        assertEquals("x_y", TtsTags.parse(TtsTags.build(t.copy(fileKey = "x|y")))!!.fileKey)
        assertNull(TtsTags.parse(""))
        assertNull(TtsTags.parse(null))
        assertNull(TtsTags.parse("txt|a|1|0|0"))
        assertNull(TtsTags.parse("epub|a|-1|0|0"))
        assertNull(TtsTags.parse("epub|a|x|0|0"))
    }

    @Test fun scopeForChapter() {
        val lens = listOf(0 to 1000, 1 to 3000, 3 to 2000)
        val s = TtsTags.scopeFor(lens, 1, 1200)!!
        assertEquals(3000, s.chapterChars)
        assertEquals(1800, s.startInChapter)
        assertEquals(1000, s.charsBeforeChapter)
        assertEquals(6000, s.bookChars)
        // 朗读比本章还长：起点从 0 开始
        assertEquals(0, TtsTags.scopeFor(lens, 0, 5000)!!.startInChapter)
        // 没有这一章（还没建好索引、或这一章太短被跳过）
        assertNull(TtsTags.scopeFor(lens, 2, 100))
        assertNull(TtsTags.scopeFor(emptyList(), 0, 100))
    }
}
