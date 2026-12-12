package com.booknext.app.ai

/**
 * 多证据题会连接多个章节。共享任一章节的题必须进入同一个 hold-out 组，避免同章泄漏。
 */
object KnowledgeQaChapterGroups {
    fun build(cases: List<KnowledgeQaCase>): List<KnowledgeQaChapterGroup> {
        if (cases.isEmpty()) return emptyList()
        val parent = cases.indices.toMutableList()

        fun find(value: Int): Int {
            var current = value
            while (parent[current] != current) {
                parent[current] = parent[parent[current]]
                current = parent[current]
            }
            return current
        }

        fun union(left: Int, right: Int) {
            val leftRoot = find(left)
            val rightRoot = find(right)
            if (leftRoot != rightRoot) parent[rightRoot] = leftRoot
        }

        val ownerByChapter = HashMap<KnowledgeQaChapterKey, Int>()
        cases.forEachIndexed { index, case ->
            case.chapterIndices.forEach { chapterIndex ->
                val key = KnowledgeQaChapterKey(case.bookLabel, chapterIndex)
                val owner = ownerByChapter[key]
                if (owner == null) {
                    ownerByChapter[key] = index
                } else {
                    union(index, owner)
                }
            }
        }

        return cases.indices
            .groupBy(::find)
            .values
            .map { indices ->
                val groupedCases = indices.map(cases::get)
                val caseIds = groupedCases.map { it.id }.toSortedSet()
                KnowledgeQaChapterGroup(
                    id = "chapter-group-${caseIds.first()}",
                    caseIds = caseIds,
                    chapterKeys = groupedCases
                        .flatMap { case ->
                            case.chapterIndices.map { chapterIndex ->
                                KnowledgeQaChapterKey(case.bookLabel, chapterIndex)
                            }
                        }
                        .toSet(),
                )
            }
            .sortedBy { it.id }
    }
}
