package com.booknext.app.ai

import com.booknext.app.data.local.db.ChapterCharacterEntity

/**
 * B4：把 B2 逐章抽取出来的人物记录（一人一章一行）合并成跨章节的人物视图，纯函数、可单元测试。
 *
 * 计划书 17.12.3 B4 原文："人物关系表不再让模型一步到位画表，模型只管逐章抽取，排序/合并/画表全部是
 * 程序逻辑"——这个对象就是那部分程序逻辑。分两段：
 * - [mergeWithinChapter]：存库前调用，把模型在同一章里对同一个人写的多条备注合并成一条（原始抽取结果，
 *   同一章同一个名字可能被模型写了两遍）。
 * - [merge]：查询时调用，按名字精确分组统计跨章节的出场次数、首末出场、备注时间线，并标注"可能是同一人"
 *   （只标注、不强行合并——强行合并错了会把两个不同角色的事迹拼到一起，比"没合并"更糟，这是 17.2 原文
 *   "拿不准标待确认"的落地）。
 *
 * 已知限制：目前只做①精确名字匹配（去首尾空白）、②去掉常见称谓后的核心名字比对、③核心名字之间的
 * 「截断式别名」比对——短名字是长名字的前缀或后缀，长度都 >= 2 字（本轮新增，常见于翻译小说的全名/简称，
 * 比如"唐戴斯"是"埃德蒙·唐戴斯"的后缀）。这是启发式判断，有一定误报风险（比如两个不同角色恰好共享
 * 前缀），所以仍然只标注、不强行合并。更复杂的别名规则（代称、绰号、非前缀/后缀式的姓名缩写映射，例如
 * 中间插入式的关系）留给以后——A0 真机测试暴露的根本问题是模型给的名字写法本身不稳定，这不是程序侧
 * 比对逻辑能完全纠正的，需要更好的提示词或模型，不在本批目标内。
 */
object CharacterMerger {

    /** 跨章节合并后的一个人物视图 */
    data class MergedCharacter(
        val name: String,
        /** 出现过的章节数（去重），不是台词/提及次数——给 B9"按出场次数排序"用 */
        val appearances: Int,
        val firstChapter: Int,
        val lastChapter: Int,
        /** 按章节顺序排列的备注时间线，供以后展示"身份变化"用；没有备注的章节不计入 */
        val notes: List<IndexedNote>,
        /** 和这个名字核心部分相同、或存在截断式别名关系、但出场次数更多的另一个名字——
         * "可能是同一人，待确认"，不强行合并时才非空 */
        val possibleAliasOf: String? = null,
    )

    data class IndexedNote(val chapterIndex: Int, val note: String)

    /** 常见称谓/后缀，用来判断两个写法是否只是称谓不同（核心名字相同） */
    private val HONORIFIC_SUFFIX = listOf(
        "道友", "师兄", "师姐", "师弟", "师妹", "师父", "师叔", "师伯", "先生", "夫人", "小姐", "公子",
        "大人", "大夫", "伯爵", "伯爵夫人", "姑娘", "兄", "姐", "哥", "叔", "伯", "爷",
    )

    private fun coreName(name: String): String {
        var n = name.trim()
        for (suf in HONORIFIC_SUFFIX) {
            if (n.length > suf.length && n.endsWith(suf)) { n = n.removeSuffix(suf).trim(); break }
        }
        return n
    }

    /**
     * 核心名字之间是否存在"截断式别名"关系（本轮新增）：较短的一个是较长的一个的前缀或后缀。
     * 两个核心名字都要求长度 >= 2（单字太容易在不相关的名字之间误报，和 [SpoilerGuard] 的做法一致），
     * 且较短一个必须严格短于较长一个（长度相等时不算，交给精确匹配处理）。
     */
    private fun isTruncatedAliasPair(coreA: String, coreB: String): Boolean {
        val (short, long) = if (coreA.length <= coreB.length) coreA to coreB else coreB to coreA
        if (short.length < 2 || short.length >= long.length) return false
        return long.endsWith(short) || long.startsWith(short)
    }

    /**
     * 同一章内按名字（去首尾空白）精确去重：同一个名字出现多条就合并备注（用"；"连接去重后的内容），
     * 空名字的行丢弃；结果顺序按第一次出现的顺序，不重新排序。
     */
    fun mergeWithinChapter(characters: List<ExtractPrompts.NamedNote>): List<ExtractPrompts.NamedNote> {
        val order = LinkedHashMap<String, MutableList<String>>()
        for (c in characters) {
            val name = c.name.trim()
            if (name.isEmpty()) continue
            val notes = order.getOrPut(name) { mutableListOf() }
            val note = c.note.trim()
            if (note.isNotEmpty() && note !in notes) notes.add(note)
        }
        return order.map { (name, notes) -> ExtractPrompts.NamedNote(name, notes.joinToString("；")) }
    }

    /**
     * 跨章节合并：按精确名字分组，统计出场章数、首末出场、备注时间线；再看核心名字（去掉常见称谓后）
     * 是否相同、或是否存在截断式别名关系（见 [isTruncatedAliasPair]），命中其中任一种关系且原名字
     * 不同的，给出场次数较少的那个标 [MergedCharacter.possibleAliasOf]（指向同组里出场次数更多的那个），
     * 出场次数一样多时不标注（无法判断谁是"主名"，避免乱指）。
     * 结果按出场章数从多到少排序（供 B9"优先展示反复出场的人物"直接用）。
     */
    fun merge(rows: List<ChapterCharacterEntity>): List<MergedCharacter> {
        val byName = rows.groupBy { it.name.trim() }.filterKeys { it.isNotEmpty() }
        val merged = byName.map { (name, group) ->
            val chapters = group.map { it.chapterIndex }.distinct().sorted()
            val notes = group.sortedBy { it.chapterIndex }
                .mapNotNull { row -> row.note.trim().takeIf { it.isNotEmpty() }?.let { IndexedNote(row.chapterIndex, it) } }
            MergedCharacter(
                name = name,
                appearances = chapters.size,
                firstChapter = chapters.first(),
                lastChapter = chapters.last(),
                notes = notes,
            )
        }

        val flagged = merged.map { m ->
            val core = coreName(m.name)
            val related = merged.filter { other ->
                other.name != m.name && run {
                    val otherCore = coreName(other.name)
                    core == otherCore || isTruncatedAliasPair(core, otherCore)
                }
            }
            val target = related.filter { it.appearances > m.appearances }.maxByOrNull { it.appearances }
            if (target != null) m.copy(possibleAliasOf = target.name) else m
        }
        return flagged.sortedByDescending { it.appearances }
    }

    /** 跨章节合并后的一个简单实体（地点等）——没有备注/别名逻辑，只有名字和首次/出场次数 */
    data class MergedName(val name: String, val firstChapter: Int, val appearances: Int)

    /**
     * B8 新增：给地点等「没有身份变化、不需要称谓剥离」的简单实体用的合并——按精确名字分组，
     * 取最早出现的章节号和出现过的章节数（去重）。[entries] 是 (章节号, 名字) 对的列表，
     * 空名字的行会被跳过。结果按首次出场章节从早到晚排序。
     */
    fun mergeNames(entries: List<Pair<Int, String>>): List<MergedName> {
        val byName = entries.filter { it.second.isNotBlank() }.groupBy { it.second.trim() }
        return byName.map { (name, group) ->
            val chapters = group.map { it.first }.distinct()
            MergedName(name, chapters.min(), chapters.size)
        }.sortedBy { it.firstChapter }
    }
}
