package com.booknext.app.data.repository

import com.booknext.app.data.local.db.KnowledgeQueryBuilder

/** 只使用 FTS 词项和组合条件，不混入向量或模型。保留原问的词项，连续匹配使用已校验的原文。 */
internal object KnowledgeLexicalPlan {
    private val split = Regex(
        """(?:为什么|为何|怎么样|怎样|怎么|如何|何处|在哪里|哪里|哪些|哪个|哪一|哪位|""" +
            """什么时候|什么|是否|能否|有没有|是谁的|是谁|谁|到底|有何|之间|有什么|""" +
            """分别|各自|以及|后来|之后|然后|关于|提到|书中|原文|这段|哪|[的与和在把被给了，。？！；、\s])""",
    )
    private val quoted = Regex("""[“「《"]([^”」》"\n]{2,80})[”」》"]""")
    private val bookContext = Regex(
        """^\s*在?\s*《[^》]{1,100}》\s*(?:第\s*\d+\s*[章节回]\s*)?(?:中|里|内)?\s*[，,、：:]*\s*""",
    )
    private val aliasCues = listOf(
        "本名", "原名", "学名", "外号", "绰号", "别名", "化名", "别称", "称号",
        "自称", "人称", "又称", "又名", "改称", "改叫", "称作", "称为", "叫作", "叫做", "名叫",
    )
    private val relationCues = listOf(
        "父亲", "母亲", "哥哥", "姐姐", "弟弟", "妹妹", "儿子", "女儿", "妻子", "丈夫",
        "师父", "师傅", "徒弟", "师兄", "师姐", "师妹", "师弟", "舅舅", "叔叔", "伯父",
        "伯母", "祖父", "祖母", "爷爷", "奶奶", "孙子", "孙女", "外孙", "岳父", "岳母",
        "公公", "婆婆", "未婚夫", "未婚妻", "夫妻", "父子", "父女", "母子", "母女", "兄弟",
        "姐妹", "表妹", "表姐", "表哥", "表弟", "堂兄", "堂弟", "堂姐", "堂妹", "侄女",
        "侄子", "外甥", "女婿", "儿媳", "养父", "养母", "养女", "养子", "弟子", "传人",
        "结义兄弟", "结义姐妹", "朋友", "情人", "仇人", "敌人", "夫妇", "两口子",
    )
    private val dialogueTriggers = listOf("谈", "说", "回答", "解释", "告诉", "提醒", "倾诉", "讲")
    private val dialogueCues = listOf(
        "说道", "叫道", "问道", "答道", "笑道", "喝道", "说话", "问话", "回答", "解释",
        "提醒", "告诉", "开口", "倾诉", "表白", "表示", "讲述", "交谈", "商量", "吩咐",
    )
    private val discoveryTriggers = listOf("发现", "看见", "察觉", "明白", "知道", "认出")
    private val discoveryCues = listOf(
        "发现", "发觉", "看见", "看到", "明白", "知道", "察觉", "惊觉", "意识", "找到",
        "认出", "看清", "注意到", "寻思", "注意",
    )
    private val motionTriggers = listOf("去了哪里", "去哪里", "去了", "到哪", "前往", "离开", "回到")
    private val motionCues = listOf(
        "去了", "来到", "到了", "回到", "走进", "走出", "赶到", "前往", "抵达", "离开",
        "奔出", "冲进", "逃到", "跑进", "跑到", "动身", "启程", "出发", "去处", "去向",
    )
    private val conflictTriggers = listOf("冲突", "争执", "吵架", "打斗", "交手")
    private val conflictCues = listOf(
        "冲突", "争执", "争吵", "打斗", "交手", "双掌", "出掌", "一掌", "挥剑", "拔剑",
        "出刀", "动手", "喝道", "大喝", "怒道", "大怒", "拒绝", "反抗", "还击", "击去",
        "击退", "攻去", "袭击", "挡住", "格挡", "厮杀",
    )
    private val changeTriggers = listOf("变化", "经历", "变成", "成为")
    private val changeCues = listOf(
        "变成", "成为", "成了", "不再是", "再也", "从此", "终于", "开始", "竟然", "忽然",
        "突然", "顿时", "立时", "慢慢", "逐渐", "后来", "如今", "现在", "结果",
    )
    private val doingTriggers = listOf("做了什么", "做什么", "干了什么", "干什么")
    private val doingCues = listOf(
        "说道", "叫道", "问道", "答道", "看见", "听见", "听到", "拿起", "拿出", "走向",
        "走到", "走进", "走出", "离开", "回来", "回去", "站起", "坐下", "跪下", "开口",
        "动手", "出手", "答应", "拒绝", "命令", "吩咐", "决定", "告诉", "询问", "回答",
        "解释", "请求", "提出", "要求", "发现", "找到", "打开", "交给", "送给", "救出",
        "动手", "出手", "双掌", "一掌", "奔出", "拉住", "抓住", "推开",
    )
    private val dialogueAdjacency = listOf("道", "说", "问", "答", "笑", "喝")
    private val motionAdjacency = listOf("去", "来", "回", "走", "到", "进", "出", "离")
    private val doingAdjacency = listOf(
        "去", "来", "回", "走", "到", "进", "出", "说", "问", "答", "看", "听",
        "拿", "站", "坐", "跪", "打", "救", "送", "给", "写", "读",
    )
    private val relationProximityCues = listOf(
        "父亲", "母亲", "儿子", "女儿", "妻子", "丈夫", "师父", "师傅", "徒弟",
        "哥哥", "姐姐", "弟弟", "妹妹", "兄弟", "姐妹", "朋友", "情人", "仇人",
        "夫妻", "夫妇",
    )
    private val renameAliasTriggers = listOf(
        "改称", "改名", "改叫", "本名", "原名", "学名", "姓名", "什么名字", "叫什么", "称什么",
        "被人称作", "被人称为", "称作", "称为",
    )
    private val renameChangeCues = listOf("改称", "改名", "改叫", "自称")
    private val nameCues = listOf("本名", "原名", "学名", "姓名", "自称", "名叫", "叫作", "叫做", "称作", "称为")
    private val titleAliasTriggers = listOf("称号", "外号", "绰号", "封号")
    private val titleAliasCues = listOf("称号", "外号", "绰号", "封号", "人称")

