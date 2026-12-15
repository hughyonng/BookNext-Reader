package com.booknext.app.data.local.db

/**
 * FTS 写入和查询的唯一构造入口。
 *
 * 写入口保留重复 token，让 BM25 能看到真实词频；查询侧去重并对长问题使用更大的
 * 安全上限，避免旧实现只取前 24 个二元组导致问题尾部丢失。
 */
object KnowledgeQueryBuilder {
    const val MAX_QUERY_TERMS = 64
    private val QUERY_NOISE = Regex(
        "为什么|为何|怎样|怎么|如何|哪里|何处|哪些|哪个|哪一|什么时候|何时|多少|" +
            "是谁|什么|谁|是否|能否|有没有|分别|各自|后来|之后|然后|以及|之间|" +
            "书中|原文|这段|这段内容|关于|提到|内容|的内容|自己|对方|彼此|互相|" +
            "时候|情况|问题|事情|里面|外面|上面|下面|这边|那边|这里|那里|当时|" +
            "里的|上的|中的|下的|内的|外的|哪",
    )

    fun pretokenizeForIndex(text: String): String =
        KnowledgeTokenizer.tokens(text).joinToString(" ")

    /**
     * 查询侧去掉疑问词和元话语后再切双字词，避免“福贵为什么”产生“贵为”这种跨边界噪声。
     * 索引侧不改变切词，避免仅因查询清洗就升级 passage 索引。
     */
    fun queryTerms(query: String, maxTerms: Int = MAX_QUERY_TERMS): List<String> {
        val cleaned = QUERY_NOISE.replace(query, " ")
        return KnowledgeTokenizer.tokens(cleaned)
            .distinct()
            .take(maxTerms.coerceAtLeast(1))
    }

    fun matchQuery(
        query: String,
        maxTerms: Int = MAX_QUERY_TERMS,
    ): String? {
        val terms = queryTerms(query, maxTerms)
        if (terms.isEmpty()) return null
        return terms.joinToString(" OR ") { "\"${it.replace("\"", "\"\"")}\"" }
    }

    /** 预分词索引中的连续短语；相邻正文 bigram 会以空格连接后作为一个 FTS5 phrase。 */
    fun phraseQuery(text: String): String? {
        val tokens = KnowledgeTokenizer.tokens(text)
        if (tokens.isEmpty()) return null
        return "\"${tokens.joinToString(" ").replace("\"", "\"\"")}\""
    }
}
