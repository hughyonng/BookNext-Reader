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
import com.booknext.app.assistant.tool.AppToolException
import com.booknext.app.assistant.tool.AppToolRegistry
import com.booknext.app.assistant.tool.AppToolResult
import com.booknext.app.assistant.tool.AppUndoToken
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
    fun sessionSnapshotCarriesCurrentAiEngine() {
        val state = AppSessionSnapshot(
            aiSource = "CLOUD",
            aiProviderId = "deepseek",
            aiModel = "deepseek-flash",
            aiEngineLabel = "DeepSeek · deepseek-flash",
        ).promptValue()

        assertEquals("CLOUD", state["aiSource"])
        assertEquals("deepseek", state["aiProviderId"])
        assertEquals("deepseek-flash", state["aiModel"])
        assertEquals("DeepSeek · deepseek-flash", state["aiEngineLabel"])
    }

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

    @Test
    fun identicalToolRequestIsSuppressedWithoutTimelineNoise() = runBlocking {
        var executions = 0
        val tool = AppToolDefinition(
            name = "library.recentBooks",
            description = "recent",
            parameters = emptyList(),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T1,
        ) { _, _ ->
            executions++
            AppToolResult(message = "找到 1 本书", egressTier = EgressTier.T1)
        }
        val events = run(
            decisions = listOf(
                AgentDecision.ToolRequest("c1", "library.recentBooks", emptyMap()),
                AgentDecision.ToolRequest("c2", "library.recentBooks", emptyMap()),
                AgentDecision.Final("完成"),
            ),
            tools = listOf(tool),
        )

        assertEquals(1, executions)
        assertEquals(1, events.count { it is AppAgentEvent.ToolRequested })
        assertEquals(1, events.count { it is AppAgentEvent.ToolCompleted })
        assertEquals(0, events.count { it is AppAgentEvent.ToolDenied })
    }

    @Test
    fun secondBookNavigationIsSuppressedAcrossDifferentOpenTools() = runBlocking {
        var firstExecutions = 0
        var secondExecutions = 0
        val openByTitle = AppToolDefinition(
            name = "app.openBookByTitle",
            description = "open by title",
            parameters = listOf(
                ToolParameterSpec("query", ToolValueType.STRING, required = true),
            ),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T1,
        ) { _, _ ->
            firstExecutions++
            AppToolResult(
                message = "已打开",
                egressTier = EgressTier.T1,
                uiIntent = UiIntent.OpenBook("b1"),
            )
        }
        val openById = AppToolDefinition(
            name = "app.openBook",
            description = "open by id",
            parameters = listOf(
                ToolParameterSpec("bookId", ToolValueType.STRING, required = true),
            ),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T1,
        ) { _, _ ->
            secondExecutions++
            AppToolResult(
                message = "已打开",
                egressTier = EgressTier.T1,
                uiIntent = UiIntent.OpenBook("b1"),
            )
        }
        val events = run(
            decisions = listOf(
                AgentDecision.ToolRequest("c1", "app.openBookByTitle", mapOf("query" to "活着")),
                AgentDecision.ToolRequest("c2", "app.openBook", mapOf("bookId" to "b1")),
                AgentDecision.Final("已打开"),
            ),
            tools = listOf(openByTitle, openById),
        )

        assertEquals(1, firstExecutions)
        assertEquals(0, secondExecutions)
        assertEquals(1, events.count { it is AppAgentEvent.ToolRequested })
        assertEquals(1, events.count { it is AppAgentEvent.ToolCompleted })
        assertEquals(0, events.count { it is AppAgentEvent.ToolDenied })
    }

    @Test
    fun duplicateRetryKeepsOriginalToolFailure() = runBlocking {
        val tool = AppToolDefinition(
            name = "book.ask",
            description = "ask",
            parameters = emptyList(),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T2,
        ) { _, _ ->
            throw AppToolException("NO_READ_PROGRESS", "这本书还没有阅读进度")
        }
        val events = run(
            decisions = List(5) { index ->
                AgentDecision.ToolRequest("c$index", "book.ask", emptyMap())
            },
            tools = listOf(tool),
        )

        assertEquals("这本书还没有阅读进度", (events.last() as AppAgentEvent.Failed).message)
    }

    @Test
    fun incompleteBookKnowledgeCannotLoseSourceWarningInFinalAnswer() = runBlocking {
        val tool = AppToolDefinition(
            name = "book.ask",
            description = "ask",
            parameters = emptyList(),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T2,
        ) { _, _ ->
            AppToolResult(
                message = "《天龙八部》主要写北宋时期江湖恩怨。",
                data = mapOf("allowModelSupplement" to true),
                egressTier = EgressTier.T2,
            )
        }
        val events = run(
            decisions = listOf(
                AgentDecision.ToolRequest("c1", "book.ask", emptyMap()),
                AgentDecision.Final("《天龙八部》主要写北宋时期江湖恩怨。"),
            ),
            tools = listOf(tool),
            question = "《天龙八部》讲了什么",
        )

        val answer = (events.last() as AppAgentEvent.Answer).markdown
        assertTrue(answer.contains("【来源说明】"))
        assertTrue(answer.contains("不能全部视为书内证据"))
    }

    @Test
    fun safeMutationWaitsForConfirmationThenExecutesAndOffersUndo() = runBlocking {
        var executed = 0
        var undone = 0
        val tool = AppToolDefinition(
            name = "app.setReaderStyle",
            description = "style",
            parameters = emptyList(),
            risk = ToolRisk.SAFE_MUTATION,
            egressTier = EgressTier.T0,
            approvalSummary = { "是否把字号调大？" },
        ) { _, _ ->
            executed++
            AppToolResult(
                message = "已调大字号",
                egressTier = EgressTier.T0,
                changedState = true,
                undo = AppUndoToken("u1", "撤销字号修改") {
                    undone++
                    "已恢复字号"
                },
            )
        }
        val protocol = FakeProtocol(
            listOf(
                AgentDecision.ToolRequest("c1", "app.setReaderStyle", emptyMap()),
                AgentDecision.Final("字号已调整"),
            ),
        )
        val agent = runner(protocol, listOf(tool))

        val first = agent.run(
            question = "把字号调大一点",
            generator = FakeGenerator(),
            chatId = "chat",
        ).toList()
        assertEquals(0, executed)
        assertTrue("expected approval, events=$first", first.any { it is AppAgentEvent.ApprovalRequired })
        val approval = first.filterIsInstance<AppAgentEvent.ApprovalRequired>().single()
        assertEquals("是否把字号调大？", approval.message)

        val second = agent.confirm(approval.pending, FakeGenerator()).toList()
        assertEquals(1, executed)
        assertEquals("字号已调整", (second.last() as AppAgentEvent.Answer).markdown)
        val completed = second.filterIsInstance<AppAgentEvent.ToolCompleted>().single()
        completed.undo!!.undo()
        assertEquals(1, undone)
    }

    private suspend fun run(
        decisions: List<AgentDecision>,
        tools: List<AppToolDefinition>,
        navigation: AppNavigationBus = AppNavigationBus(),
        question: String = "test",
    ): List<AppAgentEvent> {
        return runner(FakeProtocol(decisions), tools, navigation)
            .run(question, FakeGenerator(), "chat")
            .toList()
    }

    private fun runner(
        protocol: AgentProtocol,
        tools: List<AppToolDefinition>,
        navigation: AppNavigationBus = AppNavigationBus(),
    ): AppAgentRunner = AppAgentRunner(
        registry = AppToolRegistry(tools),
        protocol = protocol,
        gate = AiAccessGate(),
        navigation = navigation,
        sessionState = AppSessionState(),
        trust = SessionTrustStore(),
        bookPolicy = object : BookPolicySource {
            override fun policy(bookId: String): BookAiPolicy = BookAiPolicy.FOLLOW_GLOBAL
        },
    )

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
