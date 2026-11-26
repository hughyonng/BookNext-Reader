package com.booknext.app.pdf.textlayer

import com.booknext.app.ui.reader.TtsScope

/**
 * 原版 PDF 听书：把几页文字接成一次朗读，并能从朗读位置反查是第几页的第几个字（高亮当前句、翻页跟随用）；
 * 另外按目录把页分成章（听书进度、「问这本书」的全文都按章组织）。纯 Kotlin，可单元测试。
 */
object PdfReadAloud {

    private const val TAG_PREFIX = "pdf"

    /** 一次朗读：文字、包含哪几页、每页在文字里的起点 */
    data class Plan(
        val text: String,
        val pages: List<Int>,
        val pageStarts: List<Int>,
        /** 第一页从第几个字开始读（「从这里朗读」时不是 0） */
        val firstOffset: Int,
    ) {
        /** 读完这一次后接着读的页（没有了为 null） */
        fun nextPage(pageCount: Int): Int? = ((pages.lastOrNull() ?: -1) + 1).takeIf { it in 0 until pageCount }
    }

    /**
     * 从第 [first] 页的第 [fromOffset] 个字开始，往后接若干页，总字数到 [maxChars] 为止（至少一页）。
     * [textOf] 按页序号给出这一页的文字；空页跳过（连着 6 页都是空的就不再往下找）。
     */
    fun plan(first: Int, fromOffset: Int, pageCount: Int, maxChars: Int = 4000, textOf: (Int) -> String): Plan? {
        if (first !in 0 until pageCount) return null
        val sb = StringBuilder()
        val pages = ArrayList<Int>()
        val starts = ArrayList<Int>()
        var p = first
        var firstOff = 0
        while (p < pageCount) {
            var t = textOf(p)
            var off = 0
            if (p == first) {
                off = fromOffset.coerceIn(0, t.length)
                t = t.substring(off)
            }
            if (t.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append('\n')
                if (pages.isEmpty()) firstOff = off
                pages += p
                starts += sb.length
                sb.append(t)
            }
            p++
            if (sb.length >= maxChars && pages.isNotEmpty()) break
            if (pages.isEmpty() && p - first > 5) break
        }
        if (pages.isEmpty()) return null
        return Plan(sb.toString(), pages, starts, firstOff)
    }

    /** 朗读文字里的第 [offset] 个字在哪一页（页序号）、是那一页的第几个字 */
    fun locate(plan: Plan, offset: Int): Pair<Int, Int>? {
        if (plan.pages.isEmpty() || offset < 0 || offset > plan.text.length) return null
        var k = 0
        for (i in plan.pageStarts.indices) if (plan.pageStarts[i] <= offset) k = i else break
        val inPage = offset - plan.pageStarts[k] + if (k == 0) plan.firstOffset else 0
        return plan.pages[k] to inPage
    }

    /** 朗读的发起方标记：pdf|下一页（读完后从这一页接着读；-1 表示没有了） */
    fun tag(next: Int?): String = "$TAG_PREFIX|${next ?: -1}"

    /** 不是原版 PDF 发起的朗读返回 null；没有下一页返回 -1 */
    fun parseTag(tag: String?): Int? {
        val p = tag?.split('|') ?: return null
        if (p.size != 2 || p[0] != TAG_PREFIX) return null
        return p[1].toIntOrNull()
    }

    /**
     * 按目录把页分成章：[tocPages] 是一级目录项所在的页（从 0 开始）；没有目录时每 [chunk] 页算一章。
     * 第一个目录项之前的页（封面、前言）单独算一章。
     */
    fun chapterRanges(tocPages: List<Int>, pageCount: Int, chunk: Int = 10): List<IntRange> {
        if (pageCount <= 0) return emptyList()
        val starts = tocPages.filter { it in 0 until pageCount }.distinct().sorted()
        if (starts.isEmpty()) {
            val size = chunk.coerceAtLeast(1)
            return (0 until pageCount step size).map { it..minOf(it + size - 1, pageCount - 1) }
        }
        val all = if (starts.first() > 0) listOf(0) + starts else starts
        return all.mapIndexed { k, s -> s..((all.getOrNull(k + 1) ?: pageCount) - 1) }
    }

    /** 第 [page] 页在第几章（按 [chapterRanges] 的结果；找不到算第 0 章） */
    fun chapterOf(ranges: List<IntRange>, page: Int): Int =
        ranges.indexOfFirst { page in it }.takeIf { it >= 0 } ?: 0

    /**
     * 这次朗读在本章、全书里的大致位置（按这几页的平均字数估算整章、整本的字数），
     * 听书面板里显示本章 / 全书进度和预计听完时间用。
     */
    fun scope(plan: Plan, ranges: List<IntRange>, pageCount: Int): TtsScope? {
        if (plan.pages.isEmpty() || pageCount <= 0) return null
        val avg = (plan.text.length / plan.pages.size).coerceAtLeast(1)
        val first = plan.pages.first()
        val ch = ranges.getOrNull(chapterOf(ranges, first)) ?: (0 until pageCount)
        val chapterPages = (ch.last - ch.first + 1).coerceAtLeast(1)
        return TtsScope(
            chapterChars = chapterPages * avg,
            startInChapter = (first - ch.first).coerceAtLeast(0) * avg + plan.firstOffset.coerceAtMost(avg),
            charsBeforeChapter = ch.first * avg,
            bookChars = pageCount * avg,
        )
    }
}
