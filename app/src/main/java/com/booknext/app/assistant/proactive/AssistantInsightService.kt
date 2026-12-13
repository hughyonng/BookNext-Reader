package com.booknext.app.assistant.proactive

import com.booknext.app.data.repository.KnowledgeStatusService
import com.booknext.app.data.repository.LibraryQueryService
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AssistantInsightService @Inject constructor(
    private val library: LibraryQueryService,
    private val knowledge: KnowledgeStatusService,
) {
    suspend fun load(now: Long = System.currentTimeMillis()): List<AssistantInsight> {
        val activities = library.recentActivity(limit = 3)
        if (activities.isEmpty()) return emptyList()
        val knowledgeByBook = activities.mapNotNull { activity ->
            knowledge.status(activity.bookId)?.let { activity.bookId to it }
        }.toMap()
        return AssistantInsightPolicy.build(
            activities = activities,
            knowledge = knowledgeByBook,
            now = now,
        )
    }
}
