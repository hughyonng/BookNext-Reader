package com.booknext.app.pdf.textlayer

import com.booknext.app.pdf.reflow.ReflowLayout
import kotlin.math.abs

/*
 * 原版 PDF 的「文字层」：每页一串文字 + 每个字在页面上的位置。
 * 文字版 PDF 的位置来自 PDFBox，扫描版来自 ML Kit 文字识别，两种来源用同一个结构，
 * 后面的长按选词、划线、搜索、朗读、转电子书都只认这个结构。
 *
 * 坐标一律按页面宽高归一到 0～1，原点在左上角，y 向下增大（和屏幕一致，换算时乘上页面图片的显示大小即可）。
 */

/** 一个字（或一个连字）在页面上的位置；[start]～[end] 是它在 [PageText.text] 里的范围 */
data class Glyph(
    val start: Int,
    val end: Int,
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
) {
    val cx: Float get() = (x0 + x1) / 2f
    val cy: Float get() = (y0 + y1) / 2f
    val height: Float get() = y1 - y0
}

/** 归一化坐标里的矩形（0～1） */
data class NRect(val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
    val width: Float get() = x1 - x0
    val height: Float get() = y1 - y0
    fun contains(x: Float, y: Float, slack: Float = 0f): Boolean =
        x >= x0 - slack && x <= x1 + slack && y >= y0 - slack && y <= y1 + slack
}

/** 文字层来源：PDF 自带的文字，或者文字识别（扫描版） */
enum class TextSource { PDF, OCR }

/**
 * 一页的文字层。
 * [text] 里一行一行用 '\n' 隔开（行内按需要补了空格），[glyphs] 按 [Glyph.start] 从小到大排好，
 * 补的空格和换行没有位置（不在 glyphs 里）。
 */
data class PageText(
    val page: Int,
    val text: String,
    val glyphs: List<Glyph>,
    val source: TextSource = TextSource.PDF,
) {
    val isEmpty: Boolean get() = glyphs.isEmpty() || text.isBlank()

    /** 每一行在 [text] 里的范围（不含末尾的 '\n'） */
    val lineRanges: List<IntRange> by lazy {
        val out = ArrayList<IntRange>()
        var s = 0
        for (i in text.indices) if (text[i] == '\n') { out += s until i; s = i + 1 }
        if (s <= text.length) out += s until text.length
        out
    }

    /** [offset] 在第几行 */
    fun lineOf(offset: Int): Int {
        val ranges = lineRanges
        for ((i, r) in ranges.withIndex()) if (offset <= r.last + 1) return i
        return (ranges.size - 1).coerceAtLeast(0)
    }

    /** 某一行里的字 */
    fun glyphsOfLine(line: Int): List<Glyph> {
        val r = lineRanges.getOrNull(line) ?: return emptyList()
        return glyphs.filter { it.start >= r.first && it.start <= r.last }
    }

    companion object {
        val EMPTY = PageText(-1, "", emptyList())
    }
}

/** 建文字层时的输入：一个字的文字和位置（单位：PDF 的点，原点左上） */
data class RawGlyph(
    val s: String,
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
    /** 字号（点）；不知道时用字高 */
    val size: Float = y1 - y0,
)

/** 把一页零散的字排成文字层（PDFBox 和文字识别共用） */
object PageTextBuilder {

    /**
     * [pageW] / [pageH] 是页面的宽高（点），用来把位置归一到 0～1。
     * 分行：字的垂直中心离当前行中心不超过半个字高就算同一行；行内按 x 排序；
     * 行内两个字之间按 [ReflowLayout.needSpace] 的规则补空格（中文之间不补）。
     */
    fun build(page: Int, raw: List<RawGlyph>, pageW: Float, pageH: Float, source: TextSource = TextSource.PDF): PageText {
        if (raw.isEmpty() || pageW <= 0f || pageH <= 0f) return PageText(page, "", emptyList(), source)
        val chars = raw.filter { it.s.isNotEmpty() && it.s.isNotBlank() && it.x1 >= it.x0 && it.y1 >= it.y0 }
        if (chars.isEmpty()) return PageText(page, "", emptyList(), source)
        val rows = groupRows(chars)
        val sb = StringBuilder()
        val glyphs = ArrayList<Glyph>(chars.size)
        rows.forEachIndexed { ri, row ->
            if (ri > 0) sb.append('\n')
            var prev: RawGlyph? = null
            for (c in row) {
                val p = prev
                if (p != null) {
                    val gap = c.x0 - p.x1
                    val size = maxOf(c.size, p.size, 1f)
                    val pc = p.s.last()
                    val cc = c.s.first()
                    // 行内的大空隙（分栏、表格）也补一个空格，免得两栏的字粘在一起
                    if (ReflowLayout.needSpace(pc, cc, gap, size) || gap > 2.5f * size) sb.append(' ')
                }
                val start = sb.length
                sb.append(c.s)
                glyphs += Glyph(
                    start, sb.length,
                    (c.x0 / pageW).coerceIn(0f, 1f), (c.y0 / pageH).coerceIn(0f, 1f),
                    (c.x1 / pageW).coerceIn(0f, 1f), (c.y1 / pageH).coerceIn(0f, 1f),
                )
                prev = c
            }
        }
        return PageText(page, sb.toString(), glyphs, source)
    }

    /** 按垂直位置分行，行与行从上到下、行内从左到右 */
    internal fun groupRows(chars: List<RawGlyph>): List<List<RawGlyph>> {
        val sorted = chars.sortedWith(compareBy({ (it.y0 + it.y1) / 2f }, { it.x0 }))
        val rows = ArrayList<MutableList<RawGlyph>>()
        var cy = Float.NaN
        var ch = 0f
        for (c in sorted) {
            val mid = (c.y0 + c.y1) / 2f
            val h = (c.y1 - c.y0).coerceAtLeast(0.5f)
            if (rows.isNotEmpty() && abs(mid - cy) <= 0.5f * maxOf(h, ch)) {
                rows.last().add(c)
                // 行中心取已有字的平均，避免上标、标点把行拉偏
                val n = rows.last().size
                cy += (mid - cy) / n
                ch = maxOf(ch, h)
            } else {
                rows += mutableListOf(c)
                cy = mid
                ch = h
            }
        }
        return rows.map { r -> r.sortedBy { it.x0 } }
    }
}
