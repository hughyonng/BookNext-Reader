package com.booknext.app.ai

import com.booknext.app.ai.access.EgressTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatToolTimelineTest {
    @Test
    fun oldChatJsonStillLoadsWithEmptyToolTimeline() {
        val raw = """
            [{
              "id":"old-chat",
              "title":"旧对话",
              "updatedAt":1,
              "kind":"general",
              "turns":[{"q":"你好","a":"你好呀"}]
            }]
        """.trimIndent()

        val chat = AiChats.decode(raw).single()

        assertEquals("旧对话", chat.title)
        assertEquals(EgressTier.T0, chat.maxEgressTier)
        assertTrue(chat.turns.single().toolTimeline.isEmpty())
    }

    @Test
    fun toolTimelineAndEgressTierRoundTrip() {
        val original = SavedChat(
            id = "chat-1",
            title = "找书",
            turns = listOf(
                ChatTurn(
                    question = "找天龙",
                    answer = "找到了",
                    engine = "测试模型",
                    toolTimeline = listOf(
                        ChatToolEvent(
                            callId = "call-1",
                            name = "library.findBooks",
                            status = ChatToolStatus.COMPLETED,
                            message = "找到 1 本候选",
                            target = "query=天龙",
                            candidates = listOf(
                                ChatToolCandidate("book-1", "天龙八部", "金庸"),
                            ),
                        ),
                    ),
                ),
            ),
            updatedAt = 42L,
            kind = ChatKind.GENERAL,
            maxEgressTier = EgressTier.T2,
        )

        val restored = AiChats.decode(AiChats.encode(listOf(original))).single()
        val event = restored.turns.single().toolTimeline.single()

        assertEquals(EgressTier.T2, restored.maxEgressTier)
        assertEquals("call-1", event.callId)
        assertEquals(ChatToolStatus.COMPLETED, event.status)
        assertEquals("天龙八部", event.candidates.single().title)
    }

    @Test
    fun timelineUpsertKeepsOneRowPerCallId() {
        val requested = ChatToolEvent("c1", "app.openBook", ChatToolStatus.REQUESTED)
        val completed = requested.copy(status = ChatToolStatus.COMPLETED, message = "已打开")

        val result = ChatToolTimeline.upsert(
            ChatToolTimeline.upsert(emptyList(), requested),
            completed,
        )

        assertEquals(1, result.size)
        assertEquals(ChatToolStatus.COMPLETED, result.single().status)
    }

    @Test
    fun reusedCallIdDoesNotOverwriteCompletedResult() {
        val completed = ChatToolEvent(
            "c1",
            "app.openBook",
            ChatToolStatus.COMPLETED,
            message = "已打开",
        )
        val duplicate = ChatToolEvent(
            "c1",
            "app.openBook",
            ChatToolStatus.DENIED,
            message = "重复请求",
        )

        val result = ChatToolTimeline.upsert(listOf(completed), duplicate)

        assertEquals(2, result.size)
        assertEquals(ChatToolStatus.COMPLETED, result[0].status)
        assertEquals(ChatToolStatus.DENIED, result[1].status)
        assertTrue(result[1].callId.startsWith("c1#"))
    }

    @Test
    fun targetAndCandidatesAreReducedToSafeUiData() {
        assertEquals(
            "query=天龙",
            ChatToolTimeline.targetFor(mapOf("query" to "天龙", "bookId" to "b1")),
        )
        val candidates = ChatToolTimeline.candidatesFrom(
            mapOf(
                "books" to listOf(
                    mapOf("bookId" to "b1", "title" to "天龙八部", "author" to "金庸"),
                    mapOf("bookId" to "b2", "title" to "重复", "author" to ""),
                    mapOf("bookId" to "b2", "title" to "重复", "author" to ""),
                ),
            ),
        )

        assertEquals(listOf("b1", "b2"), candidates.map { it.bookId })
    }
}
