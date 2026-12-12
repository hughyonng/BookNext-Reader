package com.booknext.app.assistant.runtime

import com.booknext.app.ai.ChatMessage

/** In-memory approval state. It is intentionally not persisted or replayed after process death. */
data class PendingToolAction(
    val callId: String,
    val name: String,
    val arguments: Map<String, Any?>,
    val summary: String,
    val chatId: String,
    val question: String,
    val history: List<ChatMessage>,
)
