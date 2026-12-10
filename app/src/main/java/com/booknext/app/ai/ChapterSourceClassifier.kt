package com.booknext.app.ai

/** 章节在书籍源文件中的用途。UNKNOWN 保守保留，避免误删可能的正文。 */
enum class KnowledgeChapterSourceKind {
    BODY,
    FRONT_MATTER,
    TITLE_PAGE,
    TOC,
    COPYRIGHT,
    EXTRA,
    UNKNOWN,
}

data class ChapterSourceClassification(
    val kind: KnowledgeChapterSourceKind,
    val confidence: String,
    val reason: String,
)

/**
 * 只识别高确定性的前置页和附加内容。
 *
 * 当前很多 EPUB 的阅读顺序比逻辑章节目录多出内容，例如书名页、目录、出版说明和附录。
 * 本章节分类不改变阅读顺序，只供知识库决定哪些章节进入正文 passage 索引。
 */
object ChapterSourceClassifier {
    private val chapterTitle = Regex(
        """^(第\s*[〇一二三四五六七八九十百千万零0-9０-９]+\s*[章节卷回篇集部]|""" +
            """Chapter\s+\d+|Part\s+\d+|卷\s*[〇一二三四五六七八九十百千万零0-9]+|""" +
            """序章|终章|尾声|楔子|番外).*""",
        RegexOption.IGNORE_CASE,
    )

    fun classify(chapter: BookChapter): ChapterSourceClassification {
        val title = chapter.title.trim()
        val normalized = title.lowercase().replace(Regex("\\s+"), "")
        return when {
            normalized in setOf("cover", "封面", "前折页") ->
                result(KnowledgeChapterSourceKind.TITLE_PAGE, "high", "封面或前折页")
            normalized in setOf("titlepage", "书名页") ->
                result(KnowledgeChapterSourceKind.TITLE_PAGE, "high", "书名页")
            normalized in setOf("copyright", "版权", "版权页") ->
                result(KnowledgeChapterSourceKind.COPYRIGHT, "high", "版权页")
            normalized in setOf("contents", "contentspage", "目录", "目录页") ->
                result(KnowledgeChapterSourceKind.TOC, "high", "目录页")
            normalized in setOf("出版说明", "publishernotes") ->
                result(KnowledgeChapterSourceKind.FRONT_MATTER, "high", "出版说明")
            normalized.startsWith("附录") ||
                normalized in setOf("后记", "致谢", "acknowledgments", "references", "index") ->
                result(KnowledgeChapterSourceKind.EXTRA, "high", "附录、后记或参考文献")
            chapterTitle.matches(title) ->
                result(KnowledgeChapterSourceKind.BODY, "high", "章节标题")
            else ->
                result(KnowledgeChapterSourceKind.UNKNOWN, "low", "标题无法可靠分类")
        }
    }

    private fun result(
        kind: KnowledgeChapterSourceKind,
        confidence: String,
        reason: String,
    ) = ChapterSourceClassification(kind, confidence, reason)
}
