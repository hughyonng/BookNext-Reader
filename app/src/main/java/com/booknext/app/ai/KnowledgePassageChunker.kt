package com.booknext.app.ai

import com.booknext.app.data.local.db.ChapterIdentityEntity
import java.security.MessageDigest

/**
 * 章节内的稳定原文段落。
 *
 * 第一轮验证选定的参数是约 1000 字、不重叠。这里保存的是章节原文的精确字符范围，
 * 不跨章节，也不承担章节事实或事件抽取。
 */
object KnowledgePassageChunker {
    const val TARGET_CHARS = 1_000
    const val MAX_EXTEND_CHARS = 500
    const val VERSION = 1
    private const val SENTENCE_END = "。！？!?；;…"

    fun split(
        chapter: BookChapter,
        identity: ChapterIdentityEntity,
        sourceKind: KnowledgeChapterSourceKind = KnowledgeChapterSourceKind.BODY,
    ): List<KnowledgePassage> {
        val text = chapter.text
        if (text.isBlank()) return emptyList()
        val result = ArrayList<KnowledgePassage>()
        var cursor = 0
        while (cursor < text.length) {
            while (cursor < text.length && text[cursor].isWhitespace()) cursor++
            if (cursor >= text.length) break
            var end = (cursor + TARGET_CHARS).coerceAtMost(text.length)
            if (end < text.length) {
                val limit = (end + MAX_EXTEND_CHARS).coerceAtMost(text.length)
                var sentence = end
                while (sentence < limit && text[sentence] !in SENTENCE_END) sentence++
                if (sentence < limit) end = sentence + 1
            }
            while (end > cursor && text[end - 1].isWhitespace()) end--
            if (end <= cursor) break
            val piece = text.substring(cursor, end)
            val hash = sha256(identity.normalizedContentHash + "\u0000" + cursor + "\u0000" + end + "\u0000" + piece)
            result += KnowledgePassage(
                passageId = sha256(identity.bookId + "\u0000" + identity.stableChapterId + "\u0000" + hash),
                bookId = identity.bookId,
                stableChapterId = identity.stableChapterId,
                chapterIndex = chapter.index,
                chapterTitle = chapter.title,
                sourceKind = sourceKind,
                sourceHref = chapter.href,
                passageIndex = result.size,
                charStart = cursor,
                charEnd = end,
                contentHash = hash,
                text = piece,
            )
            cursor = end
        }
        return result
    }

    fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
