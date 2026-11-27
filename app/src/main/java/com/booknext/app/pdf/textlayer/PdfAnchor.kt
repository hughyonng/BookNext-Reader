package com.booknext.app.pdf.textlayer

import com.booknext.app.ai.MiniJson
import com.booknext.app.pdf.reflow.ReflowLayout
import com.booknext.app.ui.reader.Excerpts

/**
 * PDF 划线在「原版」和「电子书」两种形态之间互通。
 *
 * 不管在哪种形态划的线，都能拿到三样东西：原版页码（bnPage）、原文（text.highlight）、前后各一小段（text.before / after）。
 * - 电子书形态划的线：Readium 的 Locator JSON，本身带 text，存的时候我们补了 bnPage（见 [Excerpts.tagLocator]）；
 * - 原版形态划的线：我们自己的格式 [originalLocator]，`bnPdf = 1`，另外记下在文字层里的位置 bnStart / bnEnd。
 * 显示时按页码去那一页（以及前后一页）的文字层里找原文；找不到就算「未能定位」，在笔记里标出来，不悄悄丢。
 */
object PdfAnchor {

    const val KEY_PDF = "bnPdf"
    const val KEY_START = "bnStart"
    const val KEY_END = "bnEnd"

    /** 划线里和定位有关的部分 */
    data class Mark(
        /** 原版页码，从 1 开始 */
        val page: Int,
        val highlight: String,
        val before: String = "",
        val after: String = "",
        /** 原版划线记下的文字层位置；电子书划线没有 */
        val start: Int? = null,
        val end: Int? = null,
        val original: Boolean = false,
    )

    /** 在原版某一页上找到的位置 */
    data class Hit(val pageIndex: Int, val start: Int, val end: Int)

    /** 原版 PDF 上新划线的位置信息（JSON） */
    fun originalLocator(page1: Int, start: Int, end: Int, highlight: String, before: String, after: String, chapter: String): String {
        val m = LinkedHashMap<String, Any?>()
        m["href"] = "pdf:$page1"
        m["type"] = "application/pdf"
        m[KEY_PDF] = 1L
        m[Excerpts.KEY_PAGE] = page1.toLong()
        m[KEY_START] = start.toLong()
        m[KEY_END] = end.toLong()
        if (chapter.isNotBlank()) m[Excerpts.KEY_CHAPTER] = chapter.trim()
        m["text"] = linkedMapOf<String, Any?>("before" to before, "highlight" to highlight, "after" to after)
        return MiniJson.write(m)
    }

    /** 这条划线是不是在原版形态里划的 */
    fun isOriginal(locatorJson: String): Boolean {
        if (!locatorJson.trimStart().startsWith("{")) return false
        val m = MiniJson.obj(MiniJson.parseOrNull(locatorJson)) ?: return false
        return (m[KEY_PDF] as? Number)?.toInt() == 1
    }

    /**
     * 读出划线的定位信息。[sectionStarts] 是电子书每一节在原版的起始页（老的电子书划线没记 bnPage 时用来推页码）。
     * 读不出页码或原文时返回 null（例如 TXT 的划线、没有选中文字的书签）。
     */
    fun parse(locatorJson: String, selectedText: String, sectionStarts: List<Int>): Mark? {
        if (!locatorJson.trimStart().startsWith("{")) return null
        val m = MiniJson.obj(MiniJson.parseOrNull(locatorJson)) ?: return null
        val page = Excerpts.pageOf(locatorJson, sectionStarts) ?: return null
        val t = MiniJson.obj(m["text"])
        val hl = (MiniJson.str(t?.get("highlight")) ?: "").ifBlank { selectedText }
        if (hl.isBlank()) return null
        val original = (m[KEY_PDF] as? Number)?.toInt() == 1
        return Mark(
            page = page,
            highlight = hl,
            before = MiniJson.str(t?.get("before")) ?: "",
            after = MiniJson.str(t?.get("after")) ?: "",
            start = (m[KEY_START] as? Number)?.toInt(),
            end = (m[KEY_END] as? Number)?.toInt(),
            original = original,
        )
    }

    // ── 文字比对（去掉空白、换行、软连字符，上标数字还原，西文不分大小写） ─────────────

    private val SUP_BACK = mapOf('\u2070' to '0', '\u00B9' to '1', '\u00B2' to '2', '\u00B3' to '3', '\u2074' to '4',
        '\u2075' to '5', '\u2076' to '6', '\u2077' to '7', '\u2078' to '8', '\u2079' to '9')

    /** 比对用的规范化文字，以及规范化后每个字在原文里的位置 */
    class Norm(val s: String, val map: IntArray)

    fun normalize(src: String): Norm {
        val sb = StringBuilder(src.length)
        val map = IntArray(src.length)
        var n = 0
        var i = 0
        while (i < src.length) {
            val c = src[i]
            // 行末连字符：exam-\nple → example
            if (c == '-' && src.getOrNull(i + 1) == '\n' && src.getOrNull(i - 1)?.isLetter() == true &&
                src.getOrNull(i + 2)?.isLowerCase() == true) { i++; continue }
            if (c.isWhitespace() || c == '\u00AD' || c == '\u200B' || c == '\uFEFF') { i++; continue }
            val d = SUP_BACK[c] ?: c
            sb.append(if (d in 'A'..'Z') d + 32 else d)
            map[n++] = i
            i++
        }
        return Norm(sb.toString(), map.copyOf(n))
    }

