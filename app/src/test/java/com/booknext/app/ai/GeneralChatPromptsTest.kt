package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeneralChatPromptsTest {
    @Test fun includesRecentHistoryAndCurrentQuestion() {
        val messages = GeneralChatPrompts.messages(
            history = listOf("上一问" to "上一答"),
            question = "继续解释",
        )

        assertEquals("system", messages.first().role)
        assertEquals("上一问", messages[1].content)
        assertEquals("上一答", messages[2].content)
        assertEquals("继续解释", messages.last().content)
    }

    @Test fun staysBookAgnostic() {
        val system = GeneralChatPrompts.messages(emptyList(), "你好").first().content

        assertFalse(system.contains("这本书"))
        assertFalse(system.contains("防剧透"))
        assertTrue(system.contains("通用 AI 助手"))
    }
}
