package com.booknext.app.ai

/**
 * Parser for OpenAI-compatible SSE streams carrying native tool calls.
 *
 * It keeps tool-call assembly separate from the legacy [SseParser], so existing
 * text-only streaming behaviour is unchanged.
 */
internal class ToolCallingSseParser {
    private val content = StringBuilder()
    private val calls = ToolCallAssembler()
    private var completed = false

    var finishReason: String? = null
        private set
    var promptTokens: Int? = null
        private set
    var completionTokens: Int? = null
        private set

    fun feed(rawLine: String): List<AiToolStreamChunk> {
        if (completed) return emptyList()
        val line = rawLine.trimEnd('\r')
        if (line.isEmpty() || line.startsWith(":") || !line.startsWith("data:")) return emptyList()
        val data = line.removePrefix("data:").trim()
        if (data == "[DONE]") {
            completed = true
            return listOf(AiToolStreamChunk.Completed(response()))
        }

        val root = MiniJson.parseOrNull(data) ?: return emptyList()
        val outputs = ArrayList<AiToolStreamChunk>()
        MiniJson.path(root, "usage", "prompt_tokens")?.let { promptTokens = (it as? Number)?.toInt() }
        MiniJson.path(root, "usage", "completion_tokens")?.let { completionTokens = (it as? Number)?.toInt() }

        MiniJson.path(root, "error")?.let { error ->
            completed = true
            val message = MiniJson.str(MiniJson.path(error, "message"))
                ?: MiniJson.str(error)
                ?: MiniJson.write(error).take(160)
            outputs += AiToolStreamChunk.Failed("服务返回错误：$message")
            return outputs
        }

        val text = MiniJson.str(MiniJson.path(root, "choices", 0, "delta", "content"))
            ?: MiniJson.str(MiniJson.path(root, "choices", 0, "message", "content"))
        if (!text.isNullOrEmpty()) {
            content.append(text)
            outputs += AiToolStreamChunk.Text(text)
        }

        val deltas = MiniJson.arr(MiniJson.path(root, "choices", 0, "delta", "tool_calls"))
            ?: emptyList()
        deltas.forEachIndexed { position, value ->
            val index = (MiniJson.path(value, "index") as? Number)?.toInt() ?: position
            val callId = MiniJson.str(MiniJson.path(value, "id"))
            val name = MiniJson.str(MiniJson.path(value, "function", "name"))
            val arguments = MiniJson.str(MiniJson.path(value, "function", "arguments"))
            calls.merge(index, callId, name, arguments)
            outputs += AiToolStreamChunk.Delta(index, callId, name, arguments)
        }

        val reason = MiniJson.str(MiniJson.path(root, "choices", 0, "finish_reason"))
        if (reason != null) {
            finishReason = reason
            completed = true
            outputs += AiToolStreamChunk.Completed(response())
        } else if (
            MiniJson.str(MiniJson.path(root, "choices", 0, "message", "content")) != null ||
            MiniJson.arr(MiniJson.path(root, "choices", 0, "message", "tool_calls")) != null
        ) {
            completed = true
            outputs += AiToolStreamChunk.Completed(response())
        }
        return outputs
    }

    fun close(): AiToolStreamChunk.Failed {
        val hasPartialData = content.isNotEmpty() || calls.build().isNotEmpty()
        return if (hasPartialData) {
            AiToolStreamChunk.Failed("连接中途断开了，工具调用没有完整返回", unsupported = false)
        } else {
            AiToolStreamChunk.Failed("服务没有返回可用的工具调用结果", unsupported = false)
        }
    }

    private fun response(): ToolCallingResponse = ToolCallingResponse(
        content = content.toString(),
        toolCalls = calls.build(),
        finishReason = finishReason,
    )
}

internal object ToolCallSupport {
    private val patterns = listOf(
        "tool_choice",
        "parallel_tool_calls",
        "function calling",
        "function_call",
        "tool calling",
        "\"tools\"",
        "工具调用",
        "函数调用",
    )

    fun isUnsupportedResponse(code: Int, body: String): Boolean {
        if (code !in setOf(400, 404, 405, 422, 501)) return false
        val normalized = body.lowercase()
        return patterns.any(normalized::contains)
    }
}
