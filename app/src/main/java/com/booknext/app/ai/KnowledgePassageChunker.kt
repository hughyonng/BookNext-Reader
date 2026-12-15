package com.booknext.app.ai

import com.booknext.app.data.local.db.ChapterIdentityEntity
import java.security.MessageDigest

/**
 * 章节内的稳定原文段落。
 *
 * V2 采用结构优先策略：
 * - 章节边界绝不跨越；
 * - 自然段是初始原子单位，足够短时整段保留；
 * - 相邻短段合并到约 [TARGET_CHARS] 字；
 * - 超长自然段只在句末二次切分；
 * - 过短尾块尽量回并，减少语义稀薄片段。
 *
 * 参数思路参考 Chonkie 的句窗/最小句数、LightRAG 的结构块优先与递归兜底、
 * LlamaIndex 的二次合并，以及 ReadAny 的原文位置保留。这里仍然是纯确定性实现，
 * 不额外调用 embedding，保证 FTS 和向量索引能离线、低成本重建。
 */
object KnowledgePassageChunker {
    const val TARGET_CHARS = 480
    const val MAX_CHARS = 600
    const val MIN_CHARS = 200
    const val VERSION = 4
    private const val SENTENCE_END = "。！？!?；;…"
    private const val HARD_SENTENCE_END = "。！？!?；;…\n"

    private data class Unit(val start: Int, val end: Int)

    fun split(
        chapter: BookChapter,
        identity: ChapterIdentityEntity,
        sourceKind: KnowledgeChapterSourceKind = KnowledgeChapterSourceKind.BODY,
        overlapChars: Int = 0,
    ): List<KnowledgePassage> {
        val text = chapter.text
        if (text.isBlank()) return emptyList()
        val grouped = mergeUnits(paragraphUnits(text))
        val result = ArrayList<KnowledgePassage>()
        grouped.forEach { unit ->
            val boundary = trimmedStart(text, unit.start, unit.end)
            val previous = result.lastOrNull()
            val budget = minOf(overlapChars.coerceIn(0, 96), MAX_CHARS - (unit.end - boundary))
            val start = if (previous == null || budget <= 0) boundary else {
                val lower = maxOf(previous.charStart, boundary - budget)
                val split = (lower until previous.charEnd - 1).lastOrNull { text[it] in HARD_SENTENCE_END }
                val candidate = trimmedStart(text, split?.plus(1) ?: lower, boundary)
                if (candidate < boundary && text[candidate].isLowSurrogate()) candidate + 1 else candidate
            }
            val end = trimmedEnd(text, start, unit.end)
            if (end <= start) return@forEach
            val piece = text.substring(start, end)
            val hash = sha256(identity.normalizedContentHash + "\u0000" + start + "\u0000" + end + "\u0000" + piece)
            result += KnowledgePassage(
                passageId = sha256(identity.bookId + "\u0000" + identity.stableChapterId + "\u0000" + hash),
                bookId = identity.bookId,
                stableChapterId = identity.stableChapterId,
                chapterIndex = chapter.index,
                chapterTitle = chapter.title,
                sourceKind = sourceKind,
                sourceHref = chapter.href,
                passageIndex = result.size,
                charStart = start,
                charEnd = end,
                contentHash = hash,
                text = piece,
            )
        }
        return result
    }

    private fun paragraphUnits(text: String): List<Unit> {
        val units = ArrayList<Unit>()
        var cursor = 0
        while (cursor < text.length) {
            while (cursor < text.length && text[cursor] == '\n') cursor++
            if (cursor >= text.length) break
            val start = cursor
            while (cursor < text.length && text[cursor] != '\n') cursor++
            val end = trimmedEnd(text, start, cursor)
            if (end > start) addBoundedParagraph(text, start, end, units)
        }
        return units
    }

    private fun addBoundedParagraph(text: String, start: Int, end: Int, out: MutableList<Unit>) {
        var cursor = start
        while (cursor < end) {
            val hardEnd = (cursor + MAX_CHARS).coerceAtMost(end)
            var split = hardEnd
            if (hardEnd < end) {
                split = sentenceSplitBefore(text, cursor, hardEnd)
            }
            val boundedEnd = trimmedEnd(text, cursor, split)
            if (boundedEnd > cursor) out += Unit(trimmedStart(text, cursor, boundedEnd), boundedEnd)
            cursor = split.coerceAtLeast(cursor + 1)
        }
    }

    /** 在硬上限之前寻找句末，避免二次切分把单段扩大到超过 [MAX_CHARS]。 */
    private fun sentenceSplitBefore(text: String, start: Int, hardEnd: Int): Int {
        val earliest = (start + MIN_CHARS).coerceAtMost(hardEnd)
        var cursor = hardEnd
        while (cursor > earliest) {
            if (text[cursor - 1] in HARD_SENTENCE_END) {
                if (cursor < hardEnd && text[cursor] in "”’」』") return cursor + 1
                return cursor
            }
            cursor--
        }
        return if (text[hardEnd - 1].isHighSurrogate()) hardEnd - 1 else hardEnd
    }

    private fun mergeUnits(units: List<Unit>): List<Unit> {
        if (units.isEmpty()) return emptyList()
        val merged = ArrayList<Unit>()
        var current = units.first()
        units.drop(1).forEach { next ->
            val currentLength = current.end - current.start
            val nextLength = next.end - next.start
            val combinedLength = next.end - current.start
            val shouldMerge =
                (currentLength < TARGET_CHARS && combinedLength <= MAX_CHARS) ||
                    (currentLength < MIN_CHARS && nextLength < MIN_CHARS && combinedLength <= MAX_CHARS)
            if (shouldMerge) {
                current = Unit(current.start, next.end)
            } else {
                merged += current
                current = next
            }
        }
        merged += current

        if (merged.size >= 2) {
            val last = merged.last()
            val before = merged[merged.size - 2]
            if (last.end - last.start < MIN_CHARS && last.end - before.start <= MAX_CHARS) {
                merged[merged.size - 2] = Unit(before.start, last.end)
                merged.removeAt(merged.lastIndex)
            }
        }
        return merged
    }

    private fun trimmedStart(text: String, start: Int, end: Int): Int {
        var cursor = start
        while (cursor < end && text[cursor].isWhitespace()) cursor++
        return cursor
    }

    private fun trimmedEnd(text: String, start: Int, end: Int): Int {
        var cursor = end
        while (cursor > start && text[cursor - 1].isWhitespace()) cursor--
        return cursor
    }

    fun sha256(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        val hex = "0123456789abcdef"
        return buildString(bytes.size * 2) {
            for (byte in bytes) {
                val n = byte.toInt() and 255
                append(hex[n ushr 4])
                append(hex[n and 15])
            }
        }
    }
}
