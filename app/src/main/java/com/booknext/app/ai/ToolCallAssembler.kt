package com.booknext.app.ai

/**
 * Assembles OpenAI-compatible streaming tool-call fragments.
 *
 * Providers are allowed to split one call across many chunks and may send chunks for
 * different indices in any order. Arguments are the only field that must be appended;
 * id and function name use the latest valid value.
 */
internal class ToolCallAssembler {
    private data class Part(
        var callId: String? = null,
        var name: String? = null,
        val arguments: StringBuilder = StringBuilder(),
    )

    private val parts = sortedMapOf<Int, Part>()

    fun merge(
        index: Int,
        callId: String?,
        name: String?,
        arguments: String?,
    ) {
        require(index >= 0) { "tool call index must be non-negative" }
        val part = parts.getOrPut(index) { Part() }
        callId?.let { part.callId = it }
        name?.takeIf { it.isNotBlank() }?.let { part.name = it }
        arguments?.let { part.arguments.append(it) }
    }

    fun build(): List<AiToolCall> = parts.map { (_, part) ->
        AiToolCall(
            callId = part.callId.orEmpty(),
            name = part.name.orEmpty(),
            argumentsJson = part.arguments.toString(),
        )
    }
}

internal object OpenAiToolCallParser {
    fun fromResponse(root: Any?): List<AiToolCall> {
        val values = MiniJson.arr(MiniJson.path(root, "choices", 0, "message", "tool_calls"))
            ?: return emptyList()
        val assembler = ToolCallAssembler()
        values.forEachIndexed { position, value ->
            val index = (MiniJson.path(value, "index") as? Number)?.toInt() ?: position
            assembler.merge(
                index = index,
                callId = MiniJson.str(MiniJson.path(value, "id")),
                name = MiniJson.str(MiniJson.path(value, "function", "name")),
                arguments = MiniJson.str(MiniJson.path(value, "function", "arguments")),
            )
        }
        return assembler.build()
    }

    fun response(root: Any?): ToolCallingResponse {
        val content = MiniJson.str(MiniJson.path(root, "choices", 0, "message", "content")).orEmpty()
        return ToolCallingResponse(
            content = content,
            toolCalls = fromResponse(root),
            finishReason = MiniJson.str(MiniJson.path(root, "choices", 0, "finish_reason")),
        )
    }
}
