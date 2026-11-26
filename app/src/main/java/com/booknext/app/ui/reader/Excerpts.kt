package com.booknext.app.ui.reader

import com.booknext.app.ai.MiniJson

/**
 * 书摘相关的纯函数（可单元测试）：出处格式、复制时带出处的文字、PDF 笔记按页码分组。
 * 金句卡片和「复制笔记」用同一种出处写法：——《书名》作者 · 章节
 */
object Excerpts {
    /** 出处：——《书名》作者 · 章节（没有作者 / 章节就省略；章节和书名一样时不重复） */
    fun source(title: String, author: String, chapter: String): String {
        val t = title.trim()
        val a = author.trim()
        val c = chapter.trim()
        val sb = StringBuilder("——")
        if (t.isNotEmpty()) sb.append("《").append(t).append("》")
        if (a.isNotEmpty()) sb.append(a)
        if (c.isNotEmpty() && c != t) sb.append(if (t.isNotEmpty() || a.isNotEmpty()) " · " else "").append(c)
        return if (sb.length == 2) "" else sb.toString()
    }

    /**
     * 复制笔记的文字：原文 +（想法）+ 出处。
     * 例：「人生而自由，却无往不在枷锁之中。」
     *     想法：……
     *     ——《社会契约论》卢梭 · 第一卷
     */
    fun copyText(text: String, note: String, title: String, author: String, chapter: String, page: Int? = null): String {
        val body = text.trim()
        val sb = StringBuilder()
        if (body.isNotEmpty()) sb.append("「").append(body).append("」")
        val n = note.trim()
        if (n.isNotEmpty()) { if (sb.isNotEmpty()) sb.append('\n'); sb.append("想法：").append(n) }
        val chapterPart = when {
            page != null && page > 0 && chapter.isNotBlank() -> "${chapter.trim()} · 第 $page 页"
            page != null && page > 0 -> "第 $page 页"
            else -> chapter
        }
        val src = source(title, author, chapterPart)
        if (src.isNotEmpty()) { if (sb.isNotEmpty()) sb.append('\n'); sb.append(src) }
        return sb.toString()
    }

    /** 存划线时额外写进位置信息里的键（Readium 读位置时会忽略不认识的键） */
    const val KEY_CHAPTER = "bnChapter"
    const val KEY_PAGE = "bnPage"

    /**
     * 给 EPUB 的位置信息（Readium Locator JSON）补上章节名和 PDF 原版页码，复制出处、按页分组时用。
     * 不是 JSON（TXT 的 txt_line_…）或解析失败时原样返回。
     */
    fun tagLocator(locatorJson: String, chapter: String, page: Int?): String {
        if (!locatorJson.trimStart().startsWith("{")) return locatorJson
        val m = MiniJson.obj(MiniJson.parseOrNull(locatorJson)) ?: return locatorJson
        val out = LinkedHashMap<String, Any?>(m)
        if (chapter.isNotBlank()) out[KEY_CHAPTER] = chapter.trim()
        if (page != null && page > 0) out[KEY_PAGE] = page.toLong()
        return runCatching { MiniJson.write(out) }.getOrDefault(locatorJson)
    }

    /** 位置信息里的章节名：先看我们补的 bnChapter，再看 Readium 自带的 title */
    fun chapterOf(locatorJson: String): String {
        val m = MiniJson.obj(MiniJson.parseOrNull(locatorJson)) ?: return ""
        return (MiniJson.str(m[KEY_CHAPTER]) ?: MiniJson.str(m["title"]) ?: "").trim()
    }

    /**
     * PDF 笔记在原版里的页码（从 1 开始）：
     * ① 存划线时补的 bnPage；② 电子书里段落的编号「#b页码_序号」（Readium 的 cssSelector）；
     * ③ 都没有时按所在文件 chN.xhtml 换成这一节的起始页（[sectionStarts] 是每节在原版的起始页，从 0 开始）。
     * 认不出时返回 null。
     */
    fun pageOf(locatorJson: String, sectionStarts: List<Int> = emptyList()): Int? {
        val m = MiniJson.obj(MiniJson.parseOrNull(locatorJson)) ?: return null
        (m[KEY_PAGE] as? Number)?.toInt()?.takeIf { it > 0 }?.let { return it }
        Regex("""#b(\d+)_\d+""").find(locatorJson)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        val href = MiniJson.str(m["href"]) ?: return null
        // 原版 PDF 里存的位置（AI 读书「存入笔记」）：href 是 pdf:页码
        Regex("""^pdf:(\d+)$""").find(href)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        val idx = Regex("""ch(\d+)\.xhtml""").find(href)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return sectionStarts.getOrNull(idx - 1)?.let { it + 1 }
    }

    /** 一组笔记：某一页（page 为 null 表示认不出页码的） */
    data class PageGroup<T>(val page: Int?, val items: List<T>)

    /** 按页码分组，页码从小到大，认不出页码的放最后；同一页里保持原来的顺序 */
    fun <T> groupByPage(items: List<T>, pageOf: (T) -> Int?): List<PageGroup<T>> {
        val groups = LinkedHashMap<Int?, MutableList<T>>()
        for (it in items) groups.getOrPut(pageOf(it)) { mutableListOf() }.add(it)
        return groups.entries
            .sortedWith(compareBy<Map.Entry<Int?, MutableList<T>>> { it.key == null }.thenBy { it.key ?: 0 })
            .map { PageGroup(it.key, it.value) }
    }
}
