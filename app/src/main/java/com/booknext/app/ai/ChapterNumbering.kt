package com.booknext.app.ai

/**
 * 从一本书的实际目录标题中确定唯一主导的章节编号方案。
 *
 * 同一本 EPUB 可能同时混有“第 3 节”页码、目录残留和正文“第十一章”。这里按覆盖章节数
 * 选择主导方案，避免单个异常标题抢占 “第 3 章”等自然语言查询。
 */
object ChapterNumbering {
    enum class Scheme(val unit: String, val priority: Int) {
        CHAPTER("章", 3),
        SECTION("节", 2),
        BARE("章", 1),
    }

    data class Result(
        val scheme: Scheme?,
        val indexByNumber: Map<Int, Int>,
        val numberByIndex: Map<Int, Int>,
    ) {
        fun index(number: Int): Int? = indexByNumber[number]

        fun number(chapterIndex: Int): Int? = numberByIndex[chapterIndex]
    }

    private val LINKED = Regex(
        """^\s*第\s*([0-9０-９〇零一二三四五六七八九十百千万两]+)\s*([章回节])""",
    )
    private val BARE = Regex(
        """^\s*([〇零一二三四五六七八九十百千万两]+)[\s　、.．:：-]+""",
    )

    fun resolve(chapters: List<BookChapter>): Result {
        val maps = Scheme.entries.associateWith { linkedMapOf<Int, Int>() }
        for (chapter in chapters.sortedBy { it.index }) {
            val title = chapter.title.trim()
            val linked = LINKED.find(title)
            val scheme: Scheme
            val number: Int?
            if (linked != null) {
                scheme = if (linked.groupValues[2] == "节") Scheme.SECTION else Scheme.CHAPTER
                number = parseNumber(linked.groupValues[1])
            } else {
                val bare = BARE.find(title) ?: continue
                scheme = Scheme.BARE
                number = parseNumber(bare.groupValues[1])
            }
            if (number != null && number in 1..2000) {
                maps.getValue(scheme).putIfAbsent(number, chapter.index)
            }
        }
        val selected = maps.entries.maxWithOrNull(
            compareBy<Map.Entry<Scheme, MutableMap<Int, Int>>> { it.value.size }
                .thenBy { it.key.priority },
        )?.takeIf { it.value.isNotEmpty() }
        val indexByNumber = selected?.value.orEmpty().toMap()
        val numberByIndex = indexByNumber.entries.associate { (number, index) -> index to number }
        return Result(selected?.key, indexByNumber, numberByIndex)
    }

    private fun parseNumber(raw: String): Int? {
        val normalized = raw.map { char ->
            if (char in '０'..'９') '0' + (char - '０') else char
        }.joinToString("")
        return ChineseNumeral.parse(normalized)
    }
}
