package com.booknext.app.assistant.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextJsonAgentProtocolTest {
    private val protocol = TextJsonAgentProtocol()

    @Test
    fun parsesToolRequestWithArguments() {
        val result = protocol.parse(
            """{"type":"tool_request","callId":"c1","name":"library.findBooks","arguments":{"query":"天龙"}}""",
        )

        val tool = result as AgentDecision.ToolRequest
        assertEquals("c1", tool.callId)
        assertEquals("library.findBooks", tool.name)
        assertEquals("天龙", tool.arguments["query"])
    }

    @Test
    fun stripsJsonFenceForFinalAnswer() {
        val result = protocol.parse(
            "```json\n{\"type\":\"final\",\"markdown\":\"找到了\"}\n```",
        )

        assertEquals("找到了", (result as AgentDecision.Final).markdown)
    }

    @Test
    fun rejectsUnknownProtocolType() {
        val result = protocol.parse("""{"type":"execute_shell"}""")

        assertTrue(result is AgentDecision.Failure)
    }
}
