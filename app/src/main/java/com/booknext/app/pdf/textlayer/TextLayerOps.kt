package com.booknext.app.pdf.textlayer

import java.text.BreakIterator
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 文字层上的纯计算（不依赖安卓界面，可单元测试）：
 * 点中哪个字、选区吸附到词 / 句 / 段、选区变成每行一个矩形、取选区前后文、屏幕和页面坐标互换。
 */
object TextLayerOps {

    /** 句末标点（「选中本句」和朗读分句用） */
    private const val SENT_END = "。！？!?…；;"

    /**
     * 点 ([x], [y])（页面归一化坐标）落在哪个字上，返回这个字在文字里的起点。
     * 先找正好包住这个点的字（四周放宽 [slack]）；没有就找同一行里左右最近的字（不超过两个字宽）。
     * 点在空白处返回 null。
     */
    fun hitOffset(pt: PageText, x: Float, y: Float, slack: Float = 0.004f): Int? {
        if (pt.isEmpty) return null
        pt.glyphs.firstOrNull { it.x0 - slack <= x && x <= it.x1 + slack && it.y0 - slack <= y && y <= it.y1 + slack }
            ?.let { return it.start }
        var best: Glyph? = null
        var bestDx = Float.MAX_VALUE
        for (g in pt.glyphs) {
            if (y < g.y0 - slack || y > g.y1 + slack) continue
            val dx = when {
                x < g.x0 -> g.x0 - x
                x > g.x1 -> x - g.x1
                else -> 0f
            }
            val limit = 2f * (g.x1 - g.x0).coerceAtLeast(0.004f)
            if (dx <= limit && dx < bestDx) { best = g; bestDx = dx }
        }
        return best?.start
    }

    /**
     * 拖动把手时：离 ([x], [y]) 最近的字（不要求正好点中；纵向距离算三倍，优先同一行）。
     * 返回把手应该落在的位置（两个字之间）：过了最近那个字的中线就算到它后面。
     */
    fun nearestOffset(pt: PageText, x: Float, y: Float): Int? {
        if (pt.isEmpty) return null
        var best: Glyph? = null
        var bestD = Float.MAX_VALUE
        for (g in pt.glyphs) {
            val dx = when { x < g.x0 -> g.x0 - x; x > g.x1 -> x - g.x1; else -> 0f }
            val dy = when { y < g.y0 -> g.y0 - y; y > g.y1 -> y - g.y1; else -> 0f }
            val d = sqrt(dx * dx + 9f * dy * dy)
            if (d < bestD) { best = g; bestD = d }
        }
        val g = best ?: return null
        // 把手落在两个字之间：过了这个字的中线就算到它后面
        return if (x > g.cx) g.end else g.start
    }

    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '\'' || c == '’' || c == '-' || c == '_'

    /**
     * 长按吸附到词：用系统分词（安卓上的 BreakIterator 由 ICU 实现，中文按词典分词）；
     * 分不出来时西文按字母数字连起来的一串，中文退回一个字。最长 40 个字。
     */
    fun wordRange(text: String, offset: Int): IntRange {
        if (text.isEmpty()) return IntRange.EMPTY
        val o = offset.coerceIn(0, text.length - 1)
        val c = text[o]
        if (c.isWhitespace()) return o..o
        if (c.isLetterOrDigit() && !ReflowLayoutBridge.isCjk(c)) {
            var s = o
            var e = o
            while (s > 0 && isWordChar(text[s - 1]) && !ReflowLayoutBridge.isCjk(text[s - 1])) s--
            while (e < text.length - 1 && isWordChar(text[e + 1]) && !ReflowLayoutBridge.isCjk(text[e + 1])) e++
            // 词两头的连字符、撇号不算
            while (s < e && !text[s].isLetterOrDigit()) s++
            while (e > s && !text[e].isLetterOrDigit()) e--
            return s..minOf(e, s + 39)
        }
        if (!ReflowLayoutBridge.isCjk(c) || !c.isLetter()) return o..o
        return try {
            val bi = BreakIterator.getWordInstance(Locale.CHINA)
            bi.setText(text)
            val end = bi.following(o)
            val start = bi.previous()
            if (start in 0..o && end > o && end - start in 1..40 && text.substring(start, end).none { it.isWhitespace() }) start until end
            else o..o
        } catch (_: Exception) {
            o..o
        }
    }

