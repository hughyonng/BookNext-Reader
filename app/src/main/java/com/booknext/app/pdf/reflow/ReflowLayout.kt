package com.booknext.app.pdf.reflow

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * PDF 重排的版面规则（纯 Kotlin，不依赖安卓，方便写单元测试）。
 *
 * 规则来源：LightRead 的 pdf-reflow 设计（只借鉴思路和阈值，代码自己写）：
 *  1. 页眉页脚：顶部/底部 8% 内、数字归一后在 ≥3 页重复，或者本身就是页码 → 删掉
 *  2. 目录页：大半是「标题……页码」的行 → 整页略过
 *  3. 正文字号取字数加权的众数；比正文大 15% 且不止出现在一页的字号算标题，从大到小编为 1～3 级
 *  4. 正文左边界：至少 1/4 正文行共享的最小 x0；右边界：x1 众数和 90 分位里大的那个
 *  5. 段落还原：一行写到右边界就是折行，直接接下一行；没写满、首行缩进、空行、字号变了才断段；
 *     跨页/跨栏时上一行写满、没有句末标点、下一行不缩进 → 接着上一段
 *  6. 中日韩文字接行不补空格，西文补空格，行尾连字符还原
 *  7. 图片和表格按区域整块裁成图，图注（图 1 / 表 1 / Figure 1）单独成段
 *  8. 双栏：跨栏的行 → 左栏 → 右栏
 */
object ReflowLayout {

    private fun half(v: Float): Float = (v * 2f).roundToInt() / 2f

    // ── 1. 全书统计 ─────────────────────────────────────────

    fun metrics(pages: List<RawPage>): BookMetrics {
        val sizeChars = HashMap<Float, Int>()
        for (p in pages) for (l in p.lines) {
            val n = l.text.count { !it.isWhitespace() }
            if (n == 0) continue
            val k = half(l.size)
            sizeChars[k] = (sizeChars[k] ?: 0) + n
        }
        val body = sizeChars.maxByOrNull { it.value }?.key ?: 10f

        val gaps = HashMap<Float, Int>()
        for (p in pages) {
            val bl = p.lines.filter { abs(half(it.size) - body) < 0.6f }.sortedBy { it.y1 }
            for (i in 1 until bl.size) {
                val d = bl[i].y1 - bl[i - 1].y1
                if (d > body * 0.8f && d < body * 3f) {
                    val k = half(d)
                    gaps[k] = (gaps[k] ?: 0) + 1
                }
            }
        }
        val pitch = gaps.maxByOrNull { it.value }?.key ?: (body * 1.4f)

        // 标题字号：比正文大 15%；只出现在封面（第 0 页）上的大字号不算（多半是书名）
        val sizePages = HashMap<Float, MutableSet<Int>>()
        for (p in pages) for (l in p.lines) {
            if (l.size > body * 1.15f && l.text.isNotBlank() && l.text.trim().length <= 80) {
                sizePages.getOrPut(half(l.size)) { mutableSetOf() }.add(p.index)
            }
        }
        val heads = sizePages.filter { (_, pg) -> pg.size >= 2 || (pg.size == 1 && pg.first() != 0) }
            .keys.sortedDescending().take(3)
        return BookMetrics(bodySize = body, pitch = pitch, headingSizes = heads)
    }

    // ── 2. 页眉页脚、页码 ──────────────────────────────────

    private val PAGE_NO = Regex(
        "^[\\s\\-–—·•|]*(\\d{1,4}|[ivxlcdm]{1,7}|第\\s*\\d{1,4}\\s*页|page\\s*\\d{1,4}(\\s*(of|/)\\s*\\d{1,4})?|\\d{1,4}\\s*/\\s*\\d{1,4})[\\s\\-–—·•|]*$",
        RegexOption.IGNORE_CASE,
    )

    fun isPageNumber(t: String): Boolean = PAGE_NO.matches(t.trim())

    private fun runKey(t: String): String =
        t.trim().replace(Regex("\\d+"), "#").replace(Regex("\\s+"), " ").lowercase()

    private fun inBand(p: RawPage, l: RLine, band: Float = 0.08f): Boolean =
        l.y1 <= p.height * band || l.y0 >= p.height * (1f - band)

