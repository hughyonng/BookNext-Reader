package com.booknext.app.ui.knowledge

/**
 * 知识库进度以正文身份总数为准。原始章节表可能包含封面、目录或附录，
 * 且未进入正文身份映射，不能拿来扩大已完成正文的分母。
 */
internal fun knowledgeBodyChapterTotal(
    persistedTotal: Int?,
    rawChapterCount: Int,
): Int = persistedTotal?.takeIf { it > 0 } ?: rawChapterCount