    /**
     * 在 [text] 里找 [highlight]，有多处时用前后文挑最像的一处；返回原文里的范围 [start, end)。
     * 完全对不上时，较长的原文再试「开头 12 字 + 结尾 12 字」（容忍中间少量差异，比如电子书里补了空格或上标）。
     */
    fun find(text: String, highlight: String, before: String = "", after: String = ""): IntRange? {
        val nt = normalize(text)
        val nh = normalize(highlight).s
        if (nh.isEmpty() || nt.s.isEmpty()) return null
        val nb = normalize(before).s
        val na = normalize(after).s
        var bestStart = -1
        var bestEnd = -1
        var bestScore = -1
        var from = 0
        while (true) {
            val at = nt.s.indexOf(nh, from)
            if (at < 0) break
            val score = commonSuffix(nt.s, at, nb) + commonPrefix(nt.s, at + nh.length, na)
            if (score > bestScore) { bestScore = score; bestStart = at; bestEnd = at + nh.length }
            from = at + 1
        }
        if (bestStart < 0 && nh.length >= 24) {
            val head = nh.take(12)
            val tail = nh.takeLast(12)
            var f = 0
            while (true) {
                val a = nt.s.indexOf(head, f)
                if (a < 0) break
                val b = nt.s.indexOf(tail, a + head.length)
                if (b >= 0 && (b + tail.length - a) <= (nh.length * 1.3f).toInt() + 4 && (b + tail.length - a) >= (nh.length * 0.7f).toInt()) {
                    val score = commonSuffix(nt.s, a, nb) + commonPrefix(nt.s, b + tail.length, na)
                    if (score > bestScore) { bestScore = score; bestStart = a; bestEnd = b + tail.length }
                }
                f = a + 1
            }
        }
        if (bestStart < 0) return null
        val s = nt.map[bestStart]
        val e = nt.map[bestEnd - 1] + 1
        return s until e
    }

    /** text 在 [end] 之前和 [before] 末尾有多少个字相同 */
    private fun commonSuffix(text: String, end: Int, before: String): Int {
        var k = 0
        while (k < before.length && end - 1 - k >= 0 && text[end - 1 - k] == before[before.length - 1 - k]) k++
        return k
    }

    private fun commonPrefix(text: String, start: Int, after: String): Int {
        var k = 0
        while (k < after.length && start + k < text.length && text[start + k] == after[k]) k++
        return k
    }

    /**
     * 在原版里定位一条划线：先看它记下的位置还对不对（原版划的线），再在它那一页里找原文，
     * 找不到再试前后各一页（电子书里推出来的页码可能差一页）。[layer] 按页序号（从 0 开始）给出文字层。
     */
    fun locateOriginal(mark: Mark, pageCount: Int, layer: (Int) -> PageText?): Hit? {
        val p0 = mark.page - 1
        if (p0 !in 0 until pageCount) return null
        val pt = layer(p0)
        if (pt != null && !pt.isEmpty && mark.start != null && mark.end != null) {
            val s = mark.start
            val e = mark.end
            if (s in 0 until e && e <= pt.text.length &&
                normalize(pt.text.substring(s, e)).s == normalize(mark.highlight).s) return Hit(p0, s, e)
        }
        for (p in listOf(p0, p0 + 1, p0 - 1)) {
            if (p !in 0 until pageCount) continue
            val t = (if (p == p0) pt else layer(p)) ?: continue
            if (t.isEmpty) continue
            val r = find(t.text, mark.highlight, mark.before, mark.after) ?: continue
            return Hit(p, r.first, r.last + 1)
        }
        return null
    }

    /** 原版划线在电子书里属于第几节（按页码） */
    fun sectionOf(mark: Mark, sectionStarts: List<Int>): Int =
        if (sectionStarts.isEmpty()) 0 else ReflowLayout.sectionForPage(sectionStarts, mark.page - 1)

    /** 原版划线交给 Readium 定位时用的引文：行与行按电子书的接法接起来 */
    fun reflowQuote(mark: Mark): Triple<String, String, String> =
        Triple(TextLayerOps.joinLines(mark.before), TextLayerOps.joinLines(mark.highlight), TextLayerOps.joinLines(mark.after))

    /** 电子书某一节的纯文字里有没有这条划线的原文（判断「未能定位」用） */
    fun inSectionText(sectionText: String, mark: Mark): Boolean =
        find(sectionText, mark.highlight, mark.before, mark.after) != null

    /** 电子书一节（xhtml）去掉标签、还原常见实体后的纯文字 */
    fun xhtmlToText(xhtml: String): String {
        val body = xhtml.substringAfter("<body", xhtml).substringAfter('>')
        val noTags = body.replace(Regex("<(script|style)[^>]*>[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<br\\s*/?>|</p>|</h[1-6]>|</div>|</li>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<[^>]+>"), "")
        return noTags.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&#39;", "'").replace("&apos;", "'").replace("&amp;", "&")
    }
}
