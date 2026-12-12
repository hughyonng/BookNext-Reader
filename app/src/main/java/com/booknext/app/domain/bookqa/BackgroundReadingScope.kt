package com.booknext.app.domain.bookqa

import com.booknext.app.ai.MiniJson
import com.booknext.app.data.local.db.ChapterIdentityEntity
import kotlin.math.floor

/**
 * Resolves the largest chapter the background assistant may read.
 * Exact Readium href matches win; a coarse reading percentage is only a
 * conservative fallback when the identity map cannot resolve the locator.
 */
object BackgroundReadingScope {
    fun maxVisibleChapterIndex(
        progressJson: String,
        readingPercent: Float,
        isFinished: Boolean,
        totalChapters: Int,
        identities: List<ChapterIdentityEntity>,
        guardEnabled: Boolean,
    ): Int {
        if (totalChapters <= 0) return -1
        val last = totalChapters - 1
        if (!guardEnabled || isFinished) return last

        val href = MiniJson.str(
            MiniJson.path(MiniJson.parseOrNull(progressJson), "href"),
        ).orEmpty()
        if (href.isNotBlank()) {
            val normalizedHref = normalizeHref(href)
            identities.firstOrNull {
                normalizeHref(it.sourceHref) == normalizedHref
            }?.let { return it.chapterIndex.coerceIn(0, last) }
        }
        if (readingPercent <= 0f) return -1
        return floor(readingPercent.coerceIn(0f, 1f) * totalChapters)
            .toInt()
            .coerceIn(0, last)
    }

    private fun normalizeHref(value: String): String =
        value.trim()
            .substringBefore('#')
            .substringBefore('?')
            .trimStart('/')
}