    fun match(query: String, includeGroups: Boolean = true): String? {
        val base = KnowledgeQueryBuilder.matchQuery(query) ?: return null
        if (!includeGroups) return base
        val phrases = (quoted.findAll(query).map { it.groupValues[1] } +
            split.splitToSequence(query).filter { it.length in 3..12 })
            .map { KnowledgeQueryBuilder.queryTerms(it) }.filter { it.size in 2..40 }
            .map { tokens -> tokens.distinct().joinToString(" AND ", "(", ")") { "\"$it\"" } }
            .distinct().take(4).toList()
        return (listOf(base) + phrases).joinToString(" OR ")
    }

    fun quotedFragments(query: String): List<String> =
        quoted.findAll(query).map { it.groupValues[1] }.toList()

    fun stripBookContext(query: String): String =
        bookContext.replaceFirst(query, "").trim()

    fun isAliasQuestion(query: String): Boolean = aliasCues.any { it in query }

    fun containsAliasCue(text: String): Boolean = aliasCues.any { it in text }

    fun anchorMatch(
        subjects: List<String>,
        aliasQuestion: Boolean,
        relationQuestion: Boolean,
        requireAllSubjects: Boolean,
    ): String? {
        val subjectPhrases = subjects
            .mapNotNull(KnowledgeQueryBuilder::phraseQuery)
            .distinct()
        if (subjectPhrases.isEmpty()) return null
        val subjectExpression = if (requireAllSubjects || subjectPhrases.size > 1) {
            subjectPhrases.joinToString(" AND ")
        } else {
            subjectPhrases.single()
        }
        val cueExpressions = when {
            relationQuestion -> relationCues.mapNotNull(KnowledgeQueryBuilder::phraseQuery).distinct()
            aliasQuestion -> aliasCues.mapNotNull(KnowledgeQueryBuilder::phraseQuery).distinct()
            else -> emptyList()
        }
        if (cueExpressions.isEmpty()) return subjectExpression
        return "($subjectExpression) AND (${cueExpressions.joinToString(" OR ")})"
    }

    fun actionMatch(subjects: List<String>, text: String): String? {
        if (subjects.isEmpty()) return null
        val subjectPhrases = subjects
            .mapNotNull(KnowledgeQueryBuilder::phraseQuery)
            .distinct()
        if (subjectPhrases.isEmpty()) return null
        val cues = buildList {
            if (dialogueTriggers.any { it in text }) {
                addAll(dialogueCues)
                addAll(subjects.flatMap { subject -> dialogueAdjacency.map { subject + it } })
            }
            if (discoveryTriggers.any { it in text }) addAll(discoveryCues)
            if (motionTriggers.any { it in text }) {
                addAll(motionCues)
                addAll(subjects.flatMap { subject -> motionAdjacency.map { subject + it } })
            }
            if (conflictTriggers.any { it in text }) addAll(conflictCues)
            if (changeTriggers.any { it in text }) addAll(changeCues)
            if (doingTriggers.any { it in text }) {
                addAll(doingCues)
                addAll(subjects.flatMap { subject -> doingAdjacency.map { subject + it } })
            }
        }
            .mapNotNull(KnowledgeQueryBuilder::phraseQuery)
            .distinct()
        if (cues.isEmpty()) return null
        return "(${subjectPhrases.joinToString(" AND ")}) AND (${cues.joinToString(" OR ")})"
    }

