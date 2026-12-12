package com.booknext.app.ai

import kotlinx.coroutines.flow.Flow

data class AiToolSpec(
    val name: String,
    val description: String,
    val parameters: Map<String, Any?>,
)

data class AiToolCall(
    val callId: String,
    val name: String,
    val argumentsJson: String,
)

data class ToolCallingResponse(
    val content: String,
    val toolCalls: List<AiToolCall>,
    val finishReason: String?,
)

sealed interface AiToolStreamChunk {
    data class Text(val text: String) : AiToolStreamChunk

    data class Delta(
        val index: Int,
        val callId: String?,
        val name: String?,
        val arguments: String?,
    ) : AiToolStreamChunk

    data class Completed(val response: ToolCallingResponse) : AiToolStreamChunk

    data class Failed(
        val message: String,
        val unsupported: Boolean = false,
    ) : AiToolStreamChunk
}

interface ToolCallingGenerator {
    val supportsToolCalling: Boolean
    val toolTargetKey: String?

    fun streamWithTools(
        messages: List<ChatMessage>,
        tools: List<AiToolSpec>,
        maxTokens: Int? = null,
        temperature: Double? = null,
    ): Flow<AiToolStreamChunk>
}

class ToolCallingException(
    message: String,
    val unsupported: Boolean = false,
    cause: Throwable? = null,
) : Exception(message, cause)