    fun stripRunning(pages: List<RawPage>): List<RawPage> {
        val keyPages = HashMap<String, MutableSet<Int>>()
        for (p in pages) for (l in p.lines) {
            if (inBand(p, l)) {
                val k = runKey(l.text)
                if (k.isNotBlank()) keyPages.getOrPut(k) { mutableSetOf() }.add(p.index)
            }
        }
        val minRepeat = if (pages.size >= 3) 3 else Int.MAX_VALUE
        return pages.map { p ->
            p.copy(lines = p.lines.filterNot { l ->
                inBand(p, l) && (isPageNumber(l.text) || (keyPages[runKey(l.text)]?.size ?: 0) >= minRepeat)
            })
        }
    }

    // ── 3. 目录页 ──────────────────────────────────────────

    private val LEADER = Regex("(\\.{3,}|…{2,}|·{3,}|(\\s\\.){3,}|_{3,}|-{4,})\\s*\\d{1,4}\\s*$")

    fun isTocPage(p: RawPage): Boolean {
        val ls = p.lines.filter { it.text.isNotBlank() }
        if (ls.size < 5) return false
        val leader = ls.count { LEADER.containsMatchIn(it.text) }
        if (leader >= ls.size * 0.5f) return true
        val rightNums = ls.count { it.text.trim().all { c -> c.isDigit() } && it.x0 > p.width * 0.6f }
        return rightNums >= ls.size * 0.4f
    }

    // ── 4. 行的分类 ─────────────────────────────────────────

    private val BULLET = Regex("^[•●○◦■□◆◇▪▫►▶‣⁃∙·\\-–*]\\s+")
    private val NUMBERED = Regex("^(\\d{1,3}[.)、]|[（(]\\d{1,3}[)）]|[①-⑳]|[a-zA-Z][.)])\\s*\\S")
    private val CAPTION = Regex("^(图|表|圖|Figure|Fig\\.?|Table|Tab\\.?)\\s*[\\d一二三四五六七八九十]+([.\\-–]\\d+)*", RegexOption.IGNORE_CASE)
    private val CHAPTER_WORD = Regex("^(第[一二三四五六七八九十百千零〇\\d]+[章节回篇部卷]|chapter\\s+[\\dIVXLC]+\\b|part\\s+[\\dIVXLC]+\\b)", RegexOption.IGNORE_CASE)

    private const val SENT_END = "。！？；…」』”’）)】.!?;:：\"'"

    fun endsSentence(t: String): Boolean {
        val c = t.trimEnd().lastOrNull() ?: return true
        return c in SENT_END
    }

    /**
     * 同一行里两个字之间要不要补空格（规则 v3）。
     * 两端对齐的西文 PDF 会把词间距压窄，标点后面更窄，原来「> 0.22 倍字号」的门槛会把空格吞掉
     * （lost.However、fold,with）。中日韩文字之间从不补空格。
     */
    fun needSpace(pc: Char, cc: Char, gap: Float, size: Float): Boolean {
        if (pc.isWhitespace() || cc.isWhitespace()) return false
        if (isCjk(pc) && isCjk(cc)) return false
        if (isCjk(pc) || isCjk(cc)) return gap > 0.22f * size
        if (gap > 0.15f * size) return true
        if (!cc.isLetter()) return false
        return when (pc) {
            ',', ';', ':', '!', '?' -> gap > -0.05f * size
            '.' -> cc.isUpperCase() && gap > 0.04f * size
            else -> false
        }
    }

    private val SUP = mapOf('0' to '\u2070', '1' to '\u00B9', '2' to '\u00B2', '3' to '\u00B3', '4' to '\u2074',
        '5' to '\u2075', '6' to '\u2076', '7' to '\u2077', '8' to '\u2078', '9' to '\u2079')

    /** 脚注上标：比本行字号小两成以上，或者基线抬高 1/4 字号以上的数字（y 向下为正） */
    fun isSuperscriptDigit(s: String, size: Float, baseline: Float, lineSize: Float, lineBaseline: Float): Boolean =
        s.isNotEmpty() && s.all { it in '0'..'9' } &&
            (size <= 0.8f * lineSize || lineBaseline - baseline > 0.25f * lineSize)

