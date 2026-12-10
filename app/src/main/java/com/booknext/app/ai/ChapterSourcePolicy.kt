package com.booknext.app.ai

data class ChapterSourceSelection(
    val indexableChapters: List<BookChapter>,
    val excludedChapterIndices: Set<Int>,
)

/** 非正文来源过滤策略；无法可靠分类的章节继续作为正文候选保留。 */
object ChapterSourcePolicy {
    fun isKnowledgeIndexable(kind: KnowledgeChapterSourceKind): Boolean =
        kind == KnowledgeChapterSourceKind.BODY || kind == KnowledgeChapterSourceKind.UNKNOWN

    fun select(chapters: List<BookChapter>): ChapterSourceSelection {
        val indexable = chapters.filter { isKnowledgeIndexable(ChapterSourceClassifier.classify(it).kind) }
        if (indexable.isEmpty()) {
            return ChapterSourceSelection(chapters, emptySet())
        }
        val indexableIndices = indexable.map { it.index }.toSet()
        return ChapterSourceSelection(
            indexableChapters = indexable,
            excludedChapterIndices = chapters.filterNot { it.index in indexableIndices }.map { it.index }.toSet(),
        )
    }
}
