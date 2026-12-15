package com.booknext.app.data.repository

enum class KnowledgeFtsMode {
    PURE,
    ALIAS,
}

enum class KnowledgeFtsPlanKind {
    SINGLE,
    COMPOUND,
    SHORT_QUOTE,
    SPOILER,
}

enum class KnowledgeFtsBranchRole {
    PRIMARY,
    CONDITION,
    ANCHOR,
    ACTION,
    PROXIMITY,
    EVENT,
    ALIAS,
}

data class KnowledgeFtsAnchorPlan(
    val subjects: List<String> = emptyList(),
    val aliasQuestion: Boolean = false,
    val requireAllSubjects: Boolean = false,
    val relationQuestion: Boolean = false,
    val enabled: Boolean = false,
)

data class KnowledgeFtsConditionSpec(
    val index: Int,
    val text: String,
    val coreAnchors: List<String>,
    val anchorPlan: KnowledgeFtsAnchorPlan = KnowledgeFtsAnchorPlan(),
)

data class KnowledgeFtsBranchSpec(
    val id: String,
    val role: KnowledgeFtsBranchRole,
    val queryText: String,
    val matchExpression: String,
    val limit: Int,
    val conditionIndex: Int? = null,
    val coreAnchors: List<String> = emptyList(),
    val fixedChapterIndex: Int? = null,
    val allAnchorsRequired: Boolean = false,
)

data class KnowledgeFtsQueryPlan(
    val originalQuery: String,
    val kind: KnowledgeFtsPlanKind,
    val conditions: List<KnowledgeFtsConditionSpec>,
    val branches: List<KnowledgeFtsBranchSpec>,
    val candidateDepth: Int,
    val resultLimit: Int,
    val requireDistinctChapters: Boolean,
    val expanded: Boolean,
    val aliasPlan: KnowledgeAliasQueryPlan? = null,
    val relaxed: Boolean = false,
    val anchorPlan: KnowledgeFtsAnchorPlan = KnowledgeFtsAnchorPlan(),
)

data class KnowledgeFtsRankedResult(
    val hits: List<KnowledgePassageStoredHit>,
    val plan: KnowledgeFtsQueryPlan,
    val diagnostics: KnowledgeFtsRunDiagnostics,
)

/**
 * 纯 FTS 的确定性查询计划。
 *
 * - 每个条件拥有独立分支；
 * - 所有分支的候选预算之和不超过候选深度 32；
 * - 扩展/别名分支只改变查询表达，不引入向量、模型或额外相关性分类器。
 */
object KnowledgeFtsQueryPlanner {
    private val distinctChapterCue = Regex(
        "分别|各自|两处|两章|跨章|前后|先后|后来|先.*后",
    )
    private val chapterCue = Regex("""在?\s*第\s*\d+\s*[章节回](?:中|里|内)?[，,、\s]*""")
    private val chapterNumber = Regex("""第\s*(\d+)\s*[章节回]""")
    private val leadingConnector = Regex(
        """^(?:(?:并且|并|又|且|然后|后来|之后|接着|随后|同时|还|再)\s*)+""",
    )
    private val aliasPossessive = Regex(
        """^(.+?)的(?:本名|原名|学名|外号|绰号|别名|化名|别称|称号).*$""",
    )
    private val relationSeparator = Regex("""[和与跟同及、]""")
    private val questionTail = Regex("""(?:是什么|什么|是何|是|为|算|的)+$""")
    private val readingScopeQuestion = Regex("读到|已读到|当前阅读进度|提前告诉我.*结局")
    private val causalQuestion = Regex("为什么|为何|原因")
    private val predicateCues = listOf(
        "发现", "经历", "发生", "对望", "回答", "解释", "列举", "谈论", "谈", "做了", "做",
        "去了", "去", "喝了", "喝", "送给", "送", "拆掉", "拆", "找到", "找", "看见", "看",
        "听见", "听", "说道", "说", "问", "知道", "决定", "选择", "离开", "回到", "回",
        "前往", "返回", "抵达", "参与", "举行", "成为", "改变", "杀", "救", "拿", "给",
        "买", "卖", "打开", "进入", "写", "读", "想起", "忘记", "得到", "获得",
        "改称", "改叫", "叫作", "叫做", "名叫", "自称", "称呼", "以",
    )
    private val questionCues = listOf(
        "为什么", "为何", "怎样", "怎么", "如何", "哪里", "哪些", "哪个", "什么", "谁",
        "是否", "有没有",
    )
    private val trailingTimeCue = Regex(
        """(?:当时|现在|后来|之前|之后|先后|起初|最终|此时|这时|那时|也|又|还|曾|已|将|被|把|以)+$""",
    )
    private val genericSubjectValues = setOf(
        "什么", "谁", "哪里", "哪些", "哪个", "为什么", "怎么", "如何", "这个", "那个",
        "他", "她", "它", "我", "你", "他们", "她们", "我们", "你们", "自己", "别人",
        "有人", "那人", "这人", "事情", "内容", "原因", "结果",
    )

