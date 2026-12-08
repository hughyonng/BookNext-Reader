package com.booknext.app.data.repository

/**
 * 所有知识读取的唯一访问边界。阅读位置之后的内容不得出现在任何问答材料中。
 */
data class KnowledgeAccessScope(
    val bookId: String,
    val maxVisibleChapterIndex: Int,
    val guardEnabled: Boolean = true,
    val knowledgeRevision: Long = 0L,
    /** 问答默认只读可核验的显式事实；纠错界面可显式打开以查看待治理内容。 */
    val includeLowTrust: Boolean = false,
) {
    init {
        require(bookId.isNotBlank()) { "bookId must not be blank" }
        require(maxVisibleChapterIndex >= 0) { "maxVisibleChapterIndex must be >= 0" }
    }

    fun allows(chapterIndex: Int): Boolean =
        !guardEnabled || chapterIndex <= maxVisibleChapterIndex
}
