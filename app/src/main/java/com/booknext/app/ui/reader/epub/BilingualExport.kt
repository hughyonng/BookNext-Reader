package com.booknext.app.ui.reader.epub

data class BilingualExportRow(
    val chapter: String,
    val chapterTitle: String,
    val paragraphKey: String,
    val source: String,
    val translation: String,
)

data class BilingualExportDocument(
    val fileName: String,
    val content: String,
    val rowCount: Int,
    val missingSourceCount: Int,
)

object BilingualExport {
    fun build(
        bookTitle: String,
        author: String,
        mode: BilingualMode,
        rows: List<BilingualExportRow>,
        chapterIndex: Int? = null,
        chapterTitle: String? = null,
        chapterOrder: Map<String, Int> = emptyMap(),
    ): BilingualExportDocument {
        val dual = mode != BilingualMode.ONLY_TRANSLATION
        val modeLabel = if (dual) "英中对照" else "仅译文"
        val safeBook = safeName(bookTitle)
        val fileName = if (chapterIndex != null) {
            "%s_%03d_%s_%s.md".format(
                safeBook,
                chapterIndex + 1,
                safeName(chapterTitle ?: "章节"),
                modeLabel,
            )
        } else {
            "${safeBook}_已翻译章节_${modeLabel}.md"
        }

        val missing = if (dual) rows.count { it.source.isBlank() } else 0
        val out = StringBuilder()
        out.append("# ").append(bookTitle.ifBlank { "未命名书籍" }).append("\n\n")
        if (author.isNotBlank()) out.append("作者：").append(author).append("\n\n")
        out.append("> ").append(modeLabel)
            .append(" · 共 ").append(rows.size).append(" 条已完成译文")
        if (chapterTitle != null) out.append(" · ").append(chapterTitle)
        if (missing > 0) out.append(" · ").append(missing).append(" 条旧缓存没有原文")
        out.append("\n\n")

        var currentChapter: String? = null
        rows.sortedWith(
            compareBy<BilingualExportRow> { chapterOrder[it.chapter] ?: Int.MAX_VALUE }
                .thenBy { it.chapter }
                .thenBy { paragraphIndex(it.paragraphKey) }
                .thenBy { it.paragraphKey },
        )
            .forEachIndexed { index, row ->
                if (row.chapter != currentChapter) {
                    currentChapter = row.chapter
                    out.append("## ").append(row.chapterTitle.ifBlank { row.chapter }).append("\n\n")
                }
                out.append("### ").append(index + 1).append("\n\n")
                if (dual) {
                    out.append("**原文**\n\n")
                    out.append(row.source.ifBlank { "（旧缓存没有保存原文，请重新翻译后再导出）" })
                    out.append("\n\n**译文**\n\n")
                }
                out.append(row.translation.trim()).append("\n\n")
            }
        if (rows.isEmpty()) out.append("没有已完成译文。\n")

        return BilingualExportDocument(
            fileName = fileName,
            content = out.toString(),
            rowCount = rows.size,
            missingSourceCount = missing,
        )
    }

    fun safeName(value: String): String {
        val cleaned = value.trim()
            .replace(Regex("""[\\/:*?"<>|]"""), "_")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '.')
        return cleaned.take(60).ifBlank { "未命名" }
    }

    fun paragraphIndex(key: String): Int =
        key.split('|').getOrNull(1)?.toIntOrNull() ?: Int.MAX_VALUE
}
