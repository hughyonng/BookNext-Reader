package com.booknext.app.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallingGatewayTest {
    @Test
    fun gatewayPreservesInnerToolCapability() = runBlocking {
        val inner = ToolAwareGenerator()
        val gateway = GatewayGenerator(inner, feature = "assistant", bookKey = "")

        val chunks = gateway.streamWithTools(
            messages = listOf(ChatMessage("user", "找书")),
            tools = listOf(AiToolSpec("library.findBooks", "find", mapOf("type" to "object"))),
        ).toList()

        assertTrue(gateway.supportsToolCalling)
        assertEquals("provider|base|model|native-tools-v1", gateway.toolTargetKey)
        assertTrue(chunks.first() is AiToolStreamChunk.Text)
        assertTrue(chunks.last() is AiToolStreamChunk.Completed)
    }

    @Test
    fun gatewayAdvertisesUnsupportedWhenInnerHasNoToolSupport() = runBlocking {
        val gateway = GatewayGenerator(TextOnlyGenerator(), feature = "assistant", bookKey = "")

        val chunks = gateway.streamWithTools(
            messages = listOf(ChatMessage("user", "找书")),
            tools = listOf(AiToolSpec("library.findBooks", "find", mapOf("type" to "object"))),
        ).toList()

        assertFalse(gateway.supportsToolCalling)
        assertNull(gateway.toolTargetKey)
        assertTrue((chunks.single() as AiToolStreamChunk.Failed).unsupported)
    }

    private class ToolAwareGenerator : TextGenerator, ToolCallingGenerator {
        override val label: String = "tool"
        override val cacheTag: String = "tool"
        override val supportsToolCalling: Boolean = true
        override val toolTargetKey: String = "provider|base|model|native-tools-v1"

        override fun stream(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiChunk> = flowOf(AiChunk.Done)

        override fun streamWithTools(
            messages: List<ChatMessage>,
            tools: List<AiToolSpec>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiToolStreamChunk> = flowOf(
            AiToolStreamChunk.Text("正在处理"),
            AiToolStreamChunk.Completed(
                ToolCallingResponse(
                    content = "已找到",
                    toolCalls = emptyList(),
                    finishReason = "stop",
                ),
            ),
        )
    }

    private class TextOnlyGenerator : TextGenerator {
        override val label: String = "text"
        override val cacheTag: String = "text"

        override fun stream(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiChunk> = flowOf(AiChunk.Done)
    }
}
