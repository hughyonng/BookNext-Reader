package com.booknext.app.assistant.runtime

import com.booknext.app.ai.access.EgressTier
import com.booknext.app.ai.access.ToolRisk
import com.booknext.app.assistant.tool.AppToolDefinition
import com.booknext.app.assistant.tool.AppToolResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalToolFacePolicyTest {
    private val names = listOf(
        "library.findBooks",
        "library.recentBooks",
        "app.openBookByTitle",
        "app.openBook",
        "book.ask",
        "library.setFavorite",
        "library.setCategory",
        "app.setReaderStyle",
        "knowledge.getStatus",
        "app.openKnowledge",
        "memory.rememberPreference",
        "app.openSettings",
    )
    private val tools = names.map(::tool)

    @Test
    fun cloudReceivesFullToolSet() {
        assertEquals(names, LocalToolFacePolicy.select(tools, false, "随便聊聊").map { it.name })
    }

    @Test
    fun localCoreIsSmallAndIncludesRequestedMutation() {
        val selected = LocalToolFacePolicy.select(
            tools,
            local = true,
            question = "把字号调大，并记住我喜欢大字号",
        )

        assertTrue(selected.size <= 8)
        assertTrue(selected.any { it.name == "app.setReaderStyle" })
        assertTrue(selected.any { it.name == "memory.rememberPreference" })
        assertFalse(selected.any { it.name == "library.setCategory" })
    }

    @Test
    fun localKnowledgeQuestionAddsStatusTools() {
        val selected = LocalToolFacePolicy.select(tools, true, "看看知识库建到哪了")

        assertTrue(selected.any { it.name == "knowledge.getStatus" })
        assertTrue(selected.any { it.name == "app.openKnowledge" })
        assertTrue(selected.size <= 8)
    }

    private fun tool(name: String) = AppToolDefinition(
        name = name,
        description = name,
        parameters = emptyList(),
        risk = ToolRisk.READ_ONLY,
        egressTier = EgressTier.T0,
    ) { _, _ -> AppToolResult(egressTier = EgressTier.T0) }
}
