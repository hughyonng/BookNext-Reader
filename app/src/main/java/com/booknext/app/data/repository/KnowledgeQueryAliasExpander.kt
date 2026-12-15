package com.booknext.app.data.repository

import com.booknext.app.ai.KnowledgeNamePolicy

enum class KnowledgeAliasRejectionReason {
    NO_ENTITY_MATCH,
    NO_ELIGIBLE_ALIAS,
    OWNER_CONFLICT,
    PENDING_LINK,
    NOT_VISIBLE,
    CONFIDENCE_LOW,
    EVIDENCE_INVALID,
    NO_QUERY_CHANGE,
}

data class KnowledgeAliasRejection(
    val aliasText: String,
    val entityId: String?,
    val reason: KnowledgeAliasRejectionReason,
)

data class KnowledgeAliasBranch(
    val queryText: String,
    val replacementName: String,
    val matchedName: String,
    val entityId: String,
)

data class KnowledgeAliasQueryPlan(
    val original: String,
    val branches: List<KnowledgeAliasBranch> = emptyList(),
    val matchedEntityIds: Set<String> = emptySet(),
    val acceptedAliases: List<String> = emptyList(),
    val rejections: List<KnowledgeAliasRejection> = emptyList(),
) {
    val expanded: Boolean
        get() = branches.isNotEmpty()

    val rejectionCounts: Map<KnowledgeAliasRejectionReason, Int>
        get() = rejections.groupingBy { it.reason }.eachCount()
}

data class ExpandedKnowledgeQuery(
    val original: String,
    val text: String,
    val matchedEntityIds: Set<String>,
    val plan: KnowledgeAliasQueryPlan? = null,
) {
    val expanded: Boolean
        get() = matchedEntityIds.isNotEmpty() && text != original
}

/**
 * 只对 query 中能高置信匹配到的实体做有限别名扩展。
 *
 * 不把所有实体别名拼成宽泛 OR；最多扩展 3 个实体，避免短称谓和泛称造成召回污染。
 */
object KnowledgeQueryAliasExpander {
    private const val MAX_ENTITIES = 3
    private const val MAX_BRANCHES = 2

    fun expand(snapshot: KnowledgeSnapshot, query: String): ExpandedKnowledgeQuery {
        val plan = plan(snapshot, query)
        val additions = plan.branches
            .map { it.replacementName }
            .distinct()
            .filterNot { query.contains(it, ignoreCase = true) }
        val text = if (additions.isEmpty()) query else (listOf(query) + additions).joinToString(" ")
        return ExpandedKnowledgeQuery(query, text, plan.matchedEntityIds, plan)
    }

