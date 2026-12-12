package com.booknext.app.ai

/** 利用实体在原文中的局部上下文排除奖项、出版社等非人物误识别。 */
object KnowledgeEntityContextPolicy {
    private val awardEponyms = setOf(
        "茅盾", "鲁迅", "老舍", "巴金", "曹禺", "冰心", "诺贝尔",
    )
    private val publisherSuffixes = listOf(
        "出版社", "出版公司", "书局", "印书馆", "报业集团",
    )

    fun rejectPersonMention(
        name: String,
        source: String,
        start: Int,
        end: Int,
    ): Boolean {
        val clean = name.trim()
        if (clean.isBlank()) return false
        if (clean.contains("奖") || publisherSuffixes.any(clean::endsWith)) return true
        if (clean !in awardEponyms) return false
        val contextStart = (start - 4).coerceAtLeast(0)
        val contextEnd = (end + 8).coerceAtMost(source.length)
        val context = source.substring(contextStart, contextEnd).replace(Regex("\\s+"), "")
        return context.contains(clean + "文学奖") || context.contains(clean + "奖")
    }
}