    /** 选中本句：前后到句末标点为止（行末换行不算断句），最长 400 字 */
    fun sentenceRange(text: String, offset: Int): IntRange {
        if (text.isEmpty()) return IntRange.EMPTY
        val o = offset.coerceIn(0, text.length - 1)
        var s = o
        while (s > 0 && !isSentenceEnd(text, s - 1) && o - s < 400) s--
        var e = o
        while (e < text.length - 1 && !isSentenceEnd(text, e) && e - o < 400) e++
        // 句末的引号、括号一起带上
        while (e < text.length - 1 && text[e + 1] in "”’」』）)\"") e++
        while (s < e && text[s].isWhitespace()) s++
        return s..e
    }

    private fun isSentenceEnd(text: String, i: Int): Boolean {
        val c = text[i]
        if (c in SENT_END) return true
        // 英文句号：后面是空白、换行或结尾，且前面不是数字（2.5 这样的小数不断）
        if (c == '.') {
            val next = text.getOrNull(i + 1)
            val prev = text.getOrNull(i - 1)
            return (next == null || next.isWhitespace()) && prev != null && !prev.isDigit()
        }
        return false
    }

    /**
     * 选中本段：按行的几何关系判断段落——上一行以句末标点结尾、且（明显没写满，或下一行首行缩进）就断段。
     * 行宽和左边界取这一页的众数（大多数正文行的样子）。
     */
    fun paragraphRange(pt: PageText, offset: Int): IntRange {
        if (pt.isEmpty) return IntRange.EMPTY
        val ranges = pt.lineRanges
        val geo = ranges.indices.map { li ->
            val gs = pt.glyphsOfLine(li)
            if (gs.isEmpty()) null else NRect(gs.minOf { it.x0 }, gs.minOf { it.y0 }, gs.maxOf { it.x1 }, gs.maxOf { it.y1 })
        }
        val widths = geo.filterNotNull().map { it.x1 }
        val lefts = geo.filterNotNull().map { it.x0 }
        if (widths.isEmpty()) return sentenceRange(pt.text, offset)
        val right = mode(widths)
        val left = mode(lefts)
        val avgH = geo.filterNotNull().map { it.height }.average().toFloat().coerceAtLeast(0.002f)
        // 一个字有多宽（按字的中位数；x 和 y 按页面宽、高分别归一，不能直接拿字高比横向距离）
        val avgW = pt.glyphs.map { it.x1 - it.x0 }.sorted().let { it[it.size / 2] }.coerceAtLeast(0.002f)
        fun breakAfter(li: Int): Boolean {
            val g = geo.getOrNull(li) ?: return true
            val next = geo.getOrNull(li + 1) ?: return true
            val t = pt.text.substring(ranges[li].first, ranges[li].last + 1).trimEnd()
            val endsSentence = t.isNotEmpty() && (t.last() in SENT_END || t.last() == '.' || t.last() == ':' || t.last() == '：')
            val short = g.x1 < right - 2f * avgW
            val indented = next.x0 > left + 0.8f * avgW
            val gapBig = next.y0 - g.y1 > 1.2f * avgH
            return gapBig || (endsSentence && (short || indented))
        }
        val line = pt.lineOf(offset)
        var a = line
        while (a > 0 && !breakAfter(a - 1)) a--
        var b = line
        while (b < ranges.size - 1 && !breakAfter(b)) b++
        val s = ranges[a].first
        val e = ranges[b].last
        return if (e >= s) s..e else sentenceRange(pt.text, offset)
    }

    /** 一组数里最常见的值（按 1% 的精度归组），用来估正文的左右边界 */
    private fun mode(v: List<Float>): Float {
        if (v.isEmpty()) return 0f
        return v.groupingBy { (it * 100).toInt() }.eachCount().maxByOrNull { it.value }!!.key / 100f + 0.005f
    }