    fun toSuperscript(s: String): String = buildString { for (c in s) append(SUP[c] ?: c) }

    /** 按前 2 万字粗判语言：西文字母明显多于中日韩文字就当英文（用于 lang 属性和自动断词） */
    fun guessLang(text: String): String {
        var cjk = 0; var latin = 0
        for (c in text.take(20000)) {
            if (isCjk(c)) cjk++ else if (c in 'a'..'z' || c in 'A'..'Z') latin++
        }
        return if (latin > cjk * 3 && latin > 200) "en" else "zh-CN"
    }

    fun isCjk(c: Char): Boolean {
        val s = try { Character.UnicodeScript.of(c.code) } catch (_: Exception) { return false }
        return s == Character.UnicodeScript.HAN || s == Character.UnicodeScript.HIRAGANA ||
            s == Character.UnicodeScript.KATAKANA || s == Character.UnicodeScript.HANGUL ||
            c in '\u3000'..'\u303F' || c in '\uFF00'..'\uFFEF'
    }

    fun headingLevel(l: RLine, m: BookMetrics): Int {
        if (l.size <= m.bodySize * 1.15f) return 0
        val i = m.headingSizes.indexOfFirst { abs(it - half(l.size)) < 0.6f }
        return if (i >= 0) i + 1 else 0
    }

    // ── 5. 栏与边界 ─────────────────────────────────────────

    /** 一行在页面上的位置：所属的栏（0 = 跨栏/单栏，1 = 左栏，2 = 右栏） */
    data class Placed(val line: RLine, val col: Int)

    data class Edges(val left: Float, val right: Float) {
        val width: Float get() = (right - left).coerceAtLeast(1f)
    }

    fun edges(lines: List<RLine>, bodySize: Float): Edges? {
        if (lines.isEmpty()) return null
        val body = lines.filter { abs(it.size - bodySize) < 1f }.ifEmpty { lines }
        val xs = body.map { it.x0 }.sorted()
        val need = maxOf(2, (body.size + 3) / 4)
        var left = xs.first()
        for (c in xs) {
            if (xs.count { abs(it - c) <= 2f } >= need) { left = c; break }
        }
        val x1s = body.map { it.x1 }.sorted()
        val p90 = x1s[((x1s.size - 1) * 0.9f).roundToInt()]
        val mode = x1s.groupBy { (it / 2f).roundToInt() * 2f }.maxByOrNull { it.value.size }?.key ?: p90
        return Edges(left, maxOf(p90, mode))
    }

    /** 判断是不是双栏，并排好阅读顺序：跨栏的行 → 左栏 → 右栏 */
    fun order(page: RawPage, lines: List<RLine>): List<Placed> {
        val sorted = lines.sortedWith(compareBy({ it.y1 }, { it.x0 }))
        if (sorted.size < 8) return sorted.map { Placed(it, 0) }
        val minX = sorted.minOf { it.x0 }
        val maxX = sorted.maxOf { it.x1 }
        val cw = (maxX - minX).coerceAtLeast(1f)
        val mid = (minX + maxX) / 2f
        val left = sorted.filter { it.width < cw * 0.55f && it.x1 <= mid + it.size }
        val right = sorted.filter { it.width < cw * 0.55f && it.x0 >= mid - it.size }
        val two = left.size >= 4 && right.size >= 4 && (left.size + right.size) >= sorted.size * 0.6f
        if (!two) return sorted.map { Placed(it, 0) }
        val leftSet = left.toHashSet()
        val rightSet = right.toHashSet()
        val out = ArrayList<Placed>()
        val bufL = ArrayList<RLine>()
        val bufR = ArrayList<RLine>()
        fun flush() {
            bufL.forEach { out += Placed(it, 1) }; bufL.clear()
            bufR.forEach { out += Placed(it, 2) }; bufR.clear()
        }
        for (l in sorted) {
            when (l) {
                in leftSet -> bufL += l
                in rightSet -> bufR += l
                else -> { flush(); out += Placed(l, 0) }
            }
        }
        flush()
        return out
    }

    // ── 6. 表格（多列对齐的行）→ 整块裁成图 ───────────────

