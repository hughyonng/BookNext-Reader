package com.booknext.app.assistant.protocol

import com.booknext.app.ai.ChatMessage
import com.booknext.app.ai.TextGenerator
import com.booknext.app.assistant.runtime.AppSessionSnapshot
import com.booknext.app.assistant.tool.AppToolDefinition

sealed interface AgentDecision {
    data class Final(val markdown: String) : AgentDecision

    data class ToolRequest(
        val callId: String,
        val name: String,
        val arguments: Map<String, Any?>,
    ) : AgentDecision

    data class Failure(val message: String) : AgentDecision
}

interface AgentProtocol {
    val name: String

    suspend fun decide(
        generator: TextGenerator,
        tools: List<AppToolDefinition>,
        session: AppSessionSnapshot,
        history: List<ChatMessage>,
        question: String,
    ): AgentDecision
}
