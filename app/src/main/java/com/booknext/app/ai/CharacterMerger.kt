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
 * 2026-12-05 A7 复核修复重写（别名判定三级规则，复核意见五定稿）：
 * - 一级（[AliasKind.CONFIRMED]）：note 里出现"又名/原名/曾用名/人称/被称为/即/以下简称"等明确身份短语，
 *   短语后紧跟另一个已知人物的名字；或者 note 本身以另一个已知人物的名字开头，紧跟逗号/冒号/顿号等
 *   身份说明分隔符（真实案例"厉飞雨"的 note 正是"厉师兄，抽髓丸患者及护法弟子"这种格式）。
 *   之前"note 只要包含另一个名字的字符就算"的宽松判断会把"张铁……提到韩立……"这种纯叙事里出现名字的
 *   情况也误判成别名关系，这里改成只认上面两种结构化格式，收紧判定。
 * - 二级（[AliasKind.PROBABLE]）：含两类启发式——
 *   ①核心名字（去掉常见称谓后）相同，或存在"截断式别名"关系（短名字是长名字的前缀/后缀，长度都 >=2）；
 *   ②单字姓氏+多条件联合校验：核心名字只剩一个字时，要同时满足"首字和另一人物核心名字第一个字相同、
 *   两人首次出场章节相差 2~5 章、notes 里至少两个独立信息点重合、这本书没有第二个同样满足条件的候选"
 *   才标注——任何单一条件都不够，故意从严，避免单字姓氏在不相关人物间乱标。
 *   二级只在没被一级命中时才生效；二级之间①优先于②。
 * - 三级：纯称谓、没有姓氏的记录（比如只存过"师兄"）——本轮不处理，不强行往上套规则。
 *
 * 已知限制：目前只覆盖上述规则覆盖到的格式；更复杂的别名写法（代称、绰号、非前缀/后缀式的姓名缩写，
 * 比如中间插入式的关系）留给以后——A0 真机测试暴露的根本问题是模型给的名字写法本身不稳定，这不是程序侧
 * 比对逻辑能完全纠正的，需要更好的提示词或模型，不在本批目标内。
 */
object CharacterMerger {