    /** 同一条基线上有 ≥3 段、连续 ≥2 行 → 当成表格 */
    fun findTables(lines: List<RLine>): List<RRect> {
        if (lines.size < 6) return emptyList()
        val rows = ArrayList<MutableList<RLine>>()
        for (l in lines.sortedWith(compareBy({ it.y1 }, { it.x0 }))) {
            val last = rows.lastOrNull()
            if (last != null && abs(last[0].y1 - l.y1) < l.size * 0.5f) last += l else rows += mutableListOf(l)
        }
        val out = ArrayList<RRect>()
        var run = ArrayList<MutableList<RLine>>()
        fun close() {
            if (run.size >= 2) {
                val all = run.flatten()
                out += RRect(all.minOf { it.x0 } - 2f, all.minOf { it.y0 } - 2f, all.maxOf { it.x1 } + 2f, all.maxOf { it.y1 } + 3f)
            }
            run = ArrayList()
        }
        for (r in rows) {
            if (r.size >= 3) {
                val prev = run.lastOrNull()
                if (prev != null && r[0].y1 - prev[0].y1 > r[0].size * 3.5f) close()
                run.add(r)
            } else close()
        }
        close()
        return out
    }

    // ── 7. 拼段落 ───────────────────────────────────────────

    private class Cur(
        val kind: BlockKind,
        val page: Int,
        val y: Float,
        val level: Int = 0,
    ) {
        val spans = ArrayList<RSpan>()
        var last: RLine? = null
        var lastPage: Int = -1
        var lastCol: Int = 0
        var lastFull: Boolean = false
        var firstX0: Float = 0f
    }

    private fun addSpans(dst: MutableList<RSpan>, src: List<RSpan>) {
        for (s in src) {
            if (s.text.isEmpty()) continue
            val prev = dst.lastOrNull()
            if (prev != null && prev.bold == s.bold && prev.italic == s.italic && prev.mono == s.mono) {
                dst[dst.size - 1] = prev.copy(text = prev.text + s.text)
            } else dst += s
        }
    }

    /** 把下一行接到段落末尾：中日韩不补空格，西文补空格，行尾连字符还原 */
    fun joinInto(dst: MutableList<RSpan>, next: List<RSpan>) {
        val nextSpans = next.toMutableList()
        while (nextSpans.isNotEmpty() && nextSpans[0].text.isBlank()) nextSpans.removeAt(0)
        if (nextSpans.isEmpty()) return
        nextSpans[0] = nextSpans[0].copy(text = nextSpans[0].text.trimStart())
        // 去掉段落末尾的空白
        while (dst.isNotEmpty() && dst.last().text.isBlank()) dst.removeAt(dst.size - 1)
        if (dst.isEmpty()) { addSpans(dst, nextSpans); return }
        val lastSpan = dst.last()
        val prevText = lastSpan.text.trimEnd()
        dst[dst.size - 1] = lastSpan.copy(text = prevText)
        val a = prevText.lastOrNull() ?: ' '
        val b = nextSpans[0].text.firstOrNull() ?: ' '
        if (a == '-' && prevText.length >= 2 && prevText[prevText.length - 2].isLetter() && b.isLowerCase()) {
            dst[dst.size - 1] = lastSpan.copy(text = prevText.dropLast(1))
        } else if (!(isCjk(a) || isCjk(b))) {
            addSpans(dst, listOf(RSpan(" ", lastSpan.bold, lastSpan.italic, lastSpan.mono)))
        }
        addSpans(dst, nextSpans)
    }

    private fun stripBullet(spans: List<RSpan>): List<RSpan> {
        val first = spans.firstOrNull() ?: return spans
        val t = first.text.trimStart()
        val m = BULLET.find(t) ?: return spans
        return listOf(first.copy(text = "• " + t.substring(m.range.last + 1))) + spans.drop(1)
    }

