package com.booknext.app.assistant.nav

sealed interface UiIntent {
    data class OpenBook(val bookId: String) : UiIntent
    data class OpenKnowledge(val bookId: String? = null) : UiIntent
    data class OpenSettings(val section: String? = null) : UiIntent
    data class SwitchTab(val tab: String) : UiIntent
}
