package com.booknext.app.ai

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallingProtocolTest {
    @Test
    fun assemblerMergesFragmentsByIndexRegardlessOfArrivalOrder() {
        val assembler = ToolCallAssembler()
        assembler.merge(1, null, "library.findBooks", "{\"query\":")
        assembler.merge(0, null, null, "{\"bookId\":\"b1\"}")
        assembler.merge(1, "call-late", null, "\"天龙\"}")
        assembler.merge(1, null, null, null)

        val calls = assembler.build()

        assertEquals(listOf("", "call-late"), calls.map { it.callId })
        assertEquals(listOf("", "library.findBooks"), calls.map { it.name })
        assertEquals("{\"bookId\":\"b1\"}", calls[0].argumentsJson)
        assertEquals("{\"query\":\"天龙\"}", calls[1].argumentsJson)
    }

    @Test
    fun assemblerKeepsTwoIndependentCallsAndLatestId() {
        val assembler = ToolCallAssembler()
        assembler.merge(0, "first", "a", "{}")
        assembler.merge(1, "second", "b", "{}")
        assembler.merge(0, "first-final", null, null)

        val calls = assembler.build()

        assertEquals("first-final", calls[0].callId)
        assertEquals("a", calls[0].name)
        assertEquals("second", calls[1].callId)
        assertEquals("b", calls[1].name)
    }

    @Test
    fun parsesNonStreamingMessageToolCalls() {
        val root = MiniJson.parse(
            """
            {
              "choices":[{
                "message":{
                  "content":null,
                  "tool_calls":[{
                    "id":"call_1",
                    "type":"function",
                    "function":{"name":"library.findBooks","arguments":"{\"query\":\"活着\"}"}
                  }]
                },
                "finish_reason":"tool_calls"
              }]
            }
            """.trimIndent(),
        )

        val response = OpenAiToolCallParser.response(root)

        assertEquals("tool_calls", response.finishReason)
        assertEquals("call_1", response.toolCalls.single().callId)
        assertEquals("library.findBooks", response.toolCalls.single().name)
        assertEquals("{\"query\":\"活着\"}", response.toolCalls.single().argumentsJson)
    }

    @Test
    fun sseParserAssemblesSplitArgumentsAndCompletesOnFinishReason() {
        val parser = ToolCallingSseParser()
        val first = parser.feed(
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"library.findBooks","arguments":"{\"query\":\"天"}}]}}]}""",
        )
        val second = parser.feed(
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"龙\"}"}}]},"finish_reason":"tool_calls"}]}""",
        )

        assertTrue(first.single() is AiToolStreamChunk.Delta)
        assertTrue(second.first() is AiToolStreamChunk.Delta)
        val completed = second.last() as AiToolStreamChunk.Completed
        assertEquals("tool_calls", completed.response.finishReason)
        assertEquals("call_1", completed.response.toolCalls.single().callId)
        assertEquals("library.findBooks", completed.response.toolCalls.single().name)
        assertEquals("{\"query\":\"天龙\"}", completed.response.toolCalls.single().argumentsJson)
        assertTrue(parser.feed("data: [DONE]").isEmpty())
    }

    @Test
    fun requestBodyIncludesToolsOnlyWhenRequested() {
        val client = AiClient(OkHttpClient())
        val tool = AiToolSpec(
            name = "library.findBooks",
            description = "find",
            parameters = mapOf(
                "type" to "object",
                "properties" to mapOf("query" to mapOf("type" to "string")),
                "required" to listOf("query"),
            ),
        )

        val withTools = MiniJson.obj(
            MiniJson.parseOrNull(
                client.requestBody(
                    model = "m",
                    messages = listOf(ChatMessage("user", "hi")),
                    stream = true,
                    tools = listOf(tool),
                ),
            ),
        )!!
        val withoutTools = MiniJson.obj(
            MiniJson.parseOrNull(
                client.requestBody(
                    model = "m",
                    messages = listOf(ChatMessage("user", "hi")),
                    stream = true,
                ),
            ),
        )!!

        assertEquals("auto", withTools["tool_choice"])
        assertEquals(false, withTools["parallel_tool_calls"])
        assertEquals("library.findBooks", MiniJson.path(withTools, "tools", 0, "function", "name"))
        assertFalse(withoutTools.containsKey("tools"))
        assertNull(withoutTools["tool_choice"])
    }

    @Test
    fun identifiesOnlyExplicitUnsupportedToolResponses() {
        assertTrue(ToolCallSupport.isUnsupportedResponse(400, """{"error":{"message":"tool_choice is not supported"}}"""))
        assertTrue(ToolCallSupport.isUnsupportedResponse(422, "该模型不支持函数调用"))
        assertFalse(ToolCallSupport.isUnsupportedResponse(400, """{"error":{"message":"model not found"}}"""))
        assertFalse(ToolCallSupport.isUnsupportedResponse(500, "tool execution failed"))
    }
}