    /**
     * 把所有页变成一串块。[pages] 应该已经去掉了页眉页脚（[stripRunning]）。
     */
    fun blocks(pages: List<RawPage>, m: BookMetrics): List<Block> {
        val out = ArrayList<Block>()
        var cur: Cur? = null
        val deferredFigures = ArrayList<Block>()

        fun flush() {
            val c = cur ?: return
            val spans = c.spans.toMutableList()
            while (spans.isNotEmpty() && spans.last().text.isBlank()) spans.removeAt(spans.size - 1)
            if (spans.isNotEmpty()) {
                spans[spans.size - 1] = spans.last().copy(text = spans.last().text.trimEnd())
                out += Block(c.kind, c.page, c.y, spans, c.level)
            }
            cur = null
            if (deferredFigures.isNotEmpty()) { out += deferredFigures; deferredFigures.clear() }
        }

        for (page in pages) {
            if (isTocPage(page)) { flush(); continue }
            val h = page.height.coerceAtLeast(1f)
            // 图片（≥ 页面 1.5%）和表格裁成图；落在里面的文字丢掉
            val pageArea = page.width * page.height
            val figs = (page.images.filter { it.area >= pageArea * 0.015f } + findTables(page.lines))
                .sortedBy { it.y0 }
            val lines = page.lines.filter { l -> l.text.isNotBlank() && figs.none { f -> f.contains(l) } }
            val placed = order(page, lines)
            val edgeByCol = HashMap<Int, Edges>()
            for (col in 0..2) {
                val ls = placed.filter { it.col == col }.map { it.line }
                edges(ls, m.bodySize)?.let { edgeByCol[col] = it }
            }
            val pendingFigs = figs.toMutableList()

            fun emitFigure(f: RRect) {
                val fb = Block(BlockKind.FIGURE, page.index, f.y0 / h, rect = f)
                val c = cur
                if (c != null && c.lastFull && !endsSentence(c.last?.text ?: "")) deferredFigures += fb
                else { flush(); out += fb }
            }

            for ((idx, pl) in placed.withIndex()) {
                val l = pl.line
                // 位置在这一行之前的图先放出来
                while (pendingFigs.isNotEmpty() && pendingFigs[0].y1 <= l.y1) emitFigure(pendingFigs.removeAt(0))
                val e = edgeByCol[pl.col] ?: edgeByCol[0] ?: Edges(l.x0, l.x1)
                val t = l.text.trim()
                val full = e.right - l.x1 <= maxOf(1.5f * l.size, 0.06f * e.width)
                val indented = l.x0 - e.left > 0.9f * l.size
                val level0 = headingLevel(l, m)
                val nextLine = placed.getOrNull(idx + 1)?.line
                val boldHead = level0 == 0 && l.allBold && t.length <= 30 && !endsSentence(t) && !full &&
                    l.size >= m.bodySize * 0.95f && (cur == null || cur?.lastFull != true) &&
                    (nextLine == null || !nextLine.allBold || nextLine.y1 - l.y1 > m.pitch * 1.5f)
                val wordHead = level0 == 0 && !boldHead && t.length <= 30 && !full && CHAPTER_WORD.containsMatchIn(t) &&
                    (cur == null || cur?.lastFull != true)
                val level = when {
                    level0 > 0 && t.length <= 80 -> level0
                    boldHead || wordHead -> minOf(m.headingSizes.size + 1, 3).coerceAtLeast(if (wordHead) 1 else 2)
                    else -> 0
                }

                if (level > 0) {
                    val c = cur
                    // 多行标题：紧挨着的同级标题行合成一个
                    if (c != null && c.kind == BlockKind.H && c.level == level && c.lastPage == page.index &&
                        (l.y1 - (c.last?.y1 ?: 0f)) < l.size * 2f) {
                        joinInto(c.spans, l.spans); c.last = l
                    } else {
                        flush()
                        val n = Cur(BlockKind.H, page.index, l.y0 / h, level)
                        addSpans(n.spans, l.spans); n.last = l; n.lastPage = page.index; n.lastCol = pl.col
                        cur = n
                    }
                    continue
                }

                if (l.allMono) {
                    val c = cur
                    val pad = " ".repeat(((l.x0 - e.left) / (l.size * 0.6f)).toInt().coerceIn(0, 40))
                    if (c != null && c.kind == BlockKind.PRE) {
                        c.spans += RSpan("\n" + pad + l.text.trimEnd(), mono = true); c.last = l; c.lastPage = page.index
                    } else {
                        flush()
                        val n = Cur(BlockKind.PRE, page.index, l.y0 / h)
                        n.spans += RSpan(pad + l.text.trimEnd(), mono = true); n.last = l; n.lastPage = page.index; n.lastCol = pl.col
                        cur = n
                    }
                    continue
                }

                val startKind = when {
                    CAPTION.containsMatchIn(t) -> BlockKind.CAPTION
                    BULLET.containsMatchIn(t) || NUMBERED.containsMatchIn(t) -> BlockKind.LI
                    else -> null
                }

                val c = cur
                val continues = if (c == null || c.kind == BlockKind.H || c.kind == BlockKind.PRE || startKind != null) {
                    false
                } else {
                    val last = c.last
                    if (last == null) false
                    else if (c.lastPage != page.index || c.lastCol != pl.col) {
                        // 跨页或跨栏：上一行没有句末标点、写满（或是参差右边的长行）、这一行不缩进 → 接上
                        (c.lastFull || last.width >= 0.6f * e.width) && !endsSentence(last.text) && !indented
                    } else {
                        val gapTooBig = l.y1 - last.y1 > maxOf(m.pitch * 1.6f, l.size * 2.2f)
                        val sizeChanged = abs(l.size - last.size) > 1.5f
                        val liHanging = c.kind == BlockKind.LI && l.x0 > c.firstX0 + 0.5f * l.size
                        // 写满了接上；没写满但不是句末标点、又有六成栏宽（右边不对齐的排版）也接上（设计文档 §四.6）
                        val raggedGo = !c.lastFull && !endsSentence(last.text) && last.width >= 0.6f * e.width
                        (c.lastFull || raggedGo) && !gapTooBig && !sizeChanged && (!indented || liHanging)
                    }
                }

                if (continues && c != null) {
                    joinInto(c.spans, l.spans)
                    c.last = l; c.lastPage = page.index; c.lastCol = pl.col; c.lastFull = full
                } else {
                    flush()
                    val kind = startKind ?: BlockKind.P
                    val n = Cur(kind, page.index, l.y0 / h)
                    addSpans(n.spans, if (kind == BlockKind.LI) stripBullet(l.spans) else l.spans)
                    n.last = l; n.lastPage = page.index; n.lastCol = pl.col; n.lastFull = full; n.firstX0 = l.x0
                    cur = n
                }
            }
            while (pendingFigs.isNotEmpty()) emitFigure(pendingFigs.removeAt(0))
        }
        flush()
        return out
    }

