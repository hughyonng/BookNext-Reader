package com.booknext.app.domain.bookqa

import com.booknext.app.ai.MiniJson
import com.booknext.app.ai.ReadPos
import com.booknext.app.data.local.db.ChapterIdentityEntity


/**
 * Resolves the largest chapter the background assistant may read.
 * Only fully visible chapters are eligible for whole-chapter knowledge.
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
        if (!guardEnabled || isFinished) return identities.maxOfOrNull { it.chapterIndex } ?: (totalChapters - 1)
        return position(progressJson, identities)?.chapter ?: -1
    }

    fun position(progressJson: String, identities: List<ChapterIdentityEntity>): ReadPos? {
        val ordered = identities.sortedBy { it.chapterIndex }
        val locator = MiniJson.parseOrNull(progressJson)
        val href = MiniJson.str(MiniJson.path(locator, "href")).orEmpty()
        val key = normalizeHref(href)
        if (key.isBlank()) return null
        // With repeated hrefs only the chapters before the earliest match are safe.
        val matches = ordered.filter { normalizeHref(it.sourceHref) == key }
        val current = matches.firstOrNull() ?: return null
        val fraction = (MiniJson.path(locator, "locations", "progression") as? Number)?.toDouble()
        if (matches.size == 1 && fraction != null && fraction > 0 && fraction <= 1) {
            return ReadPos(current.chapterIndex, fraction)
        }
        return ordered.lastOrNull { it.chapterIndex < current.chapterIndex }?.let { ReadPos(it.chapterIndex, 1.0) }
    }

    private fun normalizeHref(value: String): String =
        value.trim()
            .substringBefore('#')
            .substringBefore('?')
            .trimStart('/')
}
