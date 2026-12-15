package com.booknext.app.ai

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.ln

/** 书里的一章（EPUB 的一个阅读顺序文件） */
data class BookChapter(
    val index: Int,
    val title: String,
    val text: String,
    /** Readium 里这一章的 href（存笔记、跳转用）；TXT 等没有时为空 */
    val href: String = "",
)

/** 检索用的一小段原文 */
data class Passage(
    /** 全书里的顺序号（从 0 开始） */
    val id: Int,
    val chapter: Int,
    val title: String,
    /** 在这一章文字里的起始位置 */
    val start: Int,
    val text: String,
    val chapterLength: Int,
    val stableChapterId: String = "",
    val chapterHash: String = "",
    val sourceId: String = "",
) {
    /** 在本章里的位置 0～1 */
    val progression: Double get() = if (chapterLength <= 0) 0.0 else (start.toDouble() / chapterLength).coerceIn(0.0, 1.0)
}

/** 读到哪里：第几章 + 章内位置 0～1 */
data class ReadPos(val chapter: Int, val progression: Double)

/**
 * 把形如"一千九百九十九""一百十六""十五"这样的中文数字（限 0~9999，只用十/百/千组合，不含万/亿——
 * 章节号基本不会超过这个范围）解析成整数；已经是纯阿拉伯数字直接转换；解析失败（不是合法写法）返回 null。
 *
 * 2026-12-05 第三轮复核修复新增：章节标题反查真实下标（[BookCorpus.findChapterIndexByNumber]）要用到
 * ——很多书（含本轮三本测试书）的章节标题用的是中文数字（"第一千九百九十九章"），不是阿拉伯数字，
 * 用户问"第1999章"时要能对上。
 */
object ChineseNumeral {
    private val DIGITS = mapOf('零' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9)
    private val UNITS = mapOf('十' to 10, '百' to 100, '千' to 1000)

    fun parse(text: String): Int? {
        val t = text.trim()
        if (t.isEmpty()) return null
        if (t.all { it in '0'..'9' }) return t.toIntOrNull()
        // "十"开头省略"一"的写法：十五 -> 一十五
        val normalized = if (t[0] == '十') "一$t" else t
        var total = 0
        var current = 0
        for (c in normalized) {
            val d = DIGITS[c]
            if (d != null) { current = d; continue }
            val unit = UNITS[c] ?: return null
            total += (if (current == 0) 1 else current) * unit
            current = 0
        }
        total += current
        return total.takeIf { it in 0..9999 }
    }
}

/**
 * 「问这本书」和章节工具用的纯函数（可单元测试）：
 * 切段、判断是否已读（防剧透）、本地关键词检索（中文按两个字一组、外文按单词，BM25 打分）、按预算均匀取样。
 */
object BookCorpus {
    const val PASSAGE_SIZE = 360

    private val SENTENCE_END = "。！？!?；;…\n"

