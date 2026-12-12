package com.booknext.app.data.repository

import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.BookCorpus
import com.booknext.app.reader.ReadiumManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 知识库中心脱离阅读页后，需要按需重新取得一本书的章节正文。
 *
 * EPUB/TXT 可以直接在后台读取；PDF 的正文依赖阅读页 OCR，暂不从中心强行启动。
 */
@Singleton
class KnowledgeBookContentLoader @Inject constructor(
    private val books: BookRepository,
    private val readium: ReadiumManager,
    private val chapterRepository: ChapterRepository,
) {
    suspend fun load(bookId: String): List<BookChapter> = withContext(Dispatchers.IO) {
        val prepared = books.loadBookForKnowledge(bookId)
        val knownTitles = chapterRepository.chaptersFor(bookId)
            .associate { it.chapterIndex to it.title }
        val chapters = when (prepared.format.lowercase()) {
            "epub" -> loadEpub(prepared.file, knownTitles)
            "txt" -> loadTxt(prepared.file, knownTitles)
            "pdf" -> error("PDF 知识库需要先在阅读页完成文字识别，再从阅读页启动")
            else -> error("暂不支持从知识库中心读取 ${prepared.format} 文件")
        }
        if (chapters.isEmpty()) error("这本书没有读到可用于建库的正文")
        chapterRepository.saveFrom(bookId, chapters)
        chapters
    }

    private suspend fun loadEpub(
        file: java.io.File,
        knownTitles: Map<Int, String>,
    ): List<BookChapter> {
        val publication = readium.openEpub(file) ?: error("EPUB 打开失败")
        return try {
            val out = ArrayList<BookChapter>()
            publication.readingOrder.forEachIndexed { index, link ->
                val bytes = runCatching { publication.get(link)?.read()?.getOrNull() }.getOrNull()
                    ?: return@forEachIndexed
                val text = bytes.toString(Charsets.UTF_8)
                    .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
                    .replace(Regex("(?i)<br\\s*/?>"), "\n")
                    .replace(
                        Regex("(?i)</?(p|div|section|article|h[1-6]|li|blockquote|tr|td|th|table)[^>]*>"),
                        "\n",
                    )
                    .replace(Regex("<[^>]+>"), " ")
                val clean = BookCorpus.cleanTextPreservingParagraphs(text)
                if (clean.length <= 30) return@forEachIndexed
                out += BookChapter(
                    index = index,
                    title = knownTitles[index]
                        ?: link.title?.takeIf { it.isNotBlank() }
                        ?: "第 ${index + 1} 节",
                    text = clean,
                    href = link.href.toString(),
                )
            }
            out
        } finally {
            runCatching { publication.close() }
        }
    }

    private fun loadTxt(
        file: java.io.File,
        knownTitles: Map<Int, String>,
    ): List<BookChapter> {
        val lines = file.readText(Charsets.UTF_8).lines()
        return BookCorpus.txtChapters(lines, emptyList()).map { chapter ->
            chapter.copy(title = knownTitles[chapter.index] ?: chapter.title)
        }
    }
}