    fun plan(
        query: String,
        depth: Int,
        resultLimit: Int = 8,
        mode: KnowledgeFtsMode = KnowledgeFtsMode.PURE,
        aliasPlan: KnowledgeAliasQueryPlan? = null,
        chapterNumberIndex: Map<Int, Int> = emptyMap(),
    ): KnowledgeFtsQueryPlan {
        val safeDepth = depth.coerceAtLeast(0)
        val scopedQuery = KnowledgeLexicalPlan.stripBookContext(query)
        val readingScope = readingScopeQuestion.containsMatchIn(query)
        val rawParts = KnowledgeConditions.asks(scopedQuery)
        val conditions = if (rawParts.size in 2..3) rawParts else listOf(scopedQuery)
        val quoted = KnowledgeLexicalPlan.quotedFragments(scopedQuery)
        val kind = when {
            conditions.size > 1 -> KnowledgeFtsPlanKind.COMPOUND
            quoted.isNotEmpty() -> KnowledgeFtsPlanKind.SHORT_QUOTE
            else -> KnowledgeFtsPlanKind.SINGLE
        }
        val normalizedFirst = conditions.firstOrNull()?.let {
            normalizeConditionBranch(text = chapterCue.replace(it, "").trim(), index = 0, inheritedSubject = null)
        }
        val inheritedSubject = normalizedFirst
            ?.let(::extractAnchorPlan)
            ?.subjects
            ?.firstOrNull()
            ?: normalizedFirst?.let(::leadingSubject)
        val conditionBranchTexts = conditions.mapIndexed { index, condition ->
            normalizeConditionBranch(
                text = condition,
                index = index,
                inheritedSubject = inheritedSubject,
            )
        }
        val conditionAnchorPlans = conditionBranchTexts.map(::extractAnchorPlan)
        val conditionSpecs = conditions.mapIndexed { index, text ->
            KnowledgeFtsConditionSpec(
                index = index,
                text = text,
                coreAnchors = KnowledgeLexicalPlan.coreAnchors(conditionBranchTexts[index]),
                anchorPlan = conditionAnchorPlans[index],
            )
        }
        val combinedSubjects = conditionAnchorPlans.flatMap { it.subjects }.distinct().take(3)
        val singleAnchorEnabled = conditionSpecs.size == 1 &&
            !causalQuestion.containsMatchIn(scopedQuery) &&
            combinedSubjects.isNotEmpty()
        val globalAnchorPlan = KnowledgeFtsAnchorPlan(
            subjects = combinedSubjects,
            aliasQuestion = conditionAnchorPlans.any { it.aliasQuestion },
            requireAllSubjects = conditionSpecs.size == 1 &&
                conditionAnchorPlans.firstOrNull()?.requireAllSubjects == true,
            relationQuestion = conditionAnchorPlans.any { it.relationQuestion },
            enabled = conditionSpecs.size > 1 || singleAnchorEnabled,
        )
        val aliasBranches = if (mode == KnowledgeFtsMode.ALIAS) {
            aliasPlan?.branches.orEmpty()
                .take(2)
                .filter { KnowledgeLexicalPlan.match(it.queryText) != null }
        } else {
            emptyList()
        }
        val aliasBudget = minOf(safeDepth / 4, aliasBranches.size * 4)
        val branches = mutableListOf<KnowledgeFtsBranchSpec>()
        val explicitChapterNumbers = chapterNumber.findAll(query)
            .map { it.groupValues[1].toIntOrNull() }
            .filterNotNull()
            .distinct()
            .toList()
        val sharedChapterIndex = explicitChapterNumbers.singleOrNull()?.let(chapterNumberIndex::get)
        val fixedSharedChapter = sharedChapterIndex?.takeIf {
            !distinctChapterCue.containsMatchIn(query) && !readingScope
        }

        fun addBranch(
            id: String,
            role: KnowledgeFtsBranchRole,
            text: String,
            limit: Int,
            conditionIndex: Int? = null,
            includeGroups: Boolean = true,
            fixedChapterIndex: Int? = null,
            matchText: String = text,
            expressionOverride: String? = null,
            coreAnchorsOverride: List<String>? = null,
            allAnchorsRequired: Boolean = false,
        ) {
            if (limit <= 0 || text.isBlank()) return
            val expression = expressionOverride
                ?: KnowledgeLexicalPlan.match(matchText, includeGroups)
                ?: return
            branches += KnowledgeFtsBranchSpec(
                id = id,
                role = role,
                queryText = text,
                matchExpression = expression,
                limit = limit,
                conditionIndex = conditionIndex,
                coreAnchors = coreAnchorsOverride ?: KnowledgeLexicalPlan.coreAnchors(matchText),
                fixedChapterIndex = fixedChapterIndex,
                allAnchorsRequired = allAnchorsRequired,
            )
        }

        fun addAnchorBranch(
            id: String,
            text: String,
            limit: Int,
            conditionIndex: Int,
            fixedChapterIndex: Int?,
            anchorPlan: KnowledgeFtsAnchorPlan,
        ) {
            if (readingScope || kind == KnowledgeFtsPlanKind.SHORT_QUOTE) return
            if (anchorPlan.subjects.isEmpty()) return
            val expression = KnowledgeLexicalPlan.anchorMatch(
                subjects = anchorPlan.subjects,
                aliasQuestion = anchorPlan.aliasQuestion,
                relationQuestion = anchorPlan.relationQuestion,
                requireAllSubjects = anchorPlan.requireAllSubjects,
            ) ?: return
            addBranch(
                id = id,
                role = KnowledgeFtsBranchRole.ANCHOR,
                text = text,
                limit = limit,
                conditionIndex = conditionIndex,
                fixedChapterIndex = fixedChapterIndex,
                expressionOverride = expression,
                coreAnchorsOverride = anchorPlan.subjects,
                allAnchorsRequired = anchorPlan.requireAllSubjects,
            )
        }

        fun addActionBranch(
            id: String,
            text: String,
            limit: Int,
            conditionIndex: Int,
            fixedChapterIndex: Int?,
            anchorPlan: KnowledgeFtsAnchorPlan,
        ) {
            if (readingScope || kind == KnowledgeFtsPlanKind.SHORT_QUOTE) return
            if (anchorPlan.subjects.isEmpty()) return
            val expression = KnowledgeLexicalPlan.actionMatch(anchorPlan.subjects, text) ?: return
            addBranch(
                id = id,
                role = KnowledgeFtsBranchRole.ACTION,
                text = text,
                limit = limit,
                conditionIndex = conditionIndex,
                fixedChapterIndex = fixedChapterIndex,
                expressionOverride = expression,
                coreAnchorsOverride = anchorPlan.subjects,
                allAnchorsRequired = anchorPlan.requireAllSubjects,
            )
        }

        fun addRelationProximityBranch(
            id: String,
            text: String,
            limit: Int,
            conditionIndex: Int,
            fixedChapterIndex: Int?,
            anchorPlan: KnowledgeFtsAnchorPlan,
        ) {
            if (!anchorPlan.relationQuestion || anchorPlan.subjects.size < 2) return
            val expression = KnowledgeLexicalPlan.relationProximityMatch(anchorPlan.subjects) ?: return
            addBranch(
                id = id,
                role = KnowledgeFtsBranchRole.PROXIMITY,
                text = text,
                limit = limit,
                conditionIndex = conditionIndex,
                fixedChapterIndex = fixedChapterIndex,
                expressionOverride = expression,
                coreAnchorsOverride = anchorPlan.subjects,
                allAnchorsRequired = true,
            )
        }

        fun addAliasFocusedBranch(
            id: String,
            text: String,
            limit: Int,
            conditionIndex: Int,
            fixedChapterIndex: Int?,
            anchorPlan: KnowledgeFtsAnchorPlan,
        ) {
            if (!anchorPlan.aliasQuestion || anchorPlan.subjects.isEmpty()) return
            val expression = KnowledgeLexicalPlan.aliasFocusedMatch(
                subjects = anchorPlan.subjects,
                text = text,
            ) ?: return
            addBranch(
                id = id,
                role = KnowledgeFtsBranchRole.ANCHOR,
                text = text,
                limit = limit,
                conditionIndex = conditionIndex,
                fixedChapterIndex = fixedChapterIndex,
                expressionOverride = expression,
                coreAnchorsOverride = anchorPlan.subjects,
                allAnchorsRequired = anchorPlan.requireAllSubjects,
            )
        }

        fun addAliasProximityBranch(
            id: String,
            text: String,
            limit: Int,
            conditionIndex: Int,
            fixedChapterIndex: Int?,
            anchorPlan: KnowledgeFtsAnchorPlan,
        ) {
            if (!anchorPlan.aliasQuestion || anchorPlan.subjects.isEmpty()) return
            val expression = KnowledgeLexicalPlan.aliasProximityMatch(
                subjects = anchorPlan.subjects,
                text = text,
            ) ?: return
            addBranch(
                id = id,
                role = KnowledgeFtsBranchRole.PROXIMITY,
                text = text,
                limit = limit,
                conditionIndex = conditionIndex,
                fixedChapterIndex = fixedChapterIndex,
                expressionOverride = expression,
                coreAnchorsOverride = anchorPlan.subjects,
                allAnchorsRequired = anchorPlan.requireAllSubjects,
            )
        }

        if (conditionSpecs.size > 1 && safeDepth > 0) {
            val conditionBudget = minOf(safeDepth - aliasBudget, 24).coerceAtLeast(0)
            val perCondition = (conditionBudget / conditionSpecs.size).coerceAtLeast(1)
            conditionSpecs.forEachIndexed { index, condition ->
                val conditionFixedChapter = chapterNumber.find(condition.text)
                    ?.groupValues
                    ?.get(1)
                    ?.toIntOrNull()
                    ?.let(chapterNumberIndex::get)
                    ?: sharedChapterIndex?.takeIf {
                        !readingScope && (!distinctChapterCue.containsMatchIn(query) || index == 0)
                    }
                addBranch(
                    id = "condition-${condition.index}",
                    role = KnowledgeFtsBranchRole.CONDITION,
                    text = conditionBranchTexts[index],
                    limit = perCondition,
                    conditionIndex = condition.index,
                    fixedChapterIndex = conditionFixedChapter,
                )
                addAnchorBranch(
                    id = "anchor-${condition.index}",
                    text = conditionBranchTexts[index],
                    limit = minOf(safeDepth, 24),
                    conditionIndex = condition.index,
                    fixedChapterIndex = conditionFixedChapter,
                    anchorPlan = conditionAnchorPlans[index],
                )
                addActionBranch(
                    id = "action-${condition.index}",
                    text = conditionBranchTexts[index],
                    limit = minOf(safeDepth, 24),
                    conditionIndex = condition.index,
                    fixedChapterIndex = conditionFixedChapter,
                    anchorPlan = conditionAnchorPlans[index],
                )
                addRelationProximityBranch(
                    id = "anchor-proximity-${condition.index}",
                    text = conditionBranchTexts[index],
                    limit = minOf(safeDepth, 24),
                    conditionIndex = condition.index,
                    fixedChapterIndex = conditionFixedChapter,
                    anchorPlan = conditionAnchorPlans[index],
                )
                addAliasFocusedBranch(
                    id = "anchor-alias-${condition.index}",
                    text = conditionBranchTexts[index],
                    limit = minOf(safeDepth, 24),
                    conditionIndex = condition.index,
                    fixedChapterIndex = conditionFixedChapter,
                    anchorPlan = conditionAnchorPlans[index],
                )
                addAliasProximityBranch(
                    id = "anchor-alias-near-${condition.index}",
                    text = conditionBranchTexts[index],
                    limit = minOf(safeDepth, 24),
                    conditionIndex = condition.index,
                    fixedChapterIndex = conditionFixedChapter,
                    anchorPlan = conditionAnchorPlans[index],
                )
            }
            val used = perCondition * conditionSpecs.size + aliasBudget
            addBranch(
                id = "primary",
                role = KnowledgeFtsBranchRole.PRIMARY,
                text = query,
                matchText = scopedQuery,
                limit = (safeDepth - used).coerceAtLeast(0),
                includeGroups = false,
                fixedChapterIndex = fixedSharedChapter,
            )
        } else if (safeDepth > aliasBudget) {
            addBranch(
                id = "primary",
                role = KnowledgeFtsBranchRole.PRIMARY,
                text = query,
                matchText = scopedQuery,
                limit = safeDepth - aliasBudget,
                fixedChapterIndex = fixedSharedChapter,
            )
            if (conditionAnchorPlans.isNotEmpty()) {
                if (globalAnchorPlan.enabled) {
                    addAnchorBranch(
                        id = "anchor-0",
                        text = scopedQuery,
                        limit = safeDepth - aliasBudget,
                        conditionIndex = 0,
                        fixedChapterIndex = fixedSharedChapter,
                        anchorPlan = conditionAnchorPlans.first(),
                    )
                    addRelationProximityBranch(
                        id = "anchor-proximity-0",
                        text = scopedQuery,
                        limit = safeDepth - aliasBudget,
                        conditionIndex = 0,
                        fixedChapterIndex = fixedSharedChapter,
                        anchorPlan = conditionAnchorPlans.first(),
                    )
                    addAliasFocusedBranch(
                        id = "anchor-alias-0",
                        text = scopedQuery,
                        limit = safeDepth - aliasBudget,
                        conditionIndex = 0,
                        fixedChapterIndex = fixedSharedChapter,
                        anchorPlan = conditionAnchorPlans.first(),
                    )
                    addAliasProximityBranch(
                        id = "anchor-alias-near-0",
                        text = scopedQuery,
                        limit = safeDepth - aliasBudget,
                        conditionIndex = 0,
                        fixedChapterIndex = fixedSharedChapter,
                        anchorPlan = conditionAnchorPlans.first(),
                    )
                }
            }
        }

        if (aliasBranches.isNotEmpty() && aliasBudget > 0) {
            val perAlias = (aliasBudget / aliasBranches.size).coerceAtLeast(1)
            aliasBranches.forEachIndexed { index, alias ->
                addBranch(
                    id = "alias-$index",
                    role = KnowledgeFtsBranchRole.ALIAS,
                    text = alias.queryText,
                    limit = perAlias,
                )
            }
        }

        return KnowledgeFtsQueryPlan(
            originalQuery = query,
            kind = kind,
            conditions = conditionSpecs,
            branches = branches,
            candidateDepth = safeDepth,
            resultLimit = resultLimit.coerceAtLeast(1),
            requireDistinctChapters = conditionSpecs.size > 1 && distinctChapterCue.containsMatchIn(query),
            expanded = branches.any { it.role == KnowledgeFtsBranchRole.ALIAS },
            aliasPlan = aliasPlan,
            anchorPlan = globalAnchorPlan,
        )
    }