    /**
     * 生成可审计的别名计划。
     *
     * 只把所有者唯一、当前可见且有可回查证据的 HIGH/MANUAL 别名转换为替换分支；
     * 拒绝项按原因保留，避免 `expanded=false` 无法区分数据问题和查询未命中。
     */
    fun plan(snapshot: KnowledgeSnapshot, query: String): KnowledgeAliasQueryPlan {
        val evidence = snapshot.evidence.associateBy { it.evidenceId }
        val owners = mutableMapOf<String, MutableSet<String>>()
        fun register(name: String, id: String) {
            owners.getOrPut(com.booknext.app.ai.ChapterIdentityPlanner.normalizeForIdentity(name)) { linkedSetOf() }.add(id)
        }
        snapshot.entities.forEach { register(it.canonicalName, it.entityId) }
        snapshot.aliases.forEach { register(it.aliasText, it.entityId) }
        val entities = snapshot.entities.associateBy { it.entityId }
        val pending = snapshot.suspectedLinks.mapTo(hashSetOf()) { it.normalizedAlias }
        val names = linkedMapOf<String, MutableSet<String>>()
        val rejections = mutableListOf<KnowledgeAliasRejection>()
        fun reject(alias: String, entityId: String?, reason: KnowledgeAliasRejectionReason) {
            rejections += KnowledgeAliasRejection(alias.trim(), entityId, reason)
        }
        fun add(id: String, name: String, manual: Boolean, sourceAlias: String) {
            val key = com.booknext.app.ai.ChapterIdentityPlanner.normalizeForIdentity(name)
            if (key.length < 2 || !KnowledgeNamePolicy.usableAlias(name)) {
                reject(sourceAlias, id, KnowledgeAliasRejectionReason.NO_ELIGIBLE_ALIAS)
                return
            }
            if (owners[key]?.size != 1) {
                reject(sourceAlias, id, KnowledgeAliasRejectionReason.OWNER_CONFLICT)
                return
            }
            val ownCanonical = entities[id]?.canonicalName
                ?.let(com.booknext.app.ai.ChapterIdentityPlanner::normalizeForIdentity) == key
            if (!manual && key in pending && !ownCanonical) {
                reject(sourceAlias, id, KnowledgeAliasRejectionReason.PENDING_LINK)
                return
            }
            names.getOrPut(id) { linkedSetOf() }.add(name.trim())
        }
        val visible = if (snapshot.scope.guardEnabled) snapshot.scope.maxVisibleChapterIndex else Int.MAX_VALUE
        for (alias in snapshot.aliases) {
            val person = entities[alias.entityId] ?: continue
            if (!query.contains(alias.aliasText, ignoreCase = true) &&
                !query.contains(person.canonicalName, ignoreCase = true)
            ) {
                continue
            }
            if (alias.firstSeenChapterIndex > visible || alias.bookId != snapshot.scope.bookId) {
                reject(alias.aliasText, alias.entityId, KnowledgeAliasRejectionReason.NOT_VISIBLE)
                continue
            }
            val manual = alias.confidence == "MANUAL"
            val ev = evidence[alias.evidenceId]
            if (!manual && alias.confidence != "HIGH") {
                reject(alias.aliasText, alias.entityId, KnowledgeAliasRejectionReason.CONFIDENCE_LOW)
                continue
            }
            if ((!manual || snapshot.scope.guardEnabled) && (ev == null || ev.bookId != alias.bookId ||
                    ev.chapterIndex > visible || ev.charStart < 0 || ev.charEnd - ev.charStart != ev.quoteText.length.toLong() ||
                    alias.aliasText !in ev.quoteText || person.canonicalName !in ev.quoteText)) {
                val reason = if (ev != null && ev.chapterIndex > visible) {
                    KnowledgeAliasRejectionReason.NOT_VISIBLE
                } else {
                    KnowledgeAliasRejectionReason.EVIDENCE_INVALID
                }
                reject(alias.aliasText, alias.entityId, reason)
                continue
            }
            add(alias.entityId, alias.aliasText, manual, alias.aliasText)
            add(alias.entityId, person.canonicalName, manual, alias.aliasText)
        }
        val matches = names.mapNotNull { (id, options) ->
            val length = options.filter { query.contains(it, ignoreCase = true) }.maxOfOrNull { it.length }
            if (length == null || options.size < 2) null else id to length
        }.sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first }).take(MAX_ENTITIES)

        val branches = mutableListOf<KnowledgeAliasBranch>()
        val accepted = mutableListOf<String>()
        if (matches.isEmpty()) {
            val rawMatch = snapshot.entities.any { entity ->
                query.contains(entity.canonicalName, ignoreCase = true)
            } || snapshot.aliases.any { alias ->
                alias.firstSeenChapterIndex <= visible && query.contains(alias.aliasText, ignoreCase = true)
            }
            reject(
                "",
                null,
                if (rawMatch) KnowledgeAliasRejectionReason.NO_ELIGIBLE_ALIAS
                else KnowledgeAliasRejectionReason.NO_ENTITY_MATCH,
            )
        }
        for ((entityId, _) in matches) {
            val options = names.getValue(entityId).sortedWith(compareByDescending<String> { it.length }.thenBy { it })
            val matchedName = options.firstOrNull { query.contains(it, ignoreCase = true) } ?: continue
            val replacements = options.filterNot { it.equals(matchedName, ignoreCase = true) }
                .filterNot { query.contains(it, ignoreCase = true) }
            if (replacements.isEmpty()) {
                reject(matchedName, entityId, KnowledgeAliasRejectionReason.NO_QUERY_CHANGE)
                continue
            }
            for (replacement in replacements) {
                if (branches.size >= MAX_BRANCHES) break
                val replaced = Regex(Regex.escape(matchedName), RegexOption.IGNORE_CASE)
                    .replaceFirst(query, replacement)
                if (replaced == query) {
                    reject(replacement, entityId, KnowledgeAliasRejectionReason.NO_QUERY_CHANGE)
                    continue
                }
                branches += KnowledgeAliasBranch(replaced, replacement, matchedName, entityId)
                accepted += replacement
            }
        }
        return KnowledgeAliasQueryPlan(
            original = query,
            branches = branches,
            matchedEntityIds = matches.mapTo(linkedSetOf()) { it.first },
            acceptedAliases = accepted.distinct(),
            rejections = rejections,
        )
    }
}
