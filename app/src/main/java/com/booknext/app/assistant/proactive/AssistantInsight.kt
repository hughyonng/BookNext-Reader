package com.booknext.app.assistant.proactive

enum class AssistantInsightAction {
    OPEN_BOOK,
    OPEN_KNOWLEDGE,
}

data class AssistantInsight(
    val id: String,
    val title: String,
    val message: String,
    val bookId: String,
    val action: AssistantInsightAction,
    val actionLabel: String,
    val bookTitle: String? = null,
    val followUpQuestion: String? = null,
)
