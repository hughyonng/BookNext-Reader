package com.booknext.app.assistant.proactive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantQuickPromptPolicyTest {
    @Test
    fun recentBookChangesQuickPromptsToReadingTasks() {
        val prompts = AssistantQuickPromptPolicy.build(
            listOf(insight(bookTitle = "活着")),
        )

        assertEquals(3, prompts.size)
        assertTrue(prompts.all { it.contains("《活着》") })
        assertTrue(prompts[1].contains("人物关系"))
    }

    @Test
    fun noRecentBookUsesBookshelfAndProgressPrompts() {
        val prompts = AssistantQuickPromptPolicy.build(emptyList())

        assertEquals(AssistantQuickPromptPolicy.fallback, prompts)
        assertTrue(prompts.any { it.contains("书架") })
        assertTrue(prompts.any { it.contains("最近读") })
        assertTrue(prompts.any { it.contains("知识库") })
    }

    private fun insight(bookTitle: String?) = AssistantInsight(
        id = "reading-continue:a",
        title = "接着上次读",
        message = "正文",
        bookId = "a",
        action = AssistantInsightAction.OPEN_BOOK,
        actionLabel = "继续阅读",
        bookTitle = bookTitle,
    )
}
