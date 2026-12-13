package com.booknext.app.assistant.proactive

import com.booknext.app.data.local.db.KnowledgeBuildStatus
import com.booknext.app.data.repository.BookActivity
import com.booknext.app.data.repository.KnowledgeStatusSummary
import kotlin.math.max

/**
 * Builds small, deterministic suggestions from local reading state.
 *
 * This policy never invents content or asks a model to decide what the user should do.
 */
object AssistantInsightPolicy {
    private const val DAY_MS = 24L * 60L * 60L * 1000L

    fun build(
        activities: List<BookActivity>,
        knowledge: Map<String, KnowledgeStatusSummary>,
        now: Long,
        limit: Int = 2,
    ): List<AssistantInsight> {
        if (activities.isEmpty() || limit <= 0) return emptyList()

        val result = mutableListOf<AssistantInsight>()
        fun add(insight: AssistantInsight) {
            if (result.none { it.bookId == insight.bookId }) result += insight
        }
        val activeKnowledgeBook = activities.firstOrNull { activity ->
            knowledge[activity.bookId]?.status in ACTIVE_BUILD_STATUSES
        }
        if (activeKnowledgeBook != null) {
            val status = knowledge.getValue(activeKnowledgeBook.bookId)
            add(AssistantInsight(
                id = "knowledge-building:${activeKnowledgeBook.bookId}",
                title = "知识库正在整理",
                message = buildString {
                    append("《")
                    append(activeKnowledgeBook.title)
                    append("》已完成 ")
                    append(status.doneChapters)
                    append("/")
                    append(status.totalChapters)
                    append(" 章，整理好后再问书会更完整。")
                },
                bookId = activeKnowledgeBook.bookId,
                action = AssistantInsightAction.OPEN_KNOWLEDGE,
                actionLabel = "查看进度",
                bookTitle = activeKnowledgeBook.title,
            ))
        }

        val stale = activities.firstOrNull { activity ->
            !activity.finished &&
                activity.lastReadAt > 0 &&
                daysSince(activity.lastReadAt, now) >= 3
        }
        if (stale != null) {
            val days = daysSince(stale.lastReadAt, now)
            add(AssistantInsight(
                id = "reading-stale:${stale.bookId}",
                title = if (days >= 7) "好久没继续读了" else "继续上次的阅读",
                message = "《${stale.title}》已读到 ${percent(stale.readingPercent)}%，上次阅读是 $days 天前。",
                bookId = stale.bookId,
                action = AssistantInsightAction.OPEN_BOOK,
                actionLabel = "继续阅读",
                bookTitle = stale.title,
                followUpQuestion = "帮我回顾《${stale.title}》到目前为止的主要情节和人物。",
            ))
        }

        val readyKnowledge = activities.firstOrNull { activity ->
            knowledge[activity.bookId]?.ready == true
        }
        if (readyKnowledge != null) {
            val status = knowledge.getValue(readyKnowledge.bookId)
            add(AssistantInsight(
                id = "knowledge-ready:${readyKnowledge.bookId}",
                title = "这本书可以问得更深了",
                message = "《${readyKnowledge.title}》的知识库已完成 ${status.totalChapters} 章，可以继续问人物、情节或前情。",
                bookId = readyKnowledge.bookId,
                action = AssistantInsightAction.OPEN_KNOWLEDGE,
                actionLabel = "查看知识库",
                bookTitle = readyKnowledge.title,
                followUpQuestion = "请根据《${readyKnowledge.title}》的已读内容和知识库，简要介绍主要人物关系。",
            ))
        }

        val unfinished = activities.firstOrNull { !it.finished && it.readingPercent > 0f }
        if (unfinished != null) {
            add(AssistantInsight(
                id = "reading-continue:${unfinished.bookId}",
                title = "接着上次读",
                message = "《${unfinished.title}》已读到 ${percent(unfinished.readingPercent)}%。",
                bookId = unfinished.bookId,
                action = AssistantInsightAction.OPEN_BOOK,
                actionLabel = "继续阅读",
                bookTitle = unfinished.title,
            ))
        }

        return result
            .distinctBy { it.id }
            .take(limit.coerceIn(1, 2))
    }

    private fun daysSince(timestamp: Long, now: Long): Int =
        max(0L, (now - timestamp) / DAY_MS).toInt()

    private fun percent(value: Float): Int =
        (value.coerceIn(0f, 1f) * 100).toInt()

    private val ACTIVE_BUILD_STATUSES = setOf(
        KnowledgeBuildStatus.RUNNING,
        KnowledgeBuildStatus.RETRY_WAIT,
    )
}
