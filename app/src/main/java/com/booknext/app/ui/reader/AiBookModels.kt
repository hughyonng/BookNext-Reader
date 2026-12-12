package com.booknext.app.ui.reader

import com.booknext.app.ai.CiteRef
import com.booknext.app.ai.KnowledgeCite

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
    val knowledgeCites: List<KnowledgeCite> = emptyList(),
)
