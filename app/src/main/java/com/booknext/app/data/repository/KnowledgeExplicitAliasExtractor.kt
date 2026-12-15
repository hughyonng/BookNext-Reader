package com.booknext.app.data.repository

data class KnowledgeExplicitAliasMatch(
    val canonicalName: String,
    val aliasText: String,
    val cue: String,
    val quote: String,
    val charStart: Int,
    val charEnd: Int,
)

object KnowledgeExplicitAliasExtractor {
    private const val NAME_CHARS = """[\u4e00-\u9fffA-Za-z·]"""
    private val sentence = Regex("""[^。！？!?\n]{4,300}[。！？!?]?""")
    private val verbCues = listOf("自称", "称为", "称作", "名叫", "改称", "改叫", "又名", "又称")
    private val nounCues = listOf("本名", "原名", "学名", "外号", "绰号", "别名", "化名", "别称", "称号")
    private val verbPattern = Regex(
        "(${verbCues.joinToString("|")})\\s*[：:，,]?\\s*[“‘「『\"']?($NAME_CHARS{2,8})",
    )
    private val nounCopulaPattern = Regex(
        "(${nounCues.joinToString("|")})(?:便|就|又|也|可)?\\s*" +
            "(?:叫作|叫做|叫|为|是|称)\\s*[：:，,]?\\s*[“‘「『\"']?($NAME_CHARS{2,8})",
    )
    private val quotedPattern = Regex(
        "(${nounCues.joinToString("|")})\\s*[：:]?\\s*[“‘「『\"']($NAME_CHARS{2,8})",
    )
    private val immediatePattern = Regex(
        "(本名|原名|学名)\\s*($NAME_CHARS{2,6})(?=[，,。！？；;：:、”」』\"'\\s]|$)",
    )
    private val nameOfCoreferencePattern = Regex(
        "($NAME_CHARS{2,12})之(?:名|本名)[^。！？]{0,32}?" +
            "(自称|改称|改叫|又称)\\s*[：:，,]?\\s*[“‘「『\"']?($NAME_CHARS{2,8})",
    )
    private val badAliasParts = listOf(
        "什么", "甚么", "哪", "谁", "怎么", "这个", "那个", "自己", "别人", "的人", "的事", "的话",
        "的", "了", "吗", "呢", "吧", "着", "过", "叫作", "叫做", "称为", "称作", "名叫", "自称",
        "便是", "就是", "不是", "才是", "也是",
    )
    private val badCuePrefix = setOf('一', '本', '这', '那', '每', '某', '几', '多', '数', '特', '类', '分', '其')
    private val badAliasStarts = listOf(
        "做", "叫作", "叫做", "为", "是", "叫", "称", "姓", "复", "一身", "这", "那", "谁", "哪",
        "我", "你", "他", "她", "它", "其", "此", "在", "就", "可", "便", "兼", "精", "通",
    )
    private val badGapParts = listOf(
        "他", "她", "它", "其", "此", "那人", "此人", "有人", "对方", "封号", "祖父", "祖母", "父亲",
        "母亲", "儿子", "女儿", "大弟子", "弟子", "朋友", "老师", "的",
    )
    private val genericPeople = setOf(
        "女童", "少女", "女孩", "男孩", "男子", "女子", "美妇", "妇人", "老人", "老者", "小孩", "孩子",
        "众人", "有人", "那人", "这人", "自己", "男人", "女人", "青年", "少年", "大汉", "汉子", "姑娘",
        "夫人", "小姐", "公子", "先生", "长老", "掌门", "帮主", "师父", "师傅", "徒弟", "朋友", "兄弟",
        "姐妹", "母亲", "父亲", "妻子", "丈夫", "儿子", "女儿", "和尚", "道士", "皇帝", "公主", "王爷",
    )

    private data class PersonOccurrence(
        val name: String,
        val start: Int,
        val end: Int,
    )

