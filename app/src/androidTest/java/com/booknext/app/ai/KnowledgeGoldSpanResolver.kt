package com.booknext.app.ai

import com.booknext.app.data.repository.KnowledgePassageStoredHit

enum class GoldSpanStatus {
    UNIQUE,
    AMBIGUOUS_CHAPTER,
    MISSING,
    NOT_APPLICABLE,
}

data class GoldSpanResolution(
    val status: GoldSpanStatus,
    val chapterIndex: Int?,
    val start: Int?,
    val end: Int?,
    val anchor: String?,
    val occurrencesInChapter: Int,
    val matchingChaptersInBook: Int,
    val contexts: List<String> = emptyList(),
    val reason: String? = null,
) {
    val hasUsableSpan: Boolean
        get() = status == GoldSpanStatus.UNIQUE && start != null && end != null

    /** anchor 在全书跨章重复时只提示人工复核，不自动破坏章节内唯一 span。 */
    val needsManualReview: Boolean
        get() = hasUsableSpan && matchingChaptersInBook > 1
}

object KnowledgeGoldSpanResolver {
    fun resolve(
        query: GoldenQuery,
        chapters: List<BookChapter>,
    ): GoldSpanResolution {
        val expectedChapter = query.expectedChapter
        val anchor = query.goldAnchor
        if (expectedChapter == null || anchor.isNullOrBlank()) {
            return GoldSpanResolution(
                status = GoldSpanStatus.NOT_APPLICABLE,
                chapterIndex = expectedChapter,
                start = null,
                end = null,
                anchor = anchor,
                occurrencesInChapter = 0,
                matchingChaptersInBook = 0,
            )
        }
        val chapter = chapters.firstOrNull { it.index == expectedChapter }
            ?: return GoldSpanResolution(
                status = GoldSpanStatus.MISSING,
                chapterIndex = expectedChapter,
                start = null,
                end = null,
                anchor = anchor,
                occurrencesInChapter = 0,
                matchingChaptersInBook = countChapters(chapters, anchor),
                contexts = emptyList(),
                reason = "expected chapter not found",
            )
        val offsets = occurrences(chapter.text, anchor)
        val matchingChapters = countChapters(chapters, anchor)
        return when {
            offsets.isEmpty() -> GoldSpanResolution(
                status = GoldSpanStatus.MISSING,
                chapterIndex = expectedChapter,
                start = null,
                end = null,
                anchor = anchor,
                occurrencesInChapter = 0,
                matchingChaptersInBook = matchingChapters,
                contexts = emptyList(),
                reason = "gold anchor not found in expected chapter",
            )

            offsets.size > 1 -> GoldSpanResolution(
                status = GoldSpanStatus.AMBIGUOUS_CHAPTER,
                chapterIndex = expectedChapter,
                start = offsets.first(),
                end = offsets.first() + anchor.length,
                anchor = anchor,
                occurrencesInChapter = offsets.size,
                matchingChaptersInBook = matchingChapters,
                contexts = offsets.map { contextAt(chapter.text, it, anchor.length) },
                reason = "gold anchor occurs more than once in expected chapter",
            )

            else -> GoldSpanResolution(
                status = GoldSpanStatus.UNIQUE,
                chapterIndex = expectedChapter,
                start = offsets.single(),
                end = offsets.single() + anchor.length,
                anchor = anchor,
                occurrencesInChapter = 1,
                matchingChaptersInBook = matchingChapters,
                contexts = listOf(contextAt(chapter.text, offsets.single(), anchor.length)),
            )
        }
    }

    fun rankOfSpan(
        hits: List<KnowledgePassageStoredHit>,
        gold: GoldSpanResolution,
    ): Int {
        if (!gold.hasUsableSpan) return 0
        val index = hits.indexOfFirst { hit ->
            hit.chapterIndex == gold.chapterIndex && overlapLength(hit, gold) > 0
        }
        return if (index >= 0) index + 1 else 0
    }

    fun bestSpanCoverage(
        hits: List<KnowledgePassageStoredHit>,
        gold: GoldSpanResolution,
    ): Double {
        if (!gold.hasUsableSpan) return 0.0
        val spanLength = (gold.end!! - gold.start!!).coerceAtLeast(1)
        return hits.maxOfOrNull { hit ->
            (overlapLength(hit, gold).toDouble() / spanLength).coerceIn(0.0, 1.0)
        } ?: 0.0
    }

    private fun overlapLength(hit: KnowledgePassageStoredHit, gold: GoldSpanResolution): Int {
        val goldStart = gold.start ?: return 0
        val goldEnd = gold.end ?: return 0
        val start = maxOf(hit.charStart, goldStart)
        val end = minOf(hit.charEnd, goldEnd)
        return (end - start).coerceAtLeast(0)
    }

    private fun countChapters(chapters: List<BookChapter>, anchor: String): Int =
        chapters.count { it.text.contains(anchor) }

    private fun occurrences(text: String, needle: String): List<Int> {
        if (needle.isEmpty()) return emptyList()
        val result = ArrayList<Int>()
        var cursor = 0
        while (cursor <= text.length - needle.length) {
            val index = text.indexOf(needle, cursor)
            if (index < 0) break
            result += index
            cursor = index + needle.length
        }
        return result
    }

    private fun contextAt(
        text: String,
        start: Int,
        length: Int,
        radius: Int = 36,
    ): String {
        val contextStart = (start - radius).coerceAtLeast(0)
        val contextEnd = (start + length + radius).coerceAtMost(text.length)
        return text.substring(contextStart, contextEnd)
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
    }
}
