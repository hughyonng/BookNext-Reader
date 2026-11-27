package com.booknext.app.ui.reader

import kotlin.math.ceil
import kotlin.math.max

/**
 * 听书的范围：这次朗读的文字在本章、全书里的位置（按字数算），用来算进度和预计听完时间。
 * 字数都是去掉标签后的正文字数，只用来估算，不要求和屏幕上一字不差。
 */
data class TtsScope(
    /** 本章总字数 */
    val chapterChars: Int,
    /** 这次从本章第几个字开始读 */
    val startInChapter: Int,
    /** 本章之前全书一共多少字 */
    val charsBeforeChapter: Int,
    /** 全书字数 */
    val bookChars: Int,
)

/** 正在读的那一句（EPUB 用它在正文里高亮、翻页跟随） */
data class TtsCurrent(
    /** 第几次朗读（每次开始朗读加一，用来丢掉过时的回调） */
    val session: Long,
    /** 谁发起的朗读，例如「epub:3」表示 EPUB 第 4 章 */
    val tag: String,
    val index: Int,
    val text: String,
    /** 这一句前面约 40 个字（同一句在章里出现多次时用来区分） */
    val before: String,
    /** 这一句在这次朗读文字里的起点 */
    val offset: Int,
)

/** 一次朗读自然读完了（不是被停止）：EPUB 据此接着读下一章 */
data class TtsFinished(val session: Long, val tag: String)

/** 进度（0～1）和预计还要多少秒；没有章节 / 全书信息时对应项为 null */
data class TtsStats(
    val sessionPercent: Float,
    val sessionSecondsLeft: Int,
    val chapterPercent: Float? = null,
    val chapterSecondsLeft: Int? = null,
    val bookPercent: Float? = null,
    val bookSecondsLeft: Int? = null,
)

/** 听书进度与预计时间的计算（纯 Kotlin，可单元测试） */
object TtsEstimate {
    /** 系统朗读 1.0 倍速时，中文每秒大约读 4.2 个字 */
    const val CJK_BASE_CPS = 4.2f
    /** 英文每秒大约 14 个字母（约 2.5 个词） */
    const val LATIN_BASE_CPS = 14f

    /** 文字里中日韩字符占多少（只看前 [sample] 个非空白字符） */
    fun cjkRatio(text: String, sample: Int = 2000): Float {
        var cjk = 0
        var all = 0
        for (c in text) {
            if (c.isWhitespace()) continue
            all++
            if (isCjk(c)) cjk++
            if (all >= sample) break
        }
        return if (all == 0) 1f else cjk.toFloat() / all
    }

    private fun isCjk(c: Char): Boolean {
        val b = Character.UnicodeBlock.of(c)
        return b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
            b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            b == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS ||
            b == Character.UnicodeBlock.HIRAGANA || b == Character.UnicodeBlock.KATAKANA ||
            b == Character.UnicodeBlock.HANGUL_SYLLABLES
    }

    /** 1.0 倍速下每秒读多少字：优先用实测值，没有实测就按中英文比例估 */
    fun baseCps(measured: Float?, cjkRatio: Float): Float {
        if (measured != null && measured in 0.5f..60f) return measured
        val r = cjkRatio.coerceIn(0f, 1f)
        return r * CJK_BASE_CPS + (1 - r) * LATIN_BASE_CPS
    }

    /** 当前语速下每秒读多少字 */
    fun cps(base: Float, rate: Float): Float = base * rate.coerceIn(0.5f, 2f)

    fun seconds(chars: Int, cps: Float): Int =
        if (chars <= 0) 0 else ceil(chars / max(cps, 0.1f)).toInt()

    /**
     * 测速：一句话 [chars] 个字用了 [millis] 毫秒，折算回 1.0 倍速，再和旧值平滑合并。
     * 太短、或者算出来明显不对（引擎卡住、跳过）的不算，返回旧值。
     */
    fun updateMeasured(old: Float?, chars: Int, millis: Long, rate: Float): Float? {
        if (chars < 2 || millis < 300) return old
        val base = chars / (millis / 1000f) / rate.coerceIn(0.5f, 2f)
        if (base !in 0.5f..60f) return old
        return if (old == null) base else old * 0.7f + base * 0.3f
    }

