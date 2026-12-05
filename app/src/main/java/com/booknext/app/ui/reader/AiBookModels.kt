package com.booknext.app.ui.reader

import com.booknext.app.ai.CharacterCard
import com.booknext.app.ai.ChatMessage
import com.booknext.app.ai.CiteRef

enum class AiBookMode { BOOK, GENERAL }

data class BookTurn(
    val question: String,
    val answer: String = "",
    val loading: Boolean = true,
    val error: String? = null,
    val cites: List<CiteRef> = emptyList(),
    val citesAreRefs: Boolean = false,
    val engine: String = "",
    val unreadMentions: List<String> = emptyList(),
    val uncited: Boolean = false,
    val scope: String = "",
    val fromCache: Boolean = false,
)

data class AskMaterial(
    val messages: List<ChatMessage>,
    val excerpts: List<com.booknext.app.ai.Passage>,
    val overviewInsufficient: Boolean,
)

data class ToolMaterial(
    val messages: List<ChatMessage>,
    val scope: String,
    val people: List<CharacterCard.View> = emptyList(),
    val cacheKeyPart: String,
)
