package com.booknext.app.pdf.reflow

/**
 * 判断一本 PDF 适不适合重排（文字版 / 扫描版 / 乱码…）。
 * 阈值参考 LightRead 的判定规则（宁可保守：拿不准就按原版显示）。
 */
object ReflowClassify {

    /** 抽样页码：均匀抽最多 [max] 页；页数多于 3 时跳过封面 */
    fun samplePages(pageCount: Int, max: Int = 6): List<Int> {
        if (pageCount <= 0) return emptyList()
        val start = if (pageCount > 3) 1 else 0
        val n = pageCount - start
        if (n <= max) return (start until pageCount).toList()
        return (0 until max).map { start + (it * n) / max }.distinct()
    }

    fun visibleChars(p: RawPage): Int = p.lines.sumOf { l -> l.text.count { !it.isWhitespace() } }

    private fun isBad(c: Char): Boolean =
        c == '\uFFFD' || (c in '\uE000'..'\uF8FF') || (c.code < 0x20 && c != '\t' && c != '\n' && c != '\r')

    /** 页面上有没有占半页以上的大图 */
    fun bigImage(p: RawPage, ratio: Float): Boolean {
        val pageArea = p.width * p.height
        if (pageArea <= 0f) return false
        return p.images.any { it.area / pageArea >= ratio }
    }

    data class Result(val kind: PdfKind, val reason: String)

    fun classify(pages: List<RawPage>): Result {
        if (pages.isEmpty()) return Result(PdfKind.SCAN, "没有可读的页面")
        val chars = pages.map { visibleChars(it) }
        val textPages = chars.count { it >= 30 }
        val bigImgPages = pages.count { bigImage(it, 0.5f) }
        val n = pages.size.toFloat()
        if (textPages / n <= 0.3f) {
            return if (bigImgPages / n >= 0.5f) Result(PdfKind.SCAN, "页面是图片，没有文字层")
            else Result(PdfKind.SPARSE, "几乎没有文字")
        }
        val all = pages.flatMap { p -> p.lines.flatMap { l -> l.text.toList() } }.filter { !it.isWhitespace() }
        val bad = all.count { isBad(it) }
        if (all.isNotEmpty() && bad.toFloat() / all.size > 0.05f) return Result(PdfKind.GARBLED, "文字层有乱码")
        val vertical = pages.sumOf { it.verticalChars }
        if (all.isNotEmpty() && vertical.toFloat() / all.size > 0.3f) return Result(PdfKind.VERTICAL, "竖排排版")
        if (bigImgPages / n >= 0.6f) return Result(PdfKind.IMAGE, "以图片为主")
        val median = chars.sorted()[chars.size / 2]
        if (median < 150 || textPages / n < 0.6f) return Result(PdfKind.SPARSE, "每页文字较少")
        return Result(PdfKind.TEXT, "文字版")
    }
}
