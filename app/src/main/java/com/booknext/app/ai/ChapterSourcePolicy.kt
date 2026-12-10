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

    /**
     * 源文件缺章只指两个可入库章节之间的内部缺口。
     * 首个可入库章节之前、以及末章之后的前后置页属于主动排除，不算缺章。
     */
    fun missingChapterIndices(
        indexableChapterIndices: Collection<Int>,
        excludedChapterIndices: Set<Int>,
    ): Set<Int> {
        if (indexableChapterIndices.isEmpty()) return emptySet()
        val present = indexableChapterIndices.toSet() + excludedChapterIndices
        var first = Int.MAX_VALUE
        var last = Int.MIN_VALUE
        indexableChapterIndices.forEach {
            first = minOf(first, it)
            last = maxOf(last, it)
        }
        return (first..last).filterTo(linkedSetOf()) { it !in present }
    }
}
