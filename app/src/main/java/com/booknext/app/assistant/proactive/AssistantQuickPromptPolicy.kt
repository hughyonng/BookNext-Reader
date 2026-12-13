package com.booknext.app.assistant.proactive

object AssistantQuickPromptPolicy {
    val fallback = listOf(
        "我的书架里有哪些书？",
        "我最近读到哪了？",
        "知识库整理到哪了？",
    )

    fun build(insights: List<AssistantInsight>): List<String> {
        val title = insights.firstNotNullOfOrNull { insight ->
            insight.bookTitle?.takeIf { it.isNotBlank() }
        } ?: return fallback
        return listOf(
            "《$title》讲了什么",
            "《$title》人物关系",
            "《$title》情节回顾",
        )
    }
}