    /** 根据这次朗读已经读到第几个字，算本次 / 本章 / 全书的进度和剩余时间 */
    fun stats(sessionChars: Int, spoken: Int, scope: TtsScope?, cps: Float): TtsStats {
        val total = sessionChars.coerceAtLeast(0)
        val done = spoken.coerceIn(0, total)
        val sessionPct = if (total == 0) 1f else done.toFloat() / total
        val base = TtsStats(sessionPct, seconds(total - done, cps))
        if (scope == null || scope.chapterChars <= 0) return base
        val chapterPos = (scope.startInChapter.coerceAtLeast(0) + done).coerceIn(0, scope.chapterChars)
        val chapterPct = chapterPos.toFloat() / scope.chapterChars
        val chapterLeft = seconds(scope.chapterChars - chapterPos, cps)
        if (scope.bookChars <= 0) return base.copy(chapterPercent = chapterPct, chapterSecondsLeft = chapterLeft)
        val bookPos = (scope.charsBeforeChapter.coerceAtLeast(0) + chapterPos).coerceIn(0, scope.bookChars)
        return base.copy(
            chapterPercent = chapterPct, chapterSecondsLeft = chapterLeft,
            bookPercent = bookPos.toFloat() / scope.bookChars,
            bookSecondsLeft = seconds(scope.bookChars - bookPos, cps),
        )
    }

    /** 「约 12 分钟」「约 2 小时 5 分钟」 */
    fun formatDuration(sec: Int): String = when {
        sec <= 0 -> "马上读完"
        sec < 60 -> "不到 1 分钟"
        sec < 3600 -> "约 ${ceil(sec / 60.0).toInt()} 分钟"
        else -> {
            val h = sec / 3600
            val m = ceil((sec % 3600) / 60.0).toInt()
            when {
                m >= 60 -> "约 ${h + 1} 小时"
                m == 0 -> "约 $h 小时"
                else -> "约 $h 小时 $m 分钟"
            }
        }
    }

    /** 百分比取整（加一点点余量，避免 0.45 这样的小数因为浮点误差显示成 44%） */
    private fun pct(p: Float) = "${(p.coerceIn(0f, 1f) * 100 + 0.001f).toInt()}%"

    /** 一行进度说明：「本章 45% · 还要约 6 分钟　全书 12% · 约 5 小时」 */
    fun line(s: TtsStats): String {
        val ch = s.chapterPercent
        if (ch == null) return "已读 ${pct(s.sessionPercent)} · 还要${formatDuration(s.sessionSecondsLeft)}"
        val sb = StringBuilder("本章 ${pct(ch)} · 还要${formatDuration(s.chapterSecondsLeft ?: 0)}")
        val bk = s.bookPercent
        if (bk != null) sb.append("　全书 ${pct(bk)} · ${formatDuration(s.bookSecondsLeft ?: 0)}")
        return sb.toString()
    }
}

/**
 * EPUB 朗读的发起方标记：哪本书（文件）、第几章、是不是「从这里朗读」、
 * 这次的文字是不是因为太长被截断了（截断的读完后在本章接着读，没截断的读完后读下一章）。
 */
data class TtsTag(val fileKey: String, val chapter: Int, val fromHere: Boolean, val cut: Boolean)

object TtsTags {
    private const val PREFIX = "epub"

    fun build(t: TtsTag): String =
        listOf(PREFIX, t.fileKey.replace("|", "_"), t.chapter, if (t.fromHere) 1 else 0, if (t.cut) 1 else 0).joinToString("|")

    /** 不是 EPUB 发起的朗读（TXT、原版 PDF）返回 null */
    fun parse(s: String?): TtsTag? {
        val p = s?.split('|') ?: return null
        if (p.size != 5 || p[0] != PREFIX) return null
        val ch = p[2].toIntOrNull() ?: return null
        if (ch < 0) return null
        return TtsTag(p[1], ch, p[3] == "1", p[4] == "1")
    }

    /**
     * 这次朗读的字数范围：本章多少字、从第几个字开始（朗读一直读到章末，所以起点 = 本章字数 - 朗读字数）、
     * 前面几章一共多少字、全书多少字。[chapterLengths] 是「章序号 → 字数」，没有这一章时返回 null。
     */
    fun scopeFor(chapterLengths: List<Pair<Int, Int>>, chapter: Int, sessionChars: Int): TtsScope? {
        val chChars = chapterLengths.firstOrNull { it.first == chapter }?.second ?: return null
        if (chChars <= 0) return null
        val before = chapterLengths.filter { it.first < chapter }.sumOf { it.second.coerceAtLeast(0) }
        val total = chapterLengths.sumOf { it.second.coerceAtLeast(0) }
        return TtsScope(chChars, (chChars - sessionChars).coerceAtLeast(0), before, total)
    }
}
