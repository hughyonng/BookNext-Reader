package com.booknext.app.assistant.protocol

import com.booknext.app.ai.AiToolSpec
import com.booknext.app.ai.AiToolStreamChunk
import com.booknext.app.ai.ChatMessage
import com.booknext.app.ai.MiniJson
import com.booknext.app.ai.TextGenerator
import com.booknext.app.ai.ToolCallingGenerator
import com.booknext.app.assistant.prompt.AgentPrompts
import com.booknext.app.assistant.runtime.AppSessionSnapshot
import com.booknext.app.assistant.tool.AppToolDefinition
import com.booknext.app.assistant.tool.ToolParameterSpec
import com.booknext.app.assistant.tool.ToolValueType
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

@Singleton
class NativeToolCallAgentProtocol @Inject constructor(
    private val textFallback: TextJsonAgentProtocol,
    private val capabilities: ToolCapabilityStore,
) : AgentProtocol {
    override val name: String = "native-tools-v1"

    override suspend fun decide(
        generator: TextGenerator,
        tools: List<AppToolDefinition>,
        session: AppSessionSnapshot,
        history: List<ChatMessage>,
        question: String,
    ): AgentDecision {
        val caller = generator as? ToolCallingGenerator
        if (caller == null || !caller.supportsToolCalling) return fallback(generator, tools, session, history, question)

        val targetKey = caller.toolTargetKey
        if (capabilities.state(targetKey) == ToolCapabilityState.UNSUPPORTED) {
            return fallback(generator, tools, session, history, question)
        }

        val wireTools = WireToolNames.create(tools)
        var response: com.booknext.app.ai.ToolCallingResponse? = null
        var failure: AiToolStreamChunk.Failed? = null
        try {
            caller.streamWithTools(
                messages = AgentPrompts.nativeMessages(tools, session, history, question),
                tools = wireTools.specs,
            ).collect { chunk ->
                when (chunk) {
                    is AiToolStreamChunk.Completed -> response = chunk.response
                    is AiToolStreamChunk.Failed -> failure = chunk
                    is AiToolStreamChunk.Text, is AiToolStreamChunk.Delta -> Unit
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return AgentDecision.Failure(e.message ?: "原生工具调用失败")
        }

        failure?.let {
            if (it.unsupported) {
                capabilities.markUnsupported(targetKey)
                return fallback(generator, tools, session, history, question)
            }
            return AgentDecision.Failure(it.message)
        }
        val completed = response ?: return AgentDecision.Failure("模型没有返回完整的工具调用结果")
        capabilities.markSupported(targetKey)
        return decision(completed, wireTools.wireToApp)
    }

    private suspend fun fallback(
        generator: TextGenerator,
        tools: List<AppToolDefinition>,
        session: AppSessionSnapshot,
        history: List<ChatMessage>,
        question: String,
    ): AgentDecision = textFallback.decide(generator, tools, session, history, question)

    internal fun decision(
        response: com.booknext.app.ai.ToolCallingResponse,
        wireToApp: Map<String, String> = emptyMap(),
    ): AgentDecision {
        if (response.toolCalls.size > 1) {
            return AgentDecision.Failure("一次只能执行一个工具，请把请求拆成下一步")
        }
        val call = response.toolCalls.singleOrNull()
        if (call == null) {
            return if (response.content.isBlank()) {
                AgentDecision.Failure("模型没有返回回答或工具请求")
            } else {
                AgentDecision.Final(response.content.trim().take(20_000))
            }
        }
        if (call.name.isBlank()) return AgentDecision.Failure("工具请求缺少 name")
        val appToolName = wireToApp[call.name] ?: call.name
        val raw = call.argumentsJson.trim()
        val arguments = if (raw.isBlank()) {
            emptyMap()
        } else {
            MiniJson.obj(MiniJson.parseOrNull(raw))
                ?: return AgentDecision.Failure("工具参数不是合法的 JSON 对象")
        }
        val callId = call.callId.takeIf { it.isNotBlank() }
            ?: "call-" + UUID.randomUUID().toString().take(12)
        return AgentDecision.ToolRequest(callId, appToolName, arguments)
    }

}

internal data class WireToolNames(
    val specs: List<AiToolSpec>,
    val wireToApp: Map<String, String>,
) {
    companion object {
        fun create(tools: List<AppToolDefinition>): WireToolNames {
            val used = mutableSetOf<String>()
            val mapping = LinkedHashMap<String, String>()
            val specs = tools.map { tool ->
                val base = tool.name.map { character ->
                    if (character.isLetterOrDigit() || character == '_' || character == '-') {
                        character
                    } else {
                        '_'
                    }
                }.joinToString("").ifBlank { "tool" }
                var wireName = base
                var suffix = 2
                while (!used.add(wireName)) {
                    wireName = base + "_" + suffix++
                }
                mapping[wireName] = tool.name
                tool.toSpec(wireName)
            }
            return WireToolNames(specs, mapping)
        }

        private fun AppToolDefinition.toSpec(wireName: String): AiToolSpec {
            val properties = LinkedHashMap<String, Any?>()
            val required = ArrayList<String>()
            parameters.forEach { parameter ->
                properties[parameter.name] = parameterSchema(parameter)
                if (parameter.required) required += parameter.name
            }
            val schema = LinkedHashMap<String, Any?>()
            schema["type"] = "object"
            schema["properties"] = properties
            if (required.isNotEmpty()) schema["required"] = required
            schema["additionalProperties"] = false
            return AiToolSpec(
                name = wireName,
                description = description,
                parameters = schema,
            )
        }

        private fun parameterSchema(parameter: ToolParameterSpec): Map<String, Any?> = buildMap {
            when (parameter.type) {
                ToolValueType.STRING -> put("type", "string")
                ToolValueType.INTEGER -> put("type", "integer")
                ToolValueType.NUMBER -> put("type", "number")
                ToolValueType.BOOLEAN -> put("type", "boolean")
                ToolValueType.ENUM -> {
                    put("type", "string")
                    put("enum", parameter.enumValues)
                }
                ToolValueType.STRING_LIST -> {
                    put("type", "array")
                    put("items", mapOf("type" to "string"))
                }
            }
            if (parameter.description.isNotBlank()) put("description", parameter.description)
        }
    }
}
