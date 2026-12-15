package com.booknext.app.ai

/** 章节在书籍源文件中的用途。UNKNOWN 保守保留，避免误删可能的正文。 */
enum class KnowledgeChapterSourceKind {
    BODY,
    FRONT_MATTER,
    TITLE_PAGE,
    TOC,
    COPYRIGHT,
    AWARD,
    ACKNOWLEDGMENT,
    REFERENCE,
    EXTRA,
    SOURCE_MISSING,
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
        val href = chapter.href.substringAfterLast('/').substringBefore('.').lowercase()
            .replace(Regex("[^a-z0-9\\p{L}]"), "")
        return when {
            normalized in setOf("cover", "封面", "前折页") ->
                result(KnowledgeChapterSourceKind.TITLE_PAGE, "high", "封面或前折页")
            normalized in setOf("titlepage", "书名页") ->
                result(KnowledgeChapterSourceKind.TITLE_PAGE, "high", "书名页")
            normalized in setOf("copyright", "版权", "版权页") ->
                result(KnowledgeChapterSourceKind.COPYRIGHT, "high", "版权页")
            normalized in setOf("contents", "contentspage", "目录", "目录页") ->
                result(KnowledgeChapterSourceKind.TOC, "high", "目录页")
            normalized in setOf("奖项", "获奖信息", "获奖情况", "awards", "award") ||
                normalized.contains("获奖") ->
                result(KnowledgeChapterSourceKind.AWARD, "high", "奖项页")
            normalized in setOf("致谢", "acknowledgments", "acknowledgements") ->
                result(KnowledgeChapterSourceKind.ACKNOWLEDGMENT, "high", "致谢")
            normalized in setOf("参考文献", "引用文献", "索引", "references", "bibliography", "index") ->
                result(KnowledgeChapterSourceKind.REFERENCE, "high", "参考文献或索引")
            normalized in setOf("简介", "作者简介", "作者介绍", "关于作者", "著者简介", "内容简介", "作品简介", "本书简介", "故事梗概", "剧情简介", "书评", "出版说明", "publishernotes") ||
                (chapter.index < 4 && Regex("""^(?:bookcover\s*)?(?:.{0,36}\s+)?(?:作者简介|作者介绍|著者简介|内容简介|作品简介|简介|故事梗概)(?:[：:\s]|$)""")
                    .containsMatchIn(chapter.text.take(96).trim())) ->
                result(KnowledgeChapterSourceKind.FRONT_MATTER, "high", "简介或出版说明")
            normalized.startsWith("附录") || normalized in setOf("后记", "附录") ->
                result(KnowledgeChapterSourceKind.EXTRA, "high", "附录或后记")
            href in setOf("cover", "titlepage") ->
                result(KnowledgeChapterSourceKind.TITLE_PAGE, "medium", "文件名像书名页")
            href in setOf("copyright", "copyrightpage", "imprint") ->
                result(KnowledgeChapterSourceKind.COPYRIGHT, "medium", "文件名像版权页")
            href in setOf("contents", "toc", "nav") ->
                result(KnowledgeChapterSourceKind.TOC, "medium", "文件名像目录页")
            href in setOf("acknowledgments", "acknowledgements") ->
                result(KnowledgeChapterSourceKind.ACKNOWLEDGMENT, "medium", "文件名像致谢")
            href in setOf("references", "bibliography", "index") ->
                result(KnowledgeChapterSourceKind.REFERENCE, "medium", "文件名像参考文献")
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
