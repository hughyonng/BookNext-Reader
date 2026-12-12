package com.booknext.app.ai

data class KnowledgeTextRange(
    val start: Int,
    val end: Int,
) {
    init {
        require(start >= 0) { "start must be >= 0" }
        require(end >= start) { "end must be >= start" }
    }

    val length: Int get() = end - start
}

enum class KnowledgeQuoteLocationStatus {
    UNIQUE,
    AMBIGUOUS,
    MISSING,
}

data class KnowledgeQuoteLocation(
    val status: KnowledgeQuoteLocationStatus,
    val occurrences: List<KnowledgeTextRange>,
)

/**
 * 只做确定性的原文 quote 定位。证据回填和评测都不得在重复命中时静默选择第一处。
 */
object KnowledgeQuoteLocator {
    fun locate(
        text: String,
        quote: String,
    ): KnowledgeQuoteLocation {
        if (text.isEmpty() || quote.isEmpty()) {
            return KnowledgeQuoteLocation(KnowledgeQuoteLocationStatus.MISSING, emptyList())
        }
        val occurrences = buildList {
            var cursor = 0
            while (cursor <= text.length - quote.length) {
                val start = text.indexOf(quote, cursor)
                if (start < 0) break
                add(KnowledgeTextRange(start, start + quote.length))
                cursor = start + 1
            }
        }
        return when (occurrences.size) {
            0 -> KnowledgeQuoteLocation(KnowledgeQuoteLocationStatus.MISSING, emptyList())
            1 -> KnowledgeQuoteLocation(KnowledgeQuoteLocationStatus.UNIQUE, occurrences)
            else -> KnowledgeQuoteLocation(KnowledgeQuoteLocationStatus.AMBIGUOUS, occurrences)
        }
    }

    fun overlapLength(
        left: KnowledgeTextRange,
        right: KnowledgeTextRange,
    ): Int = (minOf(left.end, right.end) - maxOf(left.start, right.start)).coerceAtLeast(0)

    fun distance(
        left: KnowledgeTextRange,
        right: KnowledgeTextRange,
    ): Int {
        if (overlapLength(left, right) > 0) return 0
        return if (left.end <= right.start) {
            right.start - left.end
        } else {
            left.start - right.end
        }
    }
}