    /** 选区 [start, end)（文字里的位置）在页面上的矩形：每行一个，合并同一行的字 */
    fun rectsFor(pt: PageText, start: Int, end: Int): List<NRect> {
        if (pt.isEmpty || end <= start) return emptyList()
        val byLine = LinkedHashMap<Int, NRect>()
        for (g in pt.glyphs) {
            if (g.end <= start || g.start >= end) continue
            val li = pt.lineOf(g.start)
            val r = byLine[li]
            byLine[li] = if (r == null) NRect(g.x0, g.y0, g.x1, g.y1)
            else NRect(minOf(r.x0, g.x0), minOf(r.y0, g.y0), maxOf(r.x1, g.x1), maxOf(r.y1, g.y1))
        }
        return byLine.values.toList()
    }

    /** 选区前后各取 [n] 个字（换行换成空格），存划线、发给 AI 时用 */
    fun context(text: String, start: Int, end: Int, n: Int = 32): Pair<String, String> {
        val s = start.coerceIn(0, text.length)
        val e = end.coerceIn(s, text.length)
        val before = text.substring((s - n).coerceAtLeast(0), s).replace('\n', ' ')
        val after = text.substring(e, (e + n).coerceAtMost(text.length)).replace('\n', ' ')
        return before to after
    }

    /**
     * 原版 PDF 的选区文字：行与行之间按电子书的接法接起来——中文直接接上，西文补一个空格，
     * 行末连字符（exam-\nple）去掉。存进划线的原文，切到电子书时也能对得上。
     */
    fun joinLines(s: String): String {
        if (!s.contains('\n')) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '\n') { sb.append(c); i++; continue }
            val prev = sb.lastOrNull()
            val next = s.getOrNull(i + 1)
            when {
                prev == null || next == null -> {}
                prev == '-' && sb.length >= 2 && sb[sb.length - 2].isLetter() && next.isLowerCase() -> sb.setLength(sb.length - 1)
                ReflowLayoutBridge.isCjk(prev) || ReflowLayoutBridge.isCjk(next) -> {}
                prev.isWhitespace() || next.isWhitespace() -> {}
                else -> sb.append(' ')
            }
            i++
        }
        return sb.toString()
    }

    // ── 屏幕 ↔ 页面坐标 ──────────────────────────────

    /** 屏幕上的点（相对页面图片左上角，像素）→ 页面归一化坐标；超出页面返回 null */
    fun toPage(px: Float, py: Float, imgW: Float, imgH: Float): Pair<Float, Float>? {
        if (imgW <= 0f || imgH <= 0f) return null
        val x = px / imgW
        val y = py / imgH
        if (x < -0.02f || x > 1.02f || y < -0.02f || y > 1.02f) return null
        return x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f)
    }

    /** 页面归一化矩形 → 屏幕像素矩形（相对页面图片左上角） */
    fun toScreen(r: NRect, imgW: Float, imgH: Float): NRect = NRect(r.x0 * imgW, r.y0 * imgH, r.x1 * imgW, r.y1 * imgH)

    /**
     * 页面图片在它的方框里实际画在哪（像素，相对方框左上角）：
     * 按宽铺满（[fitHeight] 为 false）时上下居中，按高铺满时左右居中。页面比例和方框不一样时，划线和选区也跟着对齐。
     */
    fun contentRect(boxW: Float, boxH: Float, imgW: Float, imgH: Float, fitHeight: Boolean): NRect {
        if (boxW <= 0f || boxH <= 0f || imgW <= 0f || imgH <= 0f) return NRect(0f, 0f, boxW.coerceAtLeast(0f), boxH.coerceAtLeast(0f))
        return if (fitHeight) {
            val w = imgW * boxH / imgH
            val left = (boxW - w) / 2f
            NRect(left, 0f, left + w, boxH)
        } else {
            val h = imgH * boxW / imgW
            val top = (boxH - h) / 2f
            NRect(0f, top, boxW, top + h)
        }
    }

    /** 两个点是不是基本在同一个位置（判断「轻点」是不是点在划线上用） */
    fun near(a: Float, b: Float, tol: Float): Boolean = abs(a - b) <= tol
}

/** 只为了复用 ReflowLayout 里判断中日韩文字的规则（保持和重排一致） */
internal object ReflowLayoutBridge {
    fun isCjk(c: Char): Boolean = com.booknext.app.pdf.reflow.ReflowLayout.isCjk(c)
}
