package com.booknext.app.assistant.protocol

import com.booknext.app.ai.AiChunk
import com.booknext.app.ai.ChatMessage
import com.booknext.app.ai.MiniJson
import com.booknext.app.ai.TextGenerator
import com.booknext.app.assistant.prompt.AgentPrompts
import com.booknext.app.assistant.runtime.AppSessionSnapshot
import com.booknext.app.assistant.tool.AppToolDefinition
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TextJsonAgentProtocol @Inject constructor() : AgentProtocol {
    override val name: String = "text-json-v1"

    override suspend fun decide(
        generator: TextGenerator,
        tools: List<AppToolDefinition>,
        session: AppSessionSnapshot,
        history: List<ChatMessage>,
        question: String,
    ): AgentDecision {
        val messages = AgentPrompts.messages(tools, session, history, question)
        val output = StringBuilder()
        var failure: String? = null
        generator.stream(messages).collect { chunk ->
            when (chunk) {
                is AiChunk.Text -> output.append(chunk.text)
                is AiChunk.Failed -> failure = chunk.message
                is AiChunk.Stalled, AiChunk.Done -> Unit
            }
        }
        failure?.let { return AgentDecision.Failure(it) }
        return parse(output.toString())
    }

    internal fun parse(raw: String): AgentDecision {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val root = MiniJson.obj(MiniJson.parseOrNull(cleaned))
            ?: return AgentDecision.Failure("模型没有返回合法的工具协议 JSON")
        return when (MiniJson.str(root["type"])) {
            "final" -> {
                val markdown = MiniJson.str(root["markdown"])
                if (markdown.isNullOrBlank()) {
                    AgentDecision.Failure("最终回答为空")
                } else {
                    AgentDecision.Final(markdown.take(20_000))
                }
            }
            "tool_request" -> {
                val name = MiniJson.str(root["name"]).orEmpty()
                if (name.isBlank()) return AgentDecision.Failure("工具请求缺少 name")
                val arguments = MiniJson.obj(root["arguments"]) ?: emptyMap()
                val callId = MiniJson.str(root["callId"])
                    ?.takeIf { it.isNotBlank() }
                    ?: "call-" + UUID.randomUUID().toString().take(12)
                AgentDecision.ToolRequest(callId, name, arguments)
            }
            else -> AgentDecision.Failure("未知的助手协议类型")
        }
    }
}
