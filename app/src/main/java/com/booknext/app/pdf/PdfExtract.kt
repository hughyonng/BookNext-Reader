package com.booknext.app.pdf

import com.booknext.app.pdf.reflow.OutlineItem
import com.booknext.app.pdf.reflow.RLine
import com.booknext.app.pdf.reflow.RRect
import com.booknext.app.pdf.reflow.RSpan
import com.booknext.app.pdf.reflow.RawPage
import com.booknext.app.pdf.reflow.ReflowLayout
import com.tom_roush.pdfbox.contentstream.PDFStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.DrawObject
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.contentstream.operator.state.Concatenate
import com.tom_roush.pdfbox.contentstream.operator.state.Restore
import com.tom_roush.pdfbox.contentstream.operator.state.Save
import com.tom_roush.pdfbox.contentstream.operator.state.SetGraphicsStateParameters
import com.tom_roush.pdfbox.contentstream.operator.state.SetMatrix
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlin.math.abs

/**
 * 用 PDFBox（Apache 2.0）从 PDF 里取：每个字的位置/字号/字体、图片的位置、书签。
 * 只读，不改 PDF。调用方负责在后台线程里调用、用完关闭 PDDocument。
 */
object PdfExtract {

    private class CharStripper : PDFTextStripper() {
        val chars = ArrayList<TextPosition>()
        override fun processTextPosition(text: TextPosition) {
            chars.add(text)
        }
    }

    private class ImageFinder(private val pageH: Float) : PDFStreamEngine() {
        val rects = ArrayList<RRect>()

        init {
            addOperator(Concatenate())
            addOperator(DrawObject())
            addOperator(SetGraphicsStateParameters())
            addOperator(Save())
            addOperator(Restore())
            addOperator(SetMatrix())
        }

        override fun processOperator(operator: Operator, operands: MutableList<COSBase>) {
            if (operator.name == "Do") {
                val name = operands.getOrNull(0) as? COSName
                val xo = try { name?.let { resources?.getXObject(it) } } catch (_: Exception) { null }
                if (xo is PDImageXObject) {
                    val m = graphicsState.currentTransformationMatrix
                    val x = m.translateX
                    val y = m.translateY
                    val w = m.scalingFactorX
                    val h = m.scalingFactorY
                    rects += RRect(minOf(x, x + w), pageH - maxOf(y, y + h), maxOf(x, x + w), pageH - minOf(y, y + h))
                    return
                } else if (xo is PDFormXObject) {
                    showForm(xo)
                    return
                }
            }
            super.processOperator(operator, operands)
        }
    }

    private data class Style(val bold: Boolean, val italic: Boolean, val mono: Boolean)

    private val styleCache = HashMap<PDFont, Style>()

    private fun style(font: PDFont?): Style {
        if (font == null) return Style(false, false, false)
        return synchronized(styleCache) {
            styleCache.getOrPut(font) {
                val n = (font.name ?: "").lowercase()
                val d = try { font.fontDescriptor } catch (_: Exception) { null }
                val bold = listOf("bold", "heavy", "black", "semibold", "demi", "-w6", "-w7", "-w8", "-w9", "hei,b").any { n.contains(it) } ||
                    (d != null && (d.isForceBold || d.fontWeight >= 600f))
                val italic = n.contains("italic") || n.contains("oblique") || (d != null && d.isItalic)
                val mono = listOf("mono", "courier", "consol", "code", "menlo").any { n.contains(it) } || (d != null && d.isFixedPitch)
                Style(bold, italic, mono)
            }
        }
    }

    private class Ch(val x: Float, val y: Float, val w: Float, val size: Float, val s: String, val st: Style)

    /** 一页的宽高（考虑页面旋转） */
    fun pageSize(page: PDPage): Pair<Float, Float> {
        val box = page.cropBox ?: page.mediaBox
        return if (page.rotation % 180 == 0) box.width to box.height else box.height to box.width
    }

    /** 取一页的文字行和图片位置 */
    fun page(doc: PDDocument, index: Int): RawPage {
        val page = doc.getPage(index)
        val (pw, ph) = pageSize(page)
        val stripper = CharStripper().apply {
            sortByPosition = false
            startPage = index + 1
            endPage = index + 1
        }
        try { stripper.getText(doc) } catch (_: Exception) { }
        var vertical = 0
        val chars = ArrayList<Ch>(stripper.chars.size)
        for (tp in stripper.chars) {
            val u = tp.unicode ?: continue
            if (u.isEmpty()) continue
            if (tp.dir == 90f || tp.dir == 270f) vertical += u.length
            var size = tp.fontSizeInPt
            if (size < 2f || size > 200f) size = (tp.heightDir * 1.4f).coerceIn(4f, 72f)
            chars += Ch(tp.xDirAdj, tp.yDirAdj, tp.widthDirAdj, size, u, style(tp.font))
        }
        val images = try {
            ImageFinder(ph).also { it.processPage(page) }.rects
                .map { RRect(it.x0.coerceAtLeast(0f), it.y0.coerceAtLeast(0f), it.x1.coerceAtMost(pw), it.y1.coerceAtMost(ph)) }
                .filter { it.width > 4f && it.height > 4f }
        } catch (_: Exception) { emptyList() }
        return RawPage(index, pw, ph, buildLines(chars), images, vertical)
    }

