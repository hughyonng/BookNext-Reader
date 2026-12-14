package com.booknext.app.assistant.prompt

import com.booknext.app.assistant.runtime.AppSessionSnapshot
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPromptsTest {
    @Test
    fun bothProtocolsTellAssistantToSupplementIncompleteKnowledgeWithoutRefusing() {
        listOf(
            AgentPrompts.messages(emptyList(), AppSessionSnapshot(), emptyList(), "天龙八部讲了什么"),
            AgentPrompts.nativeMessages(emptyList(), AppSessionSnapshot(), emptyList(), "天龙八部讲了什么"),
        ).forEach { messages ->
            val system = messages.first().content
            assertTrue(system.contains("不要把整本书的问题直接拒绝"))
            assertTrue(system.contains("【来自知识库】"))
            assertTrue(system.contains("【来自通用模型补充（非知识库）】"))
            assertTrue(system.contains("不得在没有联网工具结果时声称已经联网搜索"))
        }
    }
}
