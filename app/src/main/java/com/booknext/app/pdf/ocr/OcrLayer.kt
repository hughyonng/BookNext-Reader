package com.booknext.app.pdf.ocr

import com.booknext.app.ai.MiniJson
import com.booknext.app.pdf.reflow.RLine
import com.booknext.app.pdf.reflow.RSpan
import com.booknext.app.pdf.reflow.RawPage
import com.booknext.app.pdf.textlayer.Glyph
import com.booknext.app.pdf.textlayer.PageText
import com.booknext.app.pdf.textlayer.PageTextBuilder
import com.booknext.app.pdf.textlayer.RawGlyph
import com.booknext.app.pdf.textlayer.TextSource

/**
 * 文字识别结果 → 文字层（纯 Kotlin，可单元测试；真正调用 ML Kit 的部分在 [PdfOcr]）。
 * 识别结果是「行 → 词（元素）」，每个词有一个框；中文一个词常常是好几个字，这里把框按字数平分给每个字。
 */
object OcrLayer {

    /** 识别出来的一个词（元素）：文字和它在图片上的框（像素） */
    data class Element(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int)

    /** 识别出来的一行 */
    data class Line(val elements: List<Element>)

    /**
     * 把一页的识别结果变成文字层。
     * [imgW] / [imgH] 是送去识别的图片大小（像素），[pageW] / [pageH] 是 PDF 页面大小（点）：先换算成点，
     * 再交给 [PageTextBuilder]（和文字版 PDF 同一套分行、补空格的规则）。
     */
    fun fromLines(page: Int, lines: List<Line>, imgW: Int, imgH: Int, pageW: Float, pageH: Float): PageText {
        if (imgW <= 0 || imgH <= 0 || pageW <= 0f || pageH <= 0f) return PageText(page, "", emptyList(), TextSource.OCR)
        val sx = pageW / imgW
        val sy = pageH / imgH
        val raws = ArrayList<RawGlyph>()
        for (line in lines) for (el in line.elements) {
            val chars = splitChars(el.text)
            if (chars.isEmpty() || el.right <= el.left || el.bottom <= el.top) continue
            val w = (el.right - el.left).toFloat() / chars.size
            val top = el.top * sy
            val bottom = el.bottom * sy
            chars.forEachIndexed { k, s ->
                val x0 = (el.left + k * w) * sx
                val x1 = (el.left + (k + 1) * w) * sx
                raws += RawGlyph(s, x0, top, x1, bottom, size = bottom - top)
            }
        }
        return PageTextBuilder.build(page, raws, pageW, pageH, TextSource.OCR)
    }

    /** 按「字」切开（一个汉字、一个字母、一个表情都算一个；跳过空白） */
    fun splitChars(s: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val n = Character.charCount(cp)
            val part = s.substring(i, i + n)
            if (part.isNotBlank()) out += part
            i += n
        }
        return out
    }

    /**
     * 扫描版转电子书：用识别结果替换 PDF 页面里的文字行（[base] 来自 PDFBox，保留它的页面大小和图片位置）。
     * 每一行变成一个 [RLine]，坐标换回 PDF 的点；字号取这一行字高的中位数。这一页没识别（[pt] 为 null）时没有文字行。
     */
    fun toRawPage(pt: PageText?, base: RawPage): RawPage {
        if (pt == null || pt.isEmpty) return base.copy(lines = emptyList(), verticalChars = 0)
        val w = base.width
        val h = base.height
        val lines = ArrayList<RLine>()
        for ((li, r) in pt.lineRanges.withIndex()) {
            if (r.isEmpty()) continue
            val gs = pt.glyphsOfLine(li)
            if (gs.isEmpty()) continue
            val text = pt.text.substring(r.first, r.last + 1)
            if (text.isBlank()) continue
            val heights = gs.map { (it.y1 - it.y0) * h }.sorted()
            val size = heights[heights.size / 2].coerceIn(4f, 96f)
            val x0 = gs.minOf { it.x0 } * w
            val x1 = gs.maxOf { it.x1 } * w
            val bottom = gs.maxOf { it.y1 } * h
            // RLine 的 y1 是基线附近：识别框的底边往上收一点
            val y1 = bottom - size * 0.15f
            lines += RLine(x0, y1 - size * 0.85f, x1, y1, size, listOf(RSpan(text)))
        }
        return base.copy(lines = lines, verticalChars = 0)
    }

    // ── 缓存文件（每页一个 JSON：文字 + 每个字的位置） ─────────────────

    private const val VERSION = 1L

    fun encode(pt: PageText): String {
        val flat = ArrayList<Any?>(pt.glyphs.size * 6)
        for (g in pt.glyphs) {
            flat += g.start.toLong(); flat += g.end.toLong()
            flat += r4(g.x0); flat += r4(g.y0); flat += r4(g.x1); flat += r4(g.y1)
        }
        return MiniJson.write(linkedMapOf<String, Any?>("v" to VERSION, "page" to pt.page.toLong(), "text" to pt.text, "g" to flat))
    }

    /** 读缓存；格式不对或版本不认识时返回 null（会重新识别这一页） */
    fun decode(json: String?): PageText? {
        if (json.isNullOrBlank()) return null
        val m = MiniJson.obj(MiniJson.parseOrNull(json)) ?: return null
        if ((m["v"] as? Number)?.toLong() != VERSION) return null
        val page = (m["page"] as? Number)?.toInt() ?: return null
        val text = MiniJson.str(m["text"]) ?: return null
        val flat = MiniJson.arr(m["g"]) ?: return null
        if (flat.size % 6 != 0) return null
        val glyphs = ArrayList<Glyph>(flat.size / 6)
        var i = 0
        while (i < flat.size) {
            val s = (flat[i] as? Number)?.toInt() ?: return null
            val e = (flat[i + 1] as? Number)?.toInt() ?: return null
            if (s < 0 || e < s || e > text.length) return null
            glyphs += Glyph(s, e,
                (flat[i + 2] as? Number)?.toFloat() ?: return null, (flat[i + 3] as? Number)?.toFloat() ?: return null,
                (flat[i + 4] as? Number)?.toFloat() ?: return null, (flat[i + 5] as? Number)?.toFloat() ?: return null)
            i += 6
        }
        return PageText(page, text, glyphs, TextSource.OCR)
    }

    private fun r4(f: Float): Double = Math.round(f * 10000.0) / 10000.0
}