    private fun buildLines(chars: List<Ch>): List<RLine> {
        if (chars.isEmpty()) return emptyList()
        // 1. 按基线分行
        val sorted = chars.sortedWith(compareBy({ it.y }, { it.x }))
        val rows = ArrayList<MutableList<Ch>>()
        var curY = Float.NaN
        var curSize = 0f
        for (c in sorted) {
            if (rows.isNotEmpty() && abs(c.y - curY) <= 0.45f * maxOf(c.size, curSize)) {
                rows.last().add(c)
            } else {
                rows += mutableListOf(c)
                curY = c.y
                curSize = c.size
            }
        }
        // 2. 每行按 x 排序，大空隙处切开（分栏、表格）
        val out = ArrayList<RLine>()
        for (row in rows) {
            row.sortBy { it.x }
            var frag = ArrayList<Ch>()
            for (c in row) {
                val prev = frag.lastOrNull()
                if (prev != null && c.x - (prev.x + prev.w) > 2.5f * maxOf(c.size, prev.size)) {
                    toLine(frag)?.let { out += it }
                    frag = ArrayList()
                }
                frag.add(c)
            }
            toLine(frag)?.let { out += it }
        }
        return out
    }

    private fun toLine(chars: List<Ch>): RLine? {
        if (chars.isEmpty()) return null
        val spans = ArrayList<RSpan>()
        fun add(s: String, st: Style) {
            val last = spans.lastOrNull()
            if (last != null && last.bold == st.bold && last.italic == st.italic && last.mono == st.mono) {
                spans[spans.size - 1] = last.copy(text = last.text + s)
            } else spans += RSpan(s, st.bold, st.italic, st.mono)
        }
        val sizeMode = chars.groupingBy { (it.size * 2f).toInt() / 2f }.eachCount().maxByOrNull { it.value }?.key ?: chars[0].size
        val baseMid = chars.map { it.y }.sorted()[chars.size / 2]
        var prev: Ch? = null
        var prevStr = ""
        for (c in chars) {
            val s = if (chars.size > 3 && ReflowLayout.isSuperscriptDigit(c.s, c.size, c.y, sizeMode, baseMid))
                ReflowLayout.toSuperscript(c.s) else c.s
            val p = prev
            if (p != null) {
                val gap = c.x - (p.x + p.w)
                val pc = prevStr.lastOrNull() ?: ' '
                val cc = s.firstOrNull() ?: ' '
                if (ReflowLayout.needSpace(pc, cc, gap, c.size)) add(" ", c.st)
            }
            add(s, c.st)
            prev = c
            prevStr = s
        }
        if (spans.all { it.text.isBlank() }) return null
        val y1 = chars.maxOf { it.y }
        val last = chars.maxByOrNull { it.x + it.w }!!
        return RLine(chars.first().x, y1 - sizeMode * 0.85f, last.x + last.w, y1, sizeMode, spans)
    }

    /** PDF 书签（目录），最多取三层 */
    fun outline(doc: PDDocument): List<OutlineItem> {
        val root = try { doc.documentCatalog.documentOutline } catch (_: Exception) { null } ?: return emptyList()
        val out = ArrayList<OutlineItem>()
        fun walk(node: PDOutlineNode, level: Int) {
            for (item in node.children()) {
                val pg = try { item.findDestinationPage(doc)?.let { doc.pages.indexOf(it) } } catch (_: Exception) { null }
                if (pg != null && pg >= 0) out += OutlineItem((item.title ?: "").trim(), pg, level)
                if (level < 2) walk(item, level + 1)
                if (out.size > 2000) return
            }
        }
        try { walk(root, 0) } catch (_: Exception) { }
        return out
    }

    /**
     * 一页的文字层（原版 PDF 长按选词、划线、朗读高亮用）：每个字的文字和位置，按行排好。
     * 位置单位是 PDF 的点，原点左上；交给 [PageTextBuilder] 归一到 0～1。
     * 粗体模拟（同一个字在几乎同一位置画两遍）只保留一个。
     */
    fun glyphs(doc: PDDocument, index: Int): com.booknext.app.pdf.textlayer.PageText {
        val page = doc.getPage(index)
        val (pw, ph) = pageSize(page)
        val stripper = CharStripper().apply {
            sortByPosition = false
            startPage = index + 1
            endPage = index + 1
        }
        try { stripper.getText(doc) } catch (_: Exception) { }
        val raws = ArrayList<com.booknext.app.pdf.textlayer.RawGlyph>(stripper.chars.size)
        val seen = HashSet<Long>()
        for (tp in stripper.chars) {
            val u = tp.unicode ?: continue
            if (u.isBlank()) continue
            var size = tp.fontSizeInPt
            if (size < 2f || size > 200f) size = (tp.heightDir * 1.4f).coerceIn(4f, 72f)
            val x0 = tp.xDirAdj
            val base = tp.yDirAdj
            val w = tp.widthDirAdj.coerceAtLeast(size * 0.25f)
            // 同一个字、几乎同一个位置（半个点以内）出现第二次：是加粗用的重影，跳过
            val key = (u.hashCode().toLong() shl 32) xor ((Math.round(x0 * 2f).toLong() shl 16) xor Math.round(base * 2f).toLong())
            if (!seen.add(key)) continue
            raws += com.booknext.app.pdf.textlayer.RawGlyph(
                s = u,
                x0 = x0, y0 = base - size * 0.85f,
                x1 = x0 + w, y1 = base + size * 0.2f,
                size = size,
            )
        }
        return com.booknext.app.pdf.textlayer.PageTextBuilder.build(index, raws, pw, ph)
    }

    /** 一页的纯文字（搜索、朗读用） */
    fun pageText(doc: PDDocument, index: Int): String = try {
        PDFTextStripper().apply {
            sortByPosition = true
            startPage = index + 1
            endPage = index + 1
        }.getText(doc)
    } catch (_: Exception) { "" }
}
