package com.booknext.app.data.repository

import com.booknext.app.data.local.db.BookEntity
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

data class BookBrief(
    val bookId: String,
    val title: String,
    val author: String,
    val category: String,
    val readingPercent: Float,
    val favorite: Boolean,
    val finished: Boolean,
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "bookId" to bookId,
        "title" to title,
        "author" to author,
        "category" to category,
        "readingPercent" to readingPercent,
        "favorite" to favorite,
        "finished" to finished,
    )
}

data class BookActivity(
    val bookId: String,
    val title: String,
    val author: String,
    val readingPercent: Float,
    val lastReadAt: Long,
    val totalReadingSeconds: Long,
    val finished: Boolean,
)

enum class BookShelfFilter {
    ALL,
    FAVORITE,
    FINISHED,
}

@Singleton
class LibraryQueryService @Inject constructor(
    private val books: BookRepository,
) {
    suspend fun find(
        query: String,
        filter: BookShelfFilter = BookShelfFilter.ALL,
        limit: Int = 5,
    ): List<BookBrief> {
        val needle = normalize(query)
        return books.observeAll().first()
            .asSequence()
            .filter {
                when (filter) {
                    BookShelfFilter.ALL -> true
                    BookShelfFilter.FAVORITE -> it.isFavorite
                    BookShelfFilter.FINISHED -> it.isFinished
                }
            }
            .mapNotNull { book ->
                val score = matchScore(book, needle) ?: return@mapNotNull null
                score to book
            }
            .sortedWith(
                compareByDescending<Pair<Int, BookEntity>> { it.first }
                    .thenByDescending { it.second.lastReadAt },
            )
            .take(limit.coerceIn(1, 5))
            .map { it.second.toBrief() }
            .toList()
    }

    suspend fun recent(limit: Int = 5): List<BookBrief> =
        books.observeRecentlyRead().first()
            .take(limit.coerceIn(1, 5))
            .map { it.toBrief() }

    suspend fun recentActivity(limit: Int = 3): List<BookActivity> =
        books.observeRecentlyRead().first()
            .take(limit.coerceIn(1, 5))
            .map { it.toActivity() }

    suspend fun progress(bookId: String): BookBrief? =
        books.getById(bookId)?.toBrief()

    private fun matchScore(book: BookEntity, needle: String): Int? {
        if (needle.isBlank()) return 1
        val title = normalize(book.title)
        val author = normalize(book.author)
        return when {
            title == needle -> 100
            title.startsWith(needle) -> 80
            needle in title -> 60
            author == needle -> 50
            needle in author -> 40
            else -> null
        }
    }

    companion object {
        fun normalize(value: String): String =
            value.lowercase()
                .replace(Regex("[\\s\\p{Punct}，。！？；：“”‘’（）《》【】…—]+"), "")
    }
}

private fun BookEntity.toBrief() = BookBrief(
    bookId = bookId,
    title = title,
    author = author,
    category = category,
    readingPercent = readingPercent,
    favorite = isFavorite,
    finished = isFinished,
)

private fun BookEntity.toActivity() = BookActivity(
    bookId = bookId,
    title = title,
    author = author,
    readingPercent = readingPercent,
    lastReadAt = lastReadAt,
    totalReadingSeconds = totalReadingSeconds,
    finished = isFinished,
)