    fun extract(
        text: String,
        knownPeople: List<String>,
    ): List<KnowledgeExplicitAliasMatch> {
        if (text.isBlank() || knownPeople.isEmpty()) return emptyList()
        val people = knownPeople
            .map(String::trim)
            .filter { it.length >= 2 && it !in genericPeople && plausiblePersonName(it) }
            .distinct()
            .sortedByDescending(String::length)
        val result = linkedMapOf<String, KnowledgeExplicitAliasMatch>()
        for (sentenceMatch in sentence.findAll(text)) {
            val rawQuote = sentenceMatch.value
            val leading = rawQuote.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
            val trailing = rawQuote.indexOfLast { !it.isWhitespace() }.let { if (it < 0) -1 else it + 1 }
            if (trailing <= leading) continue
            val quote = rawQuote.substring(leading, trailing)
            val quoteStart = sentenceMatch.range.first + leading
            val quoteEnd = sentenceMatch.range.first + trailing
            val peopleOccurrences = findPeople(quote, people)
            val cueMatches = listOf(
                verbPattern to false,
                nounCopulaPattern to false,
                quotedPattern to false,
                immediatePattern to true,
            ).flatMap { (pattern, immediateOnly) ->
                pattern.findAll(quote).map { match ->
                    val cue = match.groupValues[1]
                    val alias = match.groupValues[2]
                    Triple(cue, alias, match)
                }.filter { (cue, alias, match) ->
                    validAlias(alias, isQuoted(quote, match)) &&
                        (match.range.first == 0 || quote[match.range.first - 1] !in badCuePrefix) &&
                        cueCandidates(peopleOccurrences, quote, match, alias).size == 1
                }.map { (cue, alias, match) ->
                    val owner = cueCandidates(peopleOccurrences, quote, match, alias).single()
                    KnowledgeExplicitAliasMatch(
                        canonicalName = owner.name,
                        aliasText = alias,
                        cue = cue,
                        quote = quote,
                        charStart = quoteStart,
                        charEnd = quoteEnd,
                    )
                }
            }
            for (match in cueMatches) {
                val key = "${match.canonicalName}\u0000${match.aliasText}\u0000${match.charStart}"
                result.putIfAbsent(key, match)
            }
            for (match in nameOfCoreferencePattern.findAll(quote)) {
                val prefix = match.groupValues[1]
                val owner = people
                    .filter { prefix.endsWith(it) }
                    .maxByOrNull { it.length }
                    ?: continue
                val cue = match.groupValues[2]
                val alias = match.groupValues[3]
                val aliasRange = match.groups[3]?.range ?: continue
                val quoted = aliasRange.first > 0 && quote[aliasRange.first - 1] in "“‘「『\"'"
                if (!validAlias(alias, quoted) ||
                    owner == alias ||
                    owner in alias ||
                    alias in owner
                ) {
                    continue
                }
                val extracted = KnowledgeExplicitAliasMatch(
                    canonicalName = owner,
                    aliasText = alias,
                    cue = cue,
                    quote = quote,
                    charStart = quoteStart,
                    charEnd = quoteEnd,
                )
                val key = "${extracted.canonicalName}\u0000${extracted.aliasText}\u0000${extracted.charStart}"
                result.putIfAbsent(key, extracted)
            }
        }
        return result.values.sortedWith(
            compareBy<KnowledgeExplicitAliasMatch> { it.charStart }
                .thenBy { it.aliasText },
        )
    }

    private fun findPeople(
        sentenceText: String,
        knownPeople: List<String>,
    ): List<PersonOccurrence> {
        val occupied = mutableListOf<IntRange>()
        val result = mutableListOf<PersonOccurrence>()
        for (name in knownPeople) {
            var from = 0
            while (from <= sentenceText.length - name.length) {
                val index = sentenceText.indexOf(name, from)
                if (index < 0) break
                val range = index until index + name.length
                if (occupied.none { existing -> existing.first <= range.last && existing.last >= range.first }) {
                    occupied += range
                    result += PersonOccurrence(name, index, index + name.length)
                }
                from = index + name.length
            }
        }
        return result.sortedBy { it.start }
    }

    private fun cueCandidates(
        people: List<PersonOccurrence>,
        sentenceText: String,
        match: MatchResult,
        alias: String,
    ): List<PersonOccurrence> {
        val cueStart = match.range.first
        val aliasRange = match.groups[2]?.range ?: return emptyList()
        val owners = people.filter { occurrence ->
            occurrence.end <= cueStart + 1 &&
                occurrence.name != alias &&
                occurrence.name !in alias &&
                alias !in occurrence.name &&
                !(occurrence.start <= aliasRange.last && occurrence.end > aliasRange.first) &&
                (cueStart - occurrence.end).let { gapLength ->
                    gapLength in 0..10 &&
                        sentenceText.substring(occurrence.end.coerceAtMost(cueStart), cueStart)
                            .let { gap -> badGapParts.none { it in gap } }
                }
        }
        return owners.distinctBy { it.name }
    }

    private fun validAlias(alias: String, quoted: Boolean): Boolean {
        if (alias.length !in 2..(if (quoted) 8 else 6)) return false
        if (badAliasStarts.any { alias.startsWith(it) }) return false
        if (badAliasParts.any { it in alias }) return false
        return true
    }

    private fun isQuoted(quote: String, match: MatchResult): Boolean {
        val start = match.groups[2]?.range?.first ?: return false
        return start > 0 && quote[start - 1] in "“‘「『\"'"
    }

    private fun plausiblePersonName(name: String): Boolean =
        name.none { it.isDigit() } &&
            listOf("人", "王", "帝", "后", "妃", "者", "客", "僧").none(name::endsWith)
}