    /**
     * B1 新增：统一的「这一行是不是章节标题」判断，来源是原来 [com.booknext.app.util.TxtToEpubConverter]
     * 里单独写的那套正则（覆盖「第X章/节/卷/回/篇/集/部」中文数字和阿拉伯数字、Chapter N、CHAPTER N、
     * Part N、单独的「卷X」、序章/终章/尾声/楔子/番外）；之前 [com.booknext.app.ui.reader.txt.TxtReaderScreen]
     * 的目录面板另外写了一套更糙的规则（只覆盖「第」「Chapter」开头、纯数字编号、中文数字编号），
     * 两套规则不一致，识别结果可能对不上。现在统一只留这一套，两处都改调这个函数。
     */
    private val CHAPTER_TITLE_REGEX = Regex(
        """^[\s　]*""" +
            """(第\s*[〇一二三四五六七八九十百千万零0-9０-９]+\s*[章节卷回篇集部]""" +
            """|Chapter\s+\d+""" +
            """|CHAPTER\s+\d+""" +
            """|Part\s+\d+""" +
            """|卷\s*[〇一二三四五六七八九十百千万零0-9]+""" +
            """|序章|终章|尾声|楔子|番外.*""" +
            """).*$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE),
    )

    /** [line] 去掉首尾空白后是否像一行章节标题；外层自己再按长度等场景需要加别的过滤 */
    fun isChapterTitleLine(line: String): Boolean = CHAPTER_TITLE_REGEX.matches(line.trim())

    /** 解析章节标题里"第N章/回/节"的数字部分（阿拉伯数字或中文数字都认），没有这种模式返回 null */
    private val CHAPTER_NUMBER_REGEX = Regex("""第\s*([0-9〇一二三四五六七八九十百千两]+)\s*[章回节]""")

    fun parseChapterTitleNumber(title: String): Int? {
        val raw = CHAPTER_NUMBER_REGEX.find(title)?.groupValues?.get(1) ?: return null
        return ChineseNumeral.parse(raw)
    }

    /**
     * 2026-12-05 第三轮复核修复新增：按"第N章"这个逻辑编号反查书里真正对应的下标（0-based）——
     * EPUB 的阅读顺序下标（Readium spine 顺序）常常因为前面插了扉页/目录/版权页/卷标题，和逻辑
     * 章节号不是简单的"下标=N-1"关系（实测《基督山伯爵》"第一章"在下标4、"第一百十七章"在下标126，
     * 偏移量还是全书递增的，不是固定值）。优先精确匹配章节标题里解析出的编号，找不到（比如这本书的
     * 标题根本没带数字、或者是 TXT 小说按行数切块）才让调用方退回"数字减一"的旧算法兜底。
     */
    fun findChapterIndexByNumber(chapters: List<BookChapter>, number: Int): Int? =
        ChapterNumbering.resolve(chapters).index(number)

    private val ENTITIES = mapOf(
        "&nbsp;" to " ", "&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&apos;" to "'",
        "&mdash;" to "—", "&ndash;" to "–", "&hellip;" to "…", "&ldquo;" to "“", "&rdquo;" to "”", "&lsquo;" to "‘", "&rsquo;" to "’",
    )

    /** 去掉 HTML 标签后剩下的实体（&nbsp; &#8220; 等）还原成字符，合并空白 */
    fun cleanText(raw: String): String {
        return decodeEntities(raw).replace(Regex("\\s+"), " ").trim()
    }

    /**
     * 知识库正文专用：保留自然段分隔，只合并段内水平空白。
     *
     * 阅读器原来使用的 [cleanText] 会把换行全部压成空格，导致章节结构消失；
     * 知识 passage 分块因此无法识别自然段。这里保留单个换行作为原子段边界，
     * 连续空行最多保留一个，避免把整章当成一个超长段落。
     */
    fun cleanTextPreservingParagraphs(raw: String): String {
        var t = decodeEntities(raw)
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        t = t.replace(Regex("[\\t\\u000B\\f\\u00A0 ]+"), " ")
        t = t.replace(Regex(" *\\n *"), "\n")
        t = t.replace(Regex("\\n{3,}"), "\n\n")
        return t.trim()
    }

    private fun decodeEntities(raw: String): String {
        var t = raw
        for ((k, v) in ENTITIES) t = t.replace(k, v)
        t = Regex("&#(x?[0-9a-fA-F]+);").replace(t) { m ->
            val s = m.groupValues[1]
            val code = if (s.startsWith("x") || s.startsWith("X")) s.substring(1).toIntOrNull(16) else s.toIntOrNull()
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else ""
        }
        return t
    }

    /** 把每一章切成约 [size] 字的小段，尽量在句末断开 */
    fun split(chapters: List<BookChapter>, size: Int = PASSAGE_SIZE): List<Passage> {
        require(size >= 40) { "段落太短" }
        val out = ArrayList<Passage>()
        for (ch in chapters) {
            val text = ch.text
            if (text.isBlank()) continue
            var start = 0
            while (start < text.length) {
                var end = (start + size).coerceAtMost(text.length)
                if (end < text.length) {
                    // 往后最多再找半段，找到句末就在那里断
                    val limit = (end + size / 2).coerceAtMost(text.length)
                    var i = end
                    while (i < limit && text[i] !in SENTENCE_END) i++
                    end = if (i < limit) i + 1 else end
                }
                val piece = text.substring(start, end).trim()
                if (piece.isNotEmpty()) out.add(Passage(out.size, ch.index, ch.title, text.indexOf(piece, start), piece, text.length))
                start = end
            }
        }
        return out
    }

    /** 这一段是否已经读过（读到的位置之前，或者在前面的章里） */
    fun isRead(p: Passage, pos: ReadPos): Boolean =
        visiblePart(p, pos)?.text == p.text

    fun visiblePart(p: Passage, pos: ReadPos): Passage? {
        if (p.chapter < pos.chapter) return p
        if (p.chapter > pos.chapter || !pos.progression.isFinite()) return null
        val end = (p.chapterLength * pos.progression.coerceIn(0.0, 1.0)).toInt()
        var size = (end - p.start).coerceAtMost(p.text.length)
        if (size <= 0) return null
        if (size == p.text.length) return p
        if (p.text[size - 1].isHighSurrogate()) size--
        return p.copy(text = p.text.take(size)).takeIf { it.text.isNotBlank() }
    }

    fun readOnly(passages: List<Passage>, pos: ReadPos?): List<Passage> =
        if (pos == null) passages else passages.mapNotNull { visiblePart(it, pos) }

    /**
     * 关键词检索什么都没搜到时用的兜底：读到的位置附近、最近读过的 [k] 段（按原文顺序）。
     * 「到目前为止讲了什么？」「这一段什么意思」这类笼统问题里没有书里的词，BM25 一条也搜不出来，
     * 以前会把「没有检索到相关段落」交给 AI，回答也就没有出处（run 56 第 109 项）。
     * 未限制进度时取开头 [k] 段，进度为零时返回空。
     */
    fun nearPosition(passages: List<Passage>, pos: ReadPos?, k: Int = 6): List<Passage> {
        if (passages.isEmpty() || k <= 0) return emptyList()
        if (pos == null) return passages.take(k)
        return readOnly(passages, pos).takeLast(k)
    }

    private val STOP = setOf(
        "the", "and", "for", "are", "was", "were", "this", "that", "with", "from", "have", "has", "had", "you", "his", "her",
        "she", "him", "they", "them", "what", "who", "how", "why", "when", "which", "not", "but", "its", "into", "about",
    )
    private val CN_STOP = setOf("什么", "怎么", "为什么", "哪里", "哪些", "是不", "不是", "一个", "这个", "那个", "我们", "他们", "你们", "以及", "这本", "本书", "书里", "里面")

    private fun isCjk(c: Char): Boolean {
        val b = Character.UnicodeBlock.of(c)
        return b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS || b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            b == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
    }

    /** 分词：中文连续汉字按两个字一组（只有一个字的就单字），外文按单词（去掉常见虚词），数字保留 */
    fun tokens(text: String): List<String> {
        val out = ArrayList<String>()
        val t = text.lowercase()
        var i = 0
        while (i < t.length) {
            val c = t[i]
            when {
                isCjk(c) -> {
                    var j = i
                    while (j < t.length && isCjk(t[j])) j++
                    val run = t.substring(i, j)
                    if (run.length == 1) out.add(run)
                    else for (k in 0 until run.length - 1) {
                        val g = run.substring(k, k + 2)
                        if (g !in CN_STOP) out.add(g)
                    }
                    i = j
                }
                c.isLetterOrDigit() -> {
                    var j = i
                    while (j < t.length && (t[j].isLetterOrDigit() || t[j] == '\'') && !isCjk(t[j])) j++
                    val w = t.substring(i, j).trim('\'')
                    if ((w.length >= 2 || w.all { it.isDigit() }) && w !in STOP) out.add(w)
                    i = j
                }
                else -> i++
            }
        }
        return out
    }

    /**
     * 本地检索（BM25）：返回和问题最相关的 [k] 段，按相关度从高到低；一个词都没对上的不返回。
     */
    fun search(query: String, passages: List<Passage>, k: Int = 6): List<Passage> {
        val q = tokens(query).distinct()
        if (q.isEmpty() || passages.isEmpty() || k <= 0) return emptyList()
        val docs = passages.map { tokens(it.text) }
        val n = docs.size
        val avg = docs.sumOf { it.size }.toDouble() / n.coerceAtLeast(1)
        val df = HashMap<String, Int>()
        for (d in docs) for (w in d.toSet()) if (w in q) df[w] = (df[w] ?: 0) + 1
        val k1 = 1.2
        val b = 0.75
        val scored = docs.mapIndexed { i, d ->
            if (d.isEmpty()) return@mapIndexed i to 0.0
            val tf = HashMap<String, Int>()
            for (w in d) if (w in q) tf[w] = (tf[w] ?: 0) + 1
            var s = 0.0
            for ((w, f) in tf) {
                val idf = ln(1.0 + (n - (df[w] ?: 0) + 0.5) / ((df[w] ?: 0) + 0.5))
                s += idf * (f * (k1 + 1)) / (f + k1 * (1 - b + b * d.size / avg))
            }
            i to s
        }
        return scored.filter { it.second > 0.0 }
            .sortedWith(compareByDescending<Pair<Int, Double>> { it.second }.thenBy { it.first })
            .take(k).map { passages[it.first] }
    }

    /**
     * 在预算 [budget] 字以内，从 [passages] 里均匀地取一些段（保持原来的顺序）。
     * 用于「前情提要」「人物关系」这类要通读前文、但不能全部发出去的场合。
     */
    fun sampleEvenly(passages: List<Passage>, budget: Int): List<Passage> {
        if (passages.isEmpty() || budget <= 0) return emptyList()
        val total = passages.sumOf { it.text.length }
        if (total <= budget) return passages
        val avgLen = (total.toDouble() / passages.size).coerceAtLeast(1.0)
        val want = (budget / avgLen).toInt().coerceIn(1, passages.size)
        val step = passages.size.toDouble() / want
        val picked = LinkedHashSet<Int>()
        for (i in 0 until want) picked.add((i * step).toInt().coerceAtMost(passages.size - 1))
        val out = ArrayList<Passage>()
        var used = 0
        for (i in picked.sorted()) {
            val p = passages[i]
            if (used + p.text.length > budget && out.isNotEmpty()) break
            out.add(p); used += p.text.length
        }
        return out
    }

    /**
     * 前情提要的取材：最近读的部分多取（预算的 45% 给读到的位置之前最近的几段），更早的部分均匀取样。
     */
    fun recapMaterial(readPassages: List<Passage>, budget: Int): List<Passage> {
        if (readPassages.isEmpty() || budget <= 0) return emptyList()
        val recentBudget = (budget * 0.45).toInt()
        val recent = ArrayList<Passage>()
        var used = 0
        for (p in readPassages.asReversed()) {
            if (used + p.text.length > recentBudget && recent.isNotEmpty()) break
            recent.add(0, p); used += p.text.length
        }
        val earlier = readPassages.subList(0, readPassages.size - recent.size)
        return sampleEvenly(earlier, budget - used) + recent
    }

    /** 一章里已读的文字（防剧透时只到读到的位置；不防剧透就整章），超过 [max] 字时均匀取样 */
    fun chapterMaterial(passages: List<Passage>, chapter: Int, pos: ReadPos?, max: Int): List<Passage> {
        val inChapter = passages.filter { it.chapter == chapter }
        val usable = readOnly(inChapter, pos)
        return sampleEvenly(usable, max)
    }

    /** 2026-12-05 第三轮复核修复新增：非正文板块标题关键词——目录、版权页、封面说明、译后记、附录等，
     * 就近回退时应该跳过，不能把这类板块当成"结局"或"开头"正文（基督山伯爵"结局有何不同"这题答案
     * 唯一引用来源是"译后记"，就是这个问题的真实案例）。 */
    private val NON_CONTENT_TITLE_KEYWORDS = listOf("目录", "版权", "封面", "出版说明", "译后记", "后记", "附录", "扉页", "献词", "前言", "编者按", "译者序")

    /** 一段材料是否"内容稀薄"——完全为空，或字数太少不足以支撑任何实质性回答证据，或落在非正文板块上。 */
    const val THIN_CONTENT_CHAR_THRESHOLD = 300

    fun isThinOrNonContent(passages: List<Passage>, chapterTitle: String): Boolean {
        if (NON_CONTENT_TITLE_KEYWORDS.any { chapterTitle.contains(it) }) return true
        val totalChars = passages.sumOf { it.text.length }
        return totalChars < THIN_CONTENT_CHAR_THRESHOLD
    }

    /** [chapterMaterialWithFallback] 回退时尝试的方向：优先往下标减小（更靠前）、减小方向、还是两边都试 */
    enum class RetreatDirection { DECREASING_ONLY, INCREASING_ONLY, DECREASING_THEN_INCREASING }

    /** 回退最多这么多章，找不到就明确告诉用户，不退回全书无约束检索（避免大段连续空洞章节、或章节
     * 划分异常的书把回退拖得没有意义）。 */
    const val RETREAT_RADIUS = 5

    /**
     * 2026-12-05 第三轮复核修复新增：位置型定位（"开头/结尾/第N章"）的材料获取——目标章节内容稀薄
     * （空、太短、或是目录/版权/译后记这类非正文板块）时，按 [direction] 指定的方向就近回退最多
     * [RETREAT_RADIUS] 章，找到第一个有实质内容的章节；[guardLimit] 非空时是防剧透场景下不能越过的
     * 已读边界（0-based 最后一章下标），回退时超过这个边界就停止，不会把还没读到的内容当成"就近找到
     * 的结果"泄露出去。返回 null 表示 [RETREAT_RADIUS] 章内都没找到可用内容，调用方应该明确告知用户
     * "定位附近没有足够正文"，不要退回全书无约束关键词搜索（那样答案会跑到不相关的章节去）。
     */
    fun chapterMaterialWithFallback(
        passages: List<Passage>,
        chapters: List<BookChapter>,
        targetChapter: Int,
        direction: RetreatDirection,
        guardLimit: Int?,
        max: Int,
    ): List<Passage>? {
        fun titleOf(idx: Int) = chapters.firstOrNull { it.index == idx }?.title.orEmpty()
        fun tryChapter(idx: Int): List<Passage>? {
            if (idx < 0) return null
            if (guardLimit != null && idx > guardLimit) return null
            if (chapters.none { it.index == idx }) return null
            val material = chapterMaterial(passages, idx, null, max)
            return material.takeIf { !isThinOrNonContent(it, titleOf(idx)) }
        }
        tryChapter(targetChapter)?.let { return it }
        for (step in 1..RETREAT_RADIUS) {
            when (direction) {
                RetreatDirection.DECREASING_ONLY -> tryChapter(targetChapter - step)?.let { return it }
                RetreatDirection.INCREASING_ONLY -> tryChapter(targetChapter + step)?.let { return it }
                RetreatDirection.DECREASING_THEN_INCREASING -> {
                    tryChapter(targetChapter - step)?.let { return it }
                    tryChapter(targetChapter + step)?.let { return it }
                }
            }
        }
        return null
    }

    // ── TXT：没有分章文件，按每 [TXT_BLOCK] 行切成一块当作「一章」，章名取这一块开头所在的目录标题 ──
    const val TXT_BLOCK = 120

    fun txtChapters(lines: List<String>, toc: List<Pair<Int, String>>, block: Int = TXT_BLOCK): List<BookChapter> {
        require(block > 0) { "block 必须大于 0" }
        val out = ArrayList<BookChapter>()
        val sortedToc = toc.sortedBy { it.first }
        var i = 0
        while (i < lines.size) {
            val end = (i + block).coerceAtMost(lines.size)
            val title = sortedToc.lastOrNull { it.first <= i }?.second?.trim()?.takeIf { it.isNotEmpty() } ?: "开头"
            val text = lines.subList(i, end).map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
            out.add(BookChapter(out.size, title, text))
            i = end
        }
        return out
    }

    /** TXT 第 [line] 行（从 0 开始）对应的阅读位置 */
    fun txtPos(line: Int, block: Int = TXT_BLOCK): ReadPos {
        val l = line.coerceAtLeast(0)
        return ReadPos(l / block, (l % block).toDouble() / block)
    }

    /** 阅读位置换回 TXT 的行号（不超过 [total] - 1） */
    fun txtLine(chapter: Int, progression: Double, total: Int, block: Int = TXT_BLOCK): Int {
        if (total <= 0) return 0
        val l = chapter.coerceAtLeast(0) * block + Math.round(progression.coerceIn(0.0, 1.0) * block).toInt()
        return l.coerceIn(0, total - 1)
    }
}

/**
 * 当前打开的书的全文和阅读位置（由 EPUB 阅读页在后台建好索引后放进来），以及「跳到原文」的请求。
 * 只保存在内存里；换一本书或离开阅读页就清掉。
 */
object AiCorpus {
    data class Snapshot(
        val bookKey: String,
        val chapters: List<BookChapter>,
        val pos: ReadPos = ReadPos(0, 0.0),
        /** 切好的小段（建快照时切一次；只改阅读位置时 copy() 会沿用，不重新切） */
        val passages: List<Passage> = BookCorpus.split(chapters),
    ) {
        fun chapterTitle(index: Int): String = chapters.firstOrNull { it.index == index }?.title.orEmpty()
        fun href(index: Int): String = chapters.firstOrNull { it.index == index }?.href.orEmpty()
    }

    /** 跳到原文某处：第几章、章内位置、用来高亮的一小段文字 */
    data class Jump(val chapter: Int, val progression: Double, val snippet: String)

    private val _state = MutableStateFlow<Snapshot?>(null)
    val state: StateFlow<Snapshot?> = _state

    private val _jumps = MutableSharedFlow<Jump>(extraBufferCapacity = 4)
    val jumps: SharedFlow<Jump> = _jumps

    private var titles: Map<Int, String> = emptyMap()
    private var lastPos: ReadPos = ReadPos(0, 0.0)

    @Synchronized
    fun publish(bookKey: String, chapters: List<BookChapter>) {
        val named = chapters.map { c -> c.copy(text = BookCorpus.cleanText(c.text), title = titles[c.index] ?: c.title.ifBlank { "第 ${c.index + 1} 节" }) }
        _state.value = Snapshot(bookKey, named, lastPos)
    }

    /** 目录读出来以后补上章节名（目录项的 index 是阅读顺序里的序号） */
    @Synchronized
    fun setTitles(map: Map<Int, String>) {
        titles = map
        val s = _state.value ?: return
        val named = s.chapters.map { c -> c.copy(title = map[c.index]?.takeIf { it.isNotBlank() } ?: c.title) }
        _state.value = Snapshot(s.bookKey, named, s.pos)
    }

    @Synchronized
    fun position(chapter: Int, progression: Double) {
        lastPos = ReadPos(chapter.coerceAtLeast(0), progression.coerceIn(0.0, 1.0))
        _state.value?.let { _state.value = it.copy(pos = lastPos) }
    }

    @Synchronized
    fun clear(bookKey: String? = null) {
        if (bookKey == null || _state.value?.bookKey == bookKey) {
            _state.value = null
            titles = emptyMap()
            lastPos = ReadPos(0, 0.0)
        }
    }

    fun requestJump(j: Jump) { _jumps.tryEmit(j) }
}
