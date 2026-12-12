package com.booknext.app.data.local.db

/**
 * FTS 写入和查询的唯一构造入口。
 *
 * 写入口保留重复 token，让 BM25 能看到真实词频；查询侧去重并对长问题使用更大的
 * 安全上限，避免旧实现只取前 24 个二元组导致问题尾部丢失。
 */
object KnowledgeQueryBuilder {
    const val MAX_QUERY_TERMS = 64

    fun pretokenizeForIndex(text: String): String =
        KnowledgeTokenizer.tokens(text).joinToString(" ")

    fun matchQuery(
        query: String,
        maxTerms: Int = MAX_QUERY_TERMS,
    ): String? {
        val terms = KnowledgeTokenizer.tokens(query)
            .distinct()
            .take(maxTerms.coerceAtLeast(1))
        if (terms.isEmpty()) return null
        return terms.joinToString(" OR ") { "\"${it.replace("\"", "\"\"")}\"" }
    }
}
