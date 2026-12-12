package com.booknext.app.ai

/** 证明模型确实读到了当前正文分节末尾，而不只是闭合了 XML 标签。 */
object KnowledgeChapterCoveragePolicy {
    private const val MIN_TAIL_RATIO = 0.65
    private const val SHORT_CHAPTER_CHARS = 200

    fun isCoveredToEnd(source: String, endAnchor: String): Boolean {
        if (source.isBlank() || endAnchor.isBlank()) return false
        val match = KnowledgeEvidenceMatcher.verifyStrict(source, endAnchor)
        if (!match.found || match.normalizedQuote.isBlank()) return false
        if (source.length <= SHORT_CHAPTER_CHARS) return true
        val lastIndex = match.normalizedSource.lastIndexOf(match.normalizedQuote)
        if (lastIndex < 0 || match.normalizedSource.isEmpty()) return false
        return lastIndex.toDouble() / match.normalizedSource.length >= MIN_TAIL_RATIO
    }
}