    private fun normalizeConditionBranch(
        text: String,
        index: Int,
        inheritedSubject: String?,
    ): String {
        val withoutChapter = chapterCue.replace(text, "").trim()
        val connector = leadingConnector.find(withoutChapter)
        val stripped = if (connector == null) {
            withoutChapter
        } else {
            withoutChapter.removeRange(connector.range).trim()
        }
        val startsWithConnector = connector != null
        val lacksSubject = leadingSubject(stripped) == null
        return if (index > 0 && inheritedSubject != null &&
            (startsWithConnector || lacksSubject) &&
            !stripped.contains(inheritedSubject)
        ) {
            "$inheritedSubject $stripped".trim()
        } else {
            stripped
        }
    }

    private fun leadingSubject(text: String): String? {
        if (text.isBlank()) return null
        val cueIndexes = (predicateCues.asSequence() + questionCues.asSequence())
            .map { text.indexOf(it) }
            .filter { it >= 0 }
        val firstCue = cueIndexes.minOrNull() ?: return null
        if (firstCue == 0) return null
        val prefix = text.substring(0, firstCue)
            .replace(trailingTimeCue, "")
            .trim()
            .trimEnd('，', ',', '、', '：', ':')
        return prefix.takeIf { it.length in 1..16 && it.none { char -> char.isDigit() } }
    }

