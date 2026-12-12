package com.booknext.app.assistant.runtime

import com.booknext.app.ai.AiChunk
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.BookAiPolicy
import com.booknext.app.ai.ChatMessage
import com.booknext.app.ai.TextGenerator
import com.booknext.app.ai.access.AiAccessGate
import com.booknext.app.ai.access.EgressTier
import com.booknext.app.ai.access.ToolRisk
import com.booknext.app.assistant.nav.AppNavigationBus
import com.booknext.app.assistant.nav.UiIntent
import com.booknext.app.assistant.protocol.AgentDecision
import com.booknext.app.assistant.protocol.AgentProtocol
import com.booknext.app.assistant.tool.AppToolDefinition
import com.booknext.app.assistant.tool.AppToolRegistry
import com.booknext.app.assistant.tool.AppToolResult
import com.booknext.app.assistant.tool.ToolParameterSpec
import com.booknext.app.assistant.tool.ToolValueType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAgentRunnerTest {
    @Test
    fun unknownToolIsRejectedAndModelCanFinish() = runBlocking {
        val events = run(
            decisions = listOf(
                AgentDecision.ToolRequest("c1", "shell.exec", emptyMap()),
                AgentDecision.Final("没有执行"),
            ),
            tools = emptyList(),
        )

        assertTrue(events.any { it is AppAgentEvent.ToolDenied })
        assertEquals("没有执行", (events.last() as AppAgentEvent.Answer).markdown)
    }

    @Test
    fun validToolExecutesAndDispatchesNavigation() = runBlocking {
        val navigation = AppNavigationBus()
        val tool = AppToolDefinition(
            name = "app.openBook",
            description = "open",
            parameters = listOf(
                ToolParameterSpec("bookId", ToolValueType.STRING, required = true),
            ),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T1,
        ) { args, _ ->
            AppToolResult(
                data = mapOf("bookId" to args["bookId"]),
                message = "opened",
                egressTier = EgressTier.T1,
                uiIntent = UiIntent.OpenBook(args["bookId"] as String),
            )
        }
        val events = run(
            decisions = listOf(
                AgentDecision.ToolRequest("c1", "app.openBook", mapOf("bookId" to "b1")),
                AgentDecision.Final("已打开"),
            ),
            tools = listOf(tool),
            navigation = navigation,
        )

        assertTrue(events.any { it is AppAgentEvent.ToolCompleted })
        assertEquals(UiIntent.OpenBook("b1"), navigation.command.value?.intent)
        assertEquals("已打开", (events.last() as AppAgentEvent.Answer).markdown)
    }

    private suspend fun run(
        decisions: List<AgentDecision>,
        tools: List<AppToolDefinition>,
        navigation: AppNavigationBus = AppNavigationBus(),
    ): List<AppAgentEvent> {
        val session = AppSessionState()
        val runner = AppAgentRunner(
            registry = AppToolRegistry(tools),
            protocol = FakeProtocol(decisions),
            gate = AiAccessGate(),
            navigation = navigation,
            sessionState = session,
            trust = SessionTrustStore(),
            bookPolicy = object : BookPolicySource {
                override fun policy(bookId: String): BookAiPolicy = BookAiPolicy.FOLLOW_GLOBAL
            },
        )
        return runner.run("test", FakeGenerator(), "chat").toList()
    }

    private class FakeProtocol(
        decisions: List<AgentDecision>,
    ) : AgentProtocol {
        private val values = ArrayDeque(decisions)
        override val name: String = "fake"

        override suspend fun decide(
            generator: TextGenerator,
            tools: List<AppToolDefinition>,
            session: AppSessionSnapshot,
            history: List<ChatMessage>,
            question: String,
        ): AgentDecision = values.removeFirst()
    }

    private class FakeGenerator : TextGenerator {
        override val label: String = "fake"
        override val cacheTag: String = "fake"
        override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> =
            flowOf(AiChunk.Done)
    }
}
