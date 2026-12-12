package com.booknext.app.assistant.protocol

import com.booknext.app.ai.AiChunk
import com.booknext.app.ai.AiToolCall
import com.booknext.app.ai.AiToolSpec
import com.booknext.app.ai.AiToolStreamChunk
import com.booknext.app.ai.ChatMessage
import com.booknext.app.ai.TextGenerator
import com.booknext.app.ai.ToolCallingGenerator
import com.booknext.app.ai.ToolCallingResponse
import com.booknext.app.ai.access.EgressTier
import com.booknext.app.ai.access.ToolRisk
import com.booknext.app.assistant.runtime.AppSessionSnapshot
import com.booknext.app.assistant.tool.AppToolDefinition
import com.booknext.app.assistant.tool.AppToolResult
import com.booknext.app.assistant.tool.ToolParameterSpec
import com.booknext.app.assistant.tool.ToolValueType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeToolCallAgentProtocolTest {
    private val tool = AppToolDefinition(
        name = "library.findBooks",
        description = "find",
        parameters = listOf(
            ToolParameterSpec("query", ToolValueType.STRING, required = true),
        ),
        risk = ToolRisk.READ_ONLY,
        egressTier = EgressTier.T1,
    ) { _, _ -> AppToolResult(message = "ok", egressTier = EgressTier.T1) }

    @Test
    fun nativeToolCallReturnsStableCallIdAndArguments() = runBlocking {
        val generator = DualGenerator(
            toolChunks = listOf(
                AiToolStreamChunk.Completed(
                    ToolCallingResponse(
                        content = "",
                        toolCalls = listOf(
                            AiToolCall("call_1", "library.findBooks", "{\"query\":\"天龙\"}"),
                        ),
                        finishReason = "tool_calls",
                    ),
                ),
            ),
        )
        val capabilities = capabilityStore()
        val protocol = NativeToolCallAgentProtocol(TextJsonAgentProtocol(), capabilities)

        val decision = protocol.decide(generator, listOf(tool), AppSessionSnapshot(), emptyList(), "找天龙")

        val request = decision as AgentDecision.ToolRequest
        assertEquals("call_1", request.callId)
        assertEquals("library.findBooks", request.name)
        assertEquals("天龙", request.arguments["query"])
        assertEquals(ToolCapabilityState.SUPPORTED, capabilities.state(generator.toolTargetKey))
    }

    @Test
    fun explicitUnsupportedFallsBackToTextJsonAndIsCached() = runBlocking {
        val generator = DualGenerator(
            toolChunks = listOf(AiToolStreamChunk.Failed("tools unsupported", unsupported = true)),
        )
        val capabilities = capabilityStore()
        val protocol = NativeToolCallAgentProtocol(TextJsonAgentProtocol(), capabilities)

        val decision = protocol.decide(generator, listOf(tool), AppSessionSnapshot(), emptyList(), "找天龙")

        assertEquals("文本 JSON 回退", (decision as AgentDecision.Final).markdown)
        assertEquals(1, generator.toolCallCount)
        assertEquals(ToolCapabilityState.UNSUPPORTED, capabilities.state(generator.toolTargetKey))
    }

    @Test
    fun cachedUnsupportedSkipsNativeRequest() = runBlocking {
        val generator = DualGenerator(toolChunks = emptyList())
        val capabilities = capabilityStore()
        capabilities.markUnsupported(generator.toolTargetKey)
        val protocol = NativeToolCallAgentProtocol(TextJsonAgentProtocol(), capabilities)

        val decision = protocol.decide(generator, listOf(tool), AppSessionSnapshot(), emptyList(), "找天龙")

        assertEquals("文本 JSON 回退", (decision as AgentDecision.Final).markdown)
        assertEquals(0, generator.toolCallCount)
    }

    @Test
    fun invalidArgumentsJsonIsRejected() {
        val protocol = NativeToolCallAgentProtocol(TextJsonAgentProtocol(), capabilityStore())

        val decision = protocol.decision(
            ToolCallingResponse(
                content = "",
                toolCalls = listOf(AiToolCall("call_1", "library.findBooks", "{broken")),
                finishReason = "tool_calls",
            ),
        )

        assertTrue(decision is AgentDecision.Failure)
    }

    @Test
    fun wireToolNamesMatchProviderPatternAndMapBackToAppName() {
        val second = tool.copy(name = "library_findBooks")
        val wire = WireToolNames.create(listOf(tool, second))

        assertTrue(wire.specs.all { it.name.matches(Regex("[a-zA-Z0-9_-]+")) })
        assertEquals("library.findBooks", wire.wireToApp["library_findBooks"])
        assertEquals("library_findBooks", wire.wireToApp["library_findBooks_2"])

        val decision = NativeToolCallAgentProtocol(TextJsonAgentProtocol(), capabilityStore()).decision(
            ToolCallingResponse(
                content = "",
                toolCalls = listOf(AiToolCall("call_1", "library_findBooks", "{\"query\":\"天龙\"}")),
                finishReason = "tool_calls",
            ),
            wire.wireToApp,
        )

        assertEquals("library.findBooks", (decision as AgentDecision.ToolRequest).name)
    }

    private fun capabilityStore() = ToolCapabilityStore(
        object : ToolCapabilityStorage {
            private val values = mutableMapOf<String, String>()
            override fun read(key: String): String? = values[key]
            override fun write(key: String, value: String) {
                values[key] = value
            }

            override fun remove(key: String) {
                values.remove(key)
            }
        },
    ) { 1_000L }

    private class DualGenerator(
        private val toolChunks: List<AiToolStreamChunk>,
    ) : TextGenerator, ToolCallingGenerator {
        override val label: String = "dual"
        override val cacheTag: String = "dual"
        override val supportsToolCalling: Boolean = true
        override val toolTargetKey: String = "provider|base|model|native-tools-v1"
        var toolCallCount: Int = 0

        override fun stream(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiChunk> = flowOf(
            AiChunk.Text("""{"type":"final","markdown":"文本 JSON 回退"}"""),
            AiChunk.Done,
        )

        override fun streamWithTools(
            messages: List<ChatMessage>,
            tools: List<AiToolSpec>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiToolStreamChunk> {
            toolCallCount++
            return flowOf(*toolChunks.toTypedArray())
        }
    }
}
