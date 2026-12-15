package com.booknext.app.data.repository

import com.booknext.app.data.local.db.KnowledgeTokenizer

/** 分句只用于补充召回，不推断省略主语。命中关键词仅说明有候选，不能判作答案成立。 */
internal object KnowledgeConditions {
    private val fields = listOf(
        listOf("父亲", "生父", "父子", "父女", "爹爹"),
        listOf("母亲", "生母", "母子", "母女", "娘亲"),
        listOf("改名", "原名", "又名", "化名", "别名", "本名", "称呼", "绰号", "外号", "改姓", "真名", "又叫", "原来叫"),
        listOf("代号", "化名", "称号"),
        listOf("转交", "交给", "送给", "赠给", "赠予"),
        listOf("聚会", "集会", "会议"),
    )
    private val question = Regex(
        "为什么|为何|怎样|怎么|如何|何处|哪里|哪些|哪个|哪一|什么时候|何时|" +
            "多少|谁|什么|几|是否|能否|有没有|分别|各自|哪",
    )
    fun aliasQuestion(query: String) = fields[2].any { query.contains(it) }

    /** 独立子问题原文；共享前缀只在 full query 分支保留，避免前缀不属于某条证据时过滤掉该证据。 */
    fun asks(query: String): List<String> =
        query.split(Regex("[？?；;，,。\\n]+"))
            .map { it.trim() }
            .filter { it.length >= 2 && question.containsMatchIn(it) }

    fun parts(query: String): List<String> {
        val pieces = query.split(Regex("[？?；;，,。\\n]+")).map { it.trim() }
            .filter { it.length >= 2 }
        val asks = asks(query)
        if (asks.size !in 2..3) return listOf(query)
        val prefix = pieces.takeWhile { !question.containsMatchIn(it) }.joinToString(" ")
        return asks.map { if (prefix.isEmpty()) it else "$prefix $it" }
    }

    fun <T> select(parts: List<String>, rows: List<T>, limit: Int, text: (T) -> String): List<T> {
        if (limit <= 0) return emptyList()
        if (parts.size == 1 && fields.none { group -> group.any { it in parts.first() } }) return rows.take(limit)
        val picked = linkedSetOf<T>()
        for (part in parts) {
            val groups = fields.filter { group -> group.any { it in part } }
            val words = KnowledgeTokenizer.tokens(part).distinct()
            val best = rows.mapNotNull { row ->
                val body = text(row)
                if (groups.any { group -> group.none { it in body } }) return@mapNotNull null
                val common = words.count { it in body }
                if (common == 0) null else row to common
            }.maxByOrNull { it.second }
            if (best != null) picked.add(best.first)
        }
        return (picked + rows).take(limit)
    }

    fun notice(query: String, materials: List<String>): String {
        val parts = parts(query)
        if (parts.size < 2) return ""
        val missing = parts.indices.filter { index ->
            val words = KnowledgeTokenizer.tokens(parts[index]).distinct()
            materials.none { body -> words.any { it in body } }
        }.map { it + 1 }
        return "逐项核对${parts.size}个问题的主体、时间和证据，缺证据时标明无法确认。" +
            if (missing.isEmpty()) "" else "第${missing.joinToString("、")}项未找到直接匹配。"
    }
}