    private fun extractAnchorPlan(text: String): KnowledgeFtsAnchorPlan {
        val cleaned = leadingConnector
            .replaceFirst(chapterCue.replace(text, "").trim(), "")
            .trim()
        if (cleaned.isBlank()) return KnowledgeFtsAnchorPlan()
        val aliasQuestion = KnowledgeLexicalPlan.isAliasQuestion(cleaned)
        val relationQuestion = cleaned.contains("关系") &&
            relationSeparator.containsMatchIn(cleaned)
        val rawSubjects = when {
            relationQuestion -> relationSubjects(cleaned)
            aliasQuestion -> aliasSubjects(cleaned)
            else -> leadingSubject(cleaned)?.let(::listOf).orEmpty()
        }
        val subjects = rawSubjects
            .flatMap(::splitSubjects)
            .map(::cleanSubject)
            .filter(::validSubject)
            .distinct()
            .take(3)
        return KnowledgeFtsAnchorPlan(
            subjects = subjects,
            aliasQuestion = aliasQuestion,
            requireAllSubjects = subjects.size > 1,
            relationQuestion = relationQuestion,
            enabled = aliasQuestion || relationQuestion,
        )
    }

    private fun relationSubjects(text: String): List<String> {
        val beforeRelation = text.substringBefore("关系", missingDelimiterValue = "").trim()
        if (beforeRelation.isEmpty()) return emptyList()
        val prefix = questionTail.replace(beforeRelation, "").trim()
        return if (prefix.isEmpty()) emptyList() else listOf(prefix)
    }

    private fun aliasSubjects(text: String): List<String> {
        aliasPossessive.find(text)?.groupValues?.get(1)?.let { return listOf(it) }
        return leadingSubject(text)?.let(::listOf).orEmpty()
    }

    private fun splitSubjects(text: String): List<String> {
        val parts = text.split(relationSeparator)
            .map(String::trim)
            .filter { it.length >= 2 }
        return if (parts.size > 1) parts else listOf(text)
    }

    private fun cleanSubject(text: String): String {
        var value = text.trim()
            .trimEnd('的', '了', '着', '过', '，', ',', '：', ':', '、')
            .replace(trailingTimeCue, "")
            .trim()
        for (prefix in listOf("这", "那", "其", "该")) {
            if (value.startsWith(prefix) && value.removePrefix(prefix).length >= 2) {
                value = value.removePrefix(prefix)
            }
        }
        return value.trim()
    }

    private fun validSubject(subject: String): Boolean {
        if (subject.length !in 2..16) return false
        if (subject in genericSubjectValues) return false
        if (subject.any { it.isDigit() }) return false
        if (listOf("什么", "谁", "哪", "怎么", "为什么", "如何").any { it in subject }) return false
        return true
    }
}