    enum class AliasKind { CONFIRMED, PROBABLE }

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
        /** 2026-12-05 复核修复新增：区分一级（note里有明确身份短语/格式，可信度高）和二级（启发式，
         * 可信度一般）——界面展示上两者应该分开标注，不要混成一句"可能是同一人"笼统带过 */
        val aliasKind: AliasKind? = null,
        /** 命中的具体证据文字，供界面显示"为什么这样判断"；一级是命中的那句 note 原文，
         * 二级暂不填（启发式判断没有单一一句可以直接引用） */
        val aliasEvidence: String? = null,
    )

    data class IndexedNote(val chapterIndex: Int, val note: String)

    /** 常见称谓/后缀，用来判断两个写法是否只是称谓不同（核心名字相同） */
    private val HONORIFIC_SUFFIX = listOf(
        "道友", "师兄", "师姐", "师弟", "师妹", "师父", "师叔", "师伯", "先生", "夫人", "小姐", "公子",
        "大人", "大夫", "伯爵", "伯爵夫人", "姑娘", "兄", "姐", "哥", "叔", "伯", "爷",
    )

    /** note 里用来表示"明确身份说明"的短语——短语后面紧跟的名字才算一级证据，不是随便提一下 */
    private val IDENTITY_PHRASES = listOf("又名", "原名", "曾用名", "人称", "被称为", "即", "以下简称")

    /** note 本身以另一个名字开头时，后面紧跟这些标点才算"身份说明"格式，不是巧合撞上前几个字 */
    private val IDENTITY_FOLLOW_PUNCT = setOf('，', ',', '：', ':', '、')

    /** 单字姓氏多条件规则：两人首次出场章节差距要落在这个区间（不能太远，也不能同一章——
     * 同一章一起出现的单字姓氏人物更可能确实是两个人，比如一起行动的师兄弟） */
    private const val TIER2_MIN_GAP = 2
    private const val TIER2_MAX_GAP = 5

    /** 单字姓氏多条件规则：notes 独立信息点重合至少要达到这个数量 */
    private const val TIER2_MIN_SHARED_SIGNALS = 2

    private fun coreName(name: String): String {
        var n = name.trim()
        for (suf in HONORIFIC_SUFFIX) {
            if (n.length > suf.length && n.endsWith(suf)) { n = n.removeSuffix(suf).trim(); break }
        }
        return n
    }

    /**
     * 核心名字之间是否存在"截断式别名"关系（本轮沿用上一轮的规则）：较短的一个是较长的一个的前缀或后缀。
     * 两个核心名字都要求长度 >= 2（单字太容易在不相关的名字之间误报，和 [SpoilerGuard] 的做法一致），
     * 且较短一个必须严格短于较长一个（长度相等时交给精确匹配处理）。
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
     * 一级规则：在 [notes] 里找"这个人物其实就是另一个已知人物"的明确证据。[otherNames] 应该已经排除了
     * 这个人物自己的名字。命中就返回 (目标名字, 命中的那句note原文)；没命中返回 null。
     */
    private fun explicitAliasTarget(notes: List<IndexedNote>, otherNames: Set<String>): Pair<String, String>? {
        for (indexed in notes) {
            val note = indexed.note
            if (note.isBlank()) continue
            for (phrase in IDENTITY_PHRASES) {
                val idx = note.indexOf(phrase)
                if (idx < 0) continue
                val after = note.substring(idx + phrase.length).trimStart(':', '：', ' ')
                otherNames.firstOrNull { after.startsWith(it) }?.let { return it to note }
            }
            otherNames.firstOrNull { other ->
                note.startsWith(other) && note.length > other.length && note[other.length] in IDENTITY_FOLLOW_PUNCT
            }?.let { return it to note }
        }
        return null
    }

    /** 把一段文字粗略切成"词"：中文按两字一组，字母数字按连续片段——不是真正的分词，只是给
     * [sharedNoteSignals] 一个可测试、不完全黑箱的"独立信息点"近似计数 */
    private fun extractWords(text: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN -> {
                    if (i + 1 < text.length && Character.UnicodeScript.of(text[i + 1].code) == Character.UnicodeScript.HAN) {
                        out.add(text.substring(i, i + 2))
                    }
                    i++
                }
                c.isLetterOrDigit() -> {
                    val start = i
                    while (i < text.length && text[i].isLetterOrDigit()) i++
                    out.add(text.substring(start, i).lowercase())
                }
                else -> i++
            }
        }
        return out
    }

    /** 两份备注时间线里共同出现的"词"数量，近似"独立信息点重合"程度 */
    private fun sharedNoteSignals(a: List<IndexedNote>, b: List<IndexedNote>): Int {
        val wordsA = a.flatMap { extractWords(it.note) }.toSet()
        val wordsB = b.flatMap { extractWords(it.note) }.toSet()
        return wordsA.intersect(wordsB).size
    }

    /**
     * 二级规则第②类：单字姓氏 + 多条件联合校验。[target] 的核心名字必须正好是一个字（比如"厉师兄"去掉
     * "师兄"后剩"厉"）才会触发这条规则；核心名字 >= 2 字的交给 [isTruncatedAliasPair] 那条老规则处理。
     * 四个条件（首字匹配、章节相邻、信息点重合、本书内候选唯一）必须同时满足，任何单一条件都不够。
     * "首字匹配"只看候选核心名字的第一个字，不要求候选核心也是单字——候选核心即使和 [target] 的单字
     * 核心完全相同（比如"厉师兄"和"厉师叔"都剥成"厉"），也算首字匹配，仍然要过后面的章节/信息点/
     * 唯一性校验，不是"核心不同才查"；
     * 候选不唯一（0个或超过1个同样满足条件）时也不标注，避免在歧义情况下乱指。
     */
    private fun singleCharSurnameAlias(target: MergedCharacter, all: List<MergedCharacter>): MergedCharacter? {
        val coreTarget = coreName(target.name)
        if (coreTarget.length != 1) return null
        val candidates = all.filter { other ->
            other.name != target.name && run {
                val otherCore = coreName(other.name)
                otherCore.isNotEmpty() && otherCore.first() == coreTarget.first() &&
                    kotlin.math.abs(other.firstChapter - target.firstChapter) in TIER2_MIN_GAP..TIER2_MAX_GAP &&
                    sharedNoteSignals(target.notes, other.notes) >= TIER2_MIN_SHARED_SIGNALS
            }
        }
        return candidates.singleOrNull()
    }

    /**
     * 跨章节合并：按精确名字分组，统计出场章数、首末出场、备注时间线；再按三级规则判断是否要标注
     * "可能是同一人"（见类注释）。结果按出场章数从多到少排序（供 B9"优先展示反复出场的人物"直接用）。
     */
    fun merge(rows: List<ChapterCharacterEntity>): List<MergedCharacter> {
        val byName = rows.groupBy { it.name.trim() }.filterKeys { it.isNotEmpty() }
        val base = byName.map { (name, group) ->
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
        val allNames = base.map { it.name }.toSet()

        // 一级：note 里的明确身份短语/格式
        val afterTier1 = base.map { m ->
            explicitAliasTarget(m.notes, allNames - m.name)?.let { (target, evidence) ->
                m.copy(possibleAliasOf = target, aliasKind = AliasKind.CONFIRMED, aliasEvidence = evidence)
            } ?: m
        }

        // 二级①：核心名字相同/截断式别名（老规则，沿用"出场更多的那个当目标"的方向判断）
        val afterTruncated = afterTier1.map { m ->
            if (m.possibleAliasOf != null) return@map m
            val core = coreName(m.name)
            // 核心名字只剩单字时，这条老规则（含"核心完全相同"的宽松等值判断）整体不适用——
            // 单字核心一律交给下面更严格的 singleCharSurnameAlias 多条件规则判断，避免"厉师兄"
            // 和"厉师叔"这种恰好都剥成同一个单字"厉"的不同人物，被这条等值判断直接乱标
            if (core.length == 1) return@map m
            val related = afterTier1.filter { other ->
                other.name != m.name && run {
                    val otherCore = coreName(other.name)
                    core == otherCore || isTruncatedAliasPair(core, otherCore)
                }
            }
            val target = related.filter { it.appearances > m.appearances }.maxByOrNull { it.appearances }
            if (target != null) m.copy(possibleAliasOf = target.name, aliasKind = AliasKind.PROBABLE) else m
        }

        // 二级②：单字姓氏多条件联合校验
        val afterSingleChar = afterTruncated.map { m ->
            if (m.possibleAliasOf != null) return@map m
            singleCharSurnameAlias(m, afterTruncated)?.let { target ->
                m.copy(possibleAliasOf = target.name, aliasKind = AliasKind.PROBABLE)
            } ?: m
        }

        return afterSingleChar.sortedByDescending { it.appearances }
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