    fun relationProximityMatch(subjects: List<String>, maxDistance: Int = 24): String? {
        val phrases = subjects
            .mapNotNull(KnowledgeQueryBuilder::phraseQuery)
            .distinct()
        if (phrases.size < 2) return null
        val distance = maxDistance.coerceAtLeast(1)
        return relationProximityCues
            .mapNotNull(KnowledgeQueryBuilder::phraseQuery)
            .distinct()
            .joinToString(" OR ") { cue ->
                "NEAR(${phrases.joinToString(" ")} $cue, $distance)"
            }
    }

    fun aliasFocusedMatch(subjects: List<String>, text: String): String? {
        val subjectPhrases = subjects
            .mapNotNull(KnowledgeQueryBuilder::phraseQuery)
            .distinct()
        if (subjectPhrases.isEmpty()) return null
        val cues = aliasCuesFor(text)
            .mapNotNull(KnowledgeQueryBuilder::phraseQuery)
            .distinct()
        if (cues.isEmpty()) return null
        return "(${subjectPhrases.joinToString(" AND ")}) AND (${cues.joinToString(" OR ")})"
    }

    fun aliasProximityMatch(
        subjects: List<String>,
        text: String,
        maxDistance: Int = 32,
    ): String? {
        val subject = subjects.mapNotNull(KnowledgeQueryBuilder::phraseQuery).firstOrNull() ?: return null
        val cues = aliasCuesFor(text)
            .mapNotNull(KnowledgeQueryBuilder::phraseQuery)
            .distinct()
        if (cues.isEmpty()) return null
        val distance = maxDistance.coerceAtLeast(1)
        return cues.joinToString(" OR ") { cue -> "NEAR($subject $cue, $distance)" }
    }

    private fun aliasCuesFor(text: String): List<String> = buildList {
        if (listOf("改称", "改名", "改叫").any { it in text }) {
            addAll(renameChangeCues)
        } else if (renameAliasTriggers.any { it in text }) {
            addAll(nameCues)
        }
        if (titleAliasTriggers.any { it in text }) addAll(titleAliasCues)
    }

    fun coreAnchors(query: String): List<String> =
        split.splitToSequence(query)
            .map { it.trim() }
            .filter { it.length >= 2 }
            .flatMap { segment ->
                buildList {
                    if (segment.length == 2) add(segment)
                    addAll(KnowledgeQueryBuilder.queryTerms(segment))
                    if (segment.length in 3..4) add(segment)
                }
            }
            .filterNot { it in setOf("为什么", "为何", "怎样", "怎么", "如何", "什么", "哪些", "哪里") }
            .distinct()
            .take(12)
            .toList()

    fun order(query: String, candidates: List<KnowledgePassageStoredHit>): List<KnowledgePassageStoredHit> {
        val quotes = quoted.findAll(query).map { it.groupValues[1] }.toList()
        val exact = if (quotes.isEmpty()) emptyList() else candidates.filter { hit ->
            quotes.any { it in hit.original }
        }
        val parts = KnowledgeConditions.parts(query)
        val byCondition = KnowledgeConditions.select(parts, candidates, candidates.size) { it.original }
        val ordered = (exact + byCondition).distinctBy { it.passageId }
        val chosen = mutableListOf<KnowledgePassageStoredHit>()
        val duplicates = mutableListOf<KnowledgePassageStoredHit>()
        for (hit in ordered) {
            val repeated = chosen.any { other ->
                hit.stableChapterId == other.stableChapterId &&
                    (hit.original.isNotEmpty() && hit.original == other.original ||
                        minOf(hit.charEnd, other.charEnd) - maxOf(hit.charStart, other.charStart) >
                        minOf(hit.charEnd - hit.charStart, other.charEnd - other.charStart) * 0.8)
            }
            if (repeated) duplicates += hit else chosen += hit
        }
        return chosen + duplicates
    }
}
