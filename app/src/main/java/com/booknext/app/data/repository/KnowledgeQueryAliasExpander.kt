package com.booknext.app.data.repository

import com.booknext.app.ai.KnowledgeNamePolicy
import com.booknext.app.data.local.db.KnowledgeTokenizer

data class ExpandedKnowledgeQuery(
    val original: String,
    val text: String,
    val matchedEntityIds: Set<String>,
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

    fun expand(snapshot: KnowledgeSnapshot, query: String): ExpandedKnowledgeQuery {
        val queryTokens = KnowledgeTokenizer.tokens(query).toSet()
        if (queryTokens.isEmpty()) return ExpandedKnowledgeQuery(query, query, emptySet())

        data class Match(val entityId: String, val exact: Boolean, val score: Int)
        val matches = snapshot.aliases.mapNotNull { alias ->
            if (!KnowledgeNamePolicy.usableAlias(alias.aliasText)) return@mapNotNull null
            val aliasText = alias.aliasText.trim()
            val exact = aliasText.length >= 2 && query.contains(aliasText, ignoreCase = true)
            val aliasTokens = KnowledgeTokenizer.tokens(aliasText)
            val overlap = aliasTokens.count { it in queryTokens }
            val fuzzy = aliasTokens.size >= 2 && overlap * 2 >= aliasTokens.size
            if (!exact && !fuzzy) return@mapNotNull null
            Match(alias.entityId, exact, overlap)
        }
        val entityIds = matches
            .groupBy { it.entityId }
            .mapValues { (_, values) ->
                values.maxWithOrNull(compareBy<Match> { it.exact }.thenBy { it.score })!!
            }
            .entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Match>> { it.value.exact }
                    .thenByDescending { it.value.score }
                    .thenBy { it.key },
            )
            .take(MAX_ENTITIES)
            .mapTo(LinkedHashSet()) { it.key }
        if (entityIds.isEmpty()) return ExpandedKnowledgeQuery(query, query, emptySet())

        val terms = (
            listOf(query) +
                snapshot.entities.filter { it.entityId in entityIds }.map { it.canonicalName } +
                snapshot.aliases
                    .filter { it.entityId in entityIds }
                    .map { it.aliasText }
                    .filter(KnowledgeNamePolicy::usableAlias)
            )
            .map(String::trim)
            .filter(String::isNotBlank)
            .distinct()
        return ExpandedKnowledgeQuery(
            original = query,
            text = terms.joinToString(" "),
            matchedEntityIds = entityIds,
        )
    }
}
