package com.booknext.app.assistant.proactive

object AssistantReminderPolicy {
    private const val COOLDOWN_MS = 7L * 24L * 60L * 60L * 1000L

    fun candidate(insights: List<AssistantInsight>): AssistantInsight? =
        insights.firstOrNull { insight ->
            insight.id.startsWith("knowledge-building:") ||
                insight.id.startsWith("reading-stale:") ||
                insight.id.startsWith("knowledge-ready:")
        }

    fun shouldNotify(
        candidate: AssistantInsight?,
        lastInsightId: String,
        lastNotifiedAt: Long,
        now: Long,
    ): Boolean {
        if (candidate == null) return false
        if (candidate.id != lastInsightId) return true
        return now - lastNotifiedAt >= COOLDOWN_MS
    }
}