    // ── 8. 切章、切文件 ─────────────────────────────────────

    fun chapters(blocks: List<Block>, outline: List<OutlineItem>, bookTitle: String): List<RChapter> {
        if (blocks.isEmpty()) return emptyList()
        val starts = ArrayList<Pair<Int, String>>() // 块下标 → 章名

        val minLevel = outline.minOfOrNull { it.level }
        val top = outline.filter { it.level == minLevel }.sortedBy { it.page }
        if (top.size >= 2) {
            for (o in top) {
                val onPage = blocks.indexOfFirst { it.page == o.page && it.kind == BlockKind.H }
                val idx = if (onPage >= 0) onPage else blocks.indexOfFirst { it.page >= o.page }
                if (idx >= 0 && starts.none { it.first == idx }) starts += idx to o.title.trim().ifBlank { "第 ${o.page + 1} 页" }
            }
        } else {
            val hs = blocks.filter { it.kind == BlockKind.H }
            val lv = hs.minOfOrNull { it.level }
            if (lv != null && hs.count { it.level == lv } >= 2) {
                blocks.forEachIndexed { i, b -> if (b.kind == BlockKind.H && b.level == lv) starts += i to b.text.trim() }
            }
        }
        if (starts.isEmpty()) {
            // 没有书签也没有标题：每 10 页一部分
            val maxPage = blocks.maxOf { it.page }
            var p = blocks.first().page
            while (p <= maxPage) {
                val idx = blocks.indexOfFirst { it.page >= p }
                if (idx >= 0 && starts.none { it.first == idx }) {
                    val endP = minOf(p + 9, maxPage)
                    starts += idx to (if (p == endP) "第 ${p + 1} 页" else "第 ${p + 1}–${endP + 1} 页")
                }
                p += 10
            }
        }
        starts.sortBy { it.first }
        val out = ArrayList<RChapter>()
        if (starts.first().first > 0) {
            out += RChapter(bookTitle.ifBlank { "开始" }, blocks.subList(0, starts.first().first))
        }
        for ((i, s) in starts.withIndex()) {
            val end = starts.getOrNull(i + 1)?.first ?: blocks.size
            if (end > s.first) out += RChapter(s.second.take(60), blocks.subList(s.first, end))
        }
        return out
    }

