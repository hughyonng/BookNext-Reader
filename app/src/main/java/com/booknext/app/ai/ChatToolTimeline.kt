package com.booknext.app.ai

enum class ChatToolStatus(val key: String) {
    REQUESTED("requested"),
    COMPLETED("completed"),
    DENIED("denied"),
    APPROVAL_REQUIRED("approval_required"),
    FAILED("failed"),
    CANCELLED("cancelled"),
    ;

    companion object {
        fun of(value: String?): ChatToolStatus =
            entries.firstOrNull { it.key == value } ?: FAILED
    }
}

data class ChatToolCandidate(
    val bookId: String,
    val title: String = "",
    val author: String = "",
)

/**
 * One durable tool timeline item. Only a short target summary is persisted; raw
 * tool arguments and book text stay out of the chat JSON.
 */
data class ChatToolEvent(
    val callId: String,
    val name: String,
    val status: ChatToolStatus,
    val message: String = "",
    val target: String = "",
    val before: String = "",
    val after: String = "",
    val candidates: List<ChatToolCandidate> = emptyList(),
)

object ChatToolTimeline {
    fun upsert(
        current: List<ChatToolEvent>,
        event: ChatToolEvent,
    ): List<ChatToolEvent> {
        val index = current.indexOfFirst { it.callId == event.callId }
        if (index < 0) return current + event
        val existing = current[index]
        val terminal = setOf(
            ChatToolStatus.COMPLETED,
            ChatToolStatus.DENIED,
            ChatToolStatus.FAILED,
            ChatToolStatus.CANCELLED,
        )
        if (event.status == ChatToolStatus.REQUESTED && existing.status in terminal) {
            var suffix = 2
            var nextId = event.callId + "#" + suffix
            while (current.any { it.callId == nextId }) {
                suffix++
                nextId = event.callId + "#" + suffix
            }
            return current + event.copy(callId = nextId)
        }
        if (existing.status in terminal && event.status != existing.status) {
            var suffix = 2
            var nextId = event.callId + "#" + suffix
            while (current.any { it.callId == nextId }) {
                suffix++
                nextId = event.callId + "#" + suffix
            }
            return current + event.copy(callId = nextId)
        }
        return current.toMutableList().also { it[index] = event }
    }

    fun targetFor(arguments: Map<String, Any?>): String {
        val preferred = listOf("query", "bookTitle", "title", "section", "bookId", "limit")
        preferred.forEach { key ->
            val value = arguments[key] ?: return@forEach
            val text = MiniJson.write(value).trim('"')
            if (text.isNotBlank() && text != "null") return "$key=$text".take(120)
        }
        return ""
    }

    fun candidatesFrom(data: Map<String, Any?>): List<ChatToolCandidate> {
        val books = MiniJson.arr(data["books"]) ?: return emptyList()
        return books.mapNotNull { value ->
            val book = MiniJson.obj(value) ?: return@mapNotNull null
            val id = MiniJson.str(book["bookId"]) ?: return@mapNotNull null
            ChatToolCandidate(
                bookId = id,
                title = MiniJson.str(book["title"]).orEmpty(),
                author = MiniJson.str(book["author"]).orEmpty(),
            )
        }.distinctBy { it.bookId }.take(5)
    }

    fun encode(events: List<ChatToolEvent>): List<Map<String, Any?>> = events.map { event ->
        mapOf(
            "callId" to event.callId,
            "name" to event.name,
            "status" to event.status.key,
            "message" to event.message,
            "target" to event.target,
            "before" to event.before,
            "after" to event.after,
            "candidates" to event.candidates.map { candidate ->
                mapOf(
                    "bookId" to candidate.bookId,
                    "title" to candidate.title,
                    "author" to candidate.author,
                )
            },
        )
    }

    fun decode(values: List<Any?>): List<ChatToolEvent> = values.mapNotNull { value ->
        val map = MiniJson.obj(value) ?: return@mapNotNull null
        val callId = MiniJson.str(map["callId"]) ?: return@mapNotNull null
        val name = MiniJson.str(map["name"]) ?: return@mapNotNull null
        val candidates = (MiniJson.arr(map["candidates"]) ?: emptyList()).mapNotNull { candidateValue ->
            val candidate = MiniJson.obj(candidateValue) ?: return@mapNotNull null
            val bookId = MiniJson.str(candidate["bookId"]) ?: return@mapNotNull null
            ChatToolCandidate(
                bookId = bookId,
                title = MiniJson.str(candidate["title"]).orEmpty(),
                author = MiniJson.str(candidate["author"]).orEmpty(),
            )
        }
        ChatToolEvent(
            callId = callId,
            name = name,
            status = ChatToolStatus.of(MiniJson.str(map["status"])),
            message = MiniJson.str(map["message"]).orEmpty(),
            target = MiniJson.str(map["target"]).orEmpty(),
            before = MiniJson.str(map["before"]).orEmpty(),
            after = MiniJson.str(map["after"]).orEmpty(),
            candidates = candidates,
        )
    }
}
