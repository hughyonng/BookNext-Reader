package com.booknext.app.assistant.proactive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantReminderPolicyTest {
    private val now = 10L * 24L * 60L * 60L * 1000L

    @Test
    fun genericContinueInsightDoesNotCreateNotification() {
        val insight = insight("reading-continue:a")

        assertEquals(null, AssistantReminderPolicy.candidate(listOf(insight)))
    }

    @Test
    fun staleReadingIsNotified() {
        val insight = insight("reading-stale:a")

        assertEquals(insight, AssistantReminderPolicy.candidate(listOf(insight("reading-continue:b"), insight)))
        assertTrue(AssistantReminderPolicy.shouldNotify(insight, "", 0L, now))
    }

    @Test
    fun sameInsightUsesSevenDayCooldown() {
        val insight = insight("knowledge-ready:a")

        assertFalse(
            AssistantReminderPolicy.shouldNotify(
                candidate = insight,
                lastInsightId = insight.id,
                lastNotifiedAt = now - 6L * 24L * 60L * 60L * 1000L,
                now = now,
            ),
        )
        assertTrue(
            AssistantReminderPolicy.shouldNotify(
                candidate = insight,
                lastInsightId = insight.id,
                lastNotifiedAt = now - 7L * 24L * 60L * 60L * 1000L,
                now = now,
            ),
        )
    }

    @Test
    fun changedInsightCanNotifyImmediately() {
        assertTrue(
            AssistantReminderPolicy.shouldNotify(
                candidate = insight("knowledge-building:a"),
                lastInsightId = "reading-stale:a",
                lastNotifiedAt = now - 1_000L,
                now = now,
            ),
        )
    }

    private fun insight(id: String) = AssistantInsight(
        id = id,
        title = "提醒",
        message = "正文",
        bookId = "a",
        action = AssistantInsightAction.OPEN_BOOK,
        actionLabel = "打开",
    )
}