    /** 每章再按页切成不超过约 [maxChars] 字的文件，方便原版和电子书之间按页对齐 */
    fun sections(chapters: List<RChapter>, maxChars: Int = 5000): List<RSection> {
        val out = ArrayList<RSection>()
        for (ch in chapters) {
            var buf = ArrayList<Block>()
            var chars = 0
            var first = true
            fun cut() {
                if (buf.isEmpty()) return
                out += RSection(ch.title, first, buf.first().page, buf)
                first = false
                buf = ArrayList(); chars = 0
            }
            for (b in ch.blocks) {
                val prev = buf.lastOrNull()
                if (prev != null && ((chars >= maxChars && b.page != prev.page) || chars >= maxChars * 2)) cut()
                buf.add(b)
                chars += b.text.length + if (b.kind == BlockKind.FIGURE) 300 else 0
            }
            cut()
        }
        return out
    }

    /** 原版第 [page] 页对应电子书里的第几个文件 */
    fun sectionForPage(starts: List<Int>, page: Int): Int {
        var r = 0
        for ((i, s) in starts.withIndex()) if (s <= page) r = i else break
        return r
    }

    // ── 9. 输出 XHTML ───────────────────────────────────────

    fun esc(s: String): String = buildString(s.length + 8) {
        for (c in s) when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            else -> if (c.code < 0x20 && c != '\n' && c != '\t') append(' ') else append(c)
        }
    }

    private fun spansHtml(spans: List<RSpan>): String = buildString {
        for (s in spans) {
            var t = esc(s.text)
            if (s.mono) t = "<code>$t</code>"
            if (s.italic) t = "<i>$t</i>"
            if (s.bold) t = "<b>$t</b>"
            append(t)
        }
    }

    fun html(sec: RSection, imageHref: (Block) -> String?): String = buildString {
        val counter = HashMap<Int, Int>()
        for (b in sec.blocks) {
            val n = (counter[b.page] ?: 0) + 1
            counter[b.page] = n
            val id = "b${b.page + 1}_$n"
            when (b.kind) {
                BlockKind.H -> {
                    val tag = "h" + (b.level + 1).coerceIn(2, 4)
                    append("<$tag id=\"$id\">${spansHtml(b.spans)}</$tag>\n")
                }
                BlockKind.P -> append("<p id=\"$id\">${spansHtml(b.spans)}</p>\n")
                BlockKind.LI -> append("<p class=\"li\" id=\"$id\">${spansHtml(b.spans)}</p>\n")
                BlockKind.CAPTION -> append("<p class=\"cap\" id=\"$id\">${spansHtml(b.spans)}</p>\n")
                BlockKind.PRE -> append("<pre id=\"$id\">${esc(b.text)}</pre>\n")
                BlockKind.FIGURE -> {
                    val href = imageHref(b)
                    if (href != null) append("<div class=\"fig\" id=\"$id\"><img src=\"$href\" alt=\"\"/></div>\n")
                }
            }
        }
        if (isEmpty()) append("<p></p>\n")
    }

    const val CSS = """p { text-align: justify; }
html[lang|="en"] p { hyphens: auto; -webkit-hyphens: auto; }
p.li { text-indent: 0; padding-left: 1.2em; text-indent: -1.2em; }
p.cap { text-indent: 0; text-align: center; font-size: 0.88em; opacity: 0.75; }
div.fig { text-align: center; margin: 0.8em 0; text-indent: 0; }
div.fig img { max-width: 100%; }
pre { white-space: pre-wrap; font-size: 0.85em; text-indent: 0; }
h2, h3, h4 { text-align: left; }
"""
}
