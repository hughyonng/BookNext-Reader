package com.booknext.app.assistant.proactive

import com.booknext.app.data.local.db.KnowledgeBuildStatus
import com.booknext.app.data.repository.BookActivity
import com.booknext.app.data.repository.KnowledgeStatusSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantInsightPolicyTest {
    private val day = 24L * 60L * 60L * 1000L

    @Test
    fun activeKnowledgeBuildOutranksStaleReading() {
        val now = 10 * day
        val activities = listOf(activity("a", "甲书", lastReadAt = now - 8 * day))
        val insights = AssistantInsightPolicy.build(
            activities = activities,
            knowledge = mapOf(
                "a" to knowledge(
                    bookId = "a",
                    status = KnowledgeBuildStatus.RUNNING,
                    done = 12,
                    total = 30,
                ),
            ),
            now = now,
        )

        assertEquals(1, insights.size)
        assertEquals("知识库正在整理", insights.single().title)
        assertEquals(AssistantInsightAction.OPEN_KNOWLEDGE, insights.single().action)
    }

    @Test
    fun staleUnfinishedBookProducesContinueAction() {
        val now = 10 * day
        val insights = AssistantInsightPolicy.build(
            activities = listOf(activity("a", "甲书", percent = 0.42f, lastReadAt = now - 4 * day)),
            knowledge = emptyMap(),
            now = now,
        )

        assertEquals("继续上次的阅读", insights.single().title)
        assertTrue(insights.single().message.contains("42%"))
        assertTrue(insights.single().message.contains("4 天前"))
        assertTrue(insights.single().followUpQuestion.orEmpty().contains("回顾《甲书》"))
        assertEquals(AssistantInsightAction.OPEN_BOOK, insights.single().action)
    }

    @Test
    fun readyKnowledgeBeatsGenericContinueForTheSameBook() {
        val now = 10 * day
        val insights = AssistantInsightPolicy.build(
            activities = listOf(activity("a", "甲书", percent = 0.72f, lastReadAt = now - day)),
            knowledge = mapOf(
                "a" to knowledge(
                    bookId = "a",
                    status = KnowledgeBuildStatus.COMPLETED,
                    done = 20,
                    total = 20,
                ),
            ),
            now = now,
        )

        assertEquals(1, insights.size)
        assertEquals("这本书可以问得更深了", insights.single().title)
        assertEquals(AssistantInsightAction.OPEN_KNOWLEDGE, insights.single().action)
        assertTrue(insights.single().followUpQuestion.orEmpty().contains("主要人物关系"))
    }

    @Test
    fun recentReadingFallsBackToContinueWithoutFabricatedContent() {
        val now = 10 * day
        val insights = AssistantInsightPolicy.build(
            activities = listOf(activity("a", "甲书", percent = 0.18f, lastReadAt = now - day)),
            knowledge = emptyMap(),
            now = now,
        )

        assertEquals("接着上次读", insights.single().title)
        assertEquals("《甲书》已读到 18%。", insights.single().message)
    }

    @Test
    fun noReadingHistoryProducesNoCard() {
        assertTrue(
            AssistantInsightPolicy.build(
                activities = emptyList(),
                knowledge = emptyMap(),
                now = 10 * day,
            ).isEmpty(),
        )
    }

    private fun activity(
        id: String,
        title: String,
        percent: Float = 0.3f,
        lastReadAt: Long,
        finished: Boolean = false,
    ) = BookActivity(
        bookId = id,
        title = title,
        author = "",
        readingPercent = percent,
        lastReadAt = lastReadAt,
        totalReadingSeconds = 0L,
        finished = finished,
    )

    private fun knowledge(
        bookId: String,
        status: String,
        done: Int,
        total: Int,
    ) = KnowledgeStatusSummary(
        bookId = bookId,
        status = status,
        doneChapters = done,
        totalChapters = total,
        failedChapters = 0,
        sourceMissingChapters = 0,
        currentChapterIndex = done,
        activeModel = "test",
        lastError = null,
    )
}
