package com.booknext.app.ai

/**
 * 把稳定的 FTS 父 passage 再切成真正适合当前 embedding 模型的向量子块。
 *
 * 父 passage 仍然服务关键词检索和原文引用；这里只解决模型 tokenizer 与字符数不一致的问题：
 * 子块不跨父 passage、不跨章节，优先自然段，其次句末，单句仍超限时才按字符兜底。
 */
object KnowledgeEmbeddingChunker {
    const val VERSION = 1
    const val MIN_TOKENS = 64

    data class Budget(
        val targetTokens: Int,
        val hardTokens: Int,
        val minTokens: Int = MIN_TOKENS,
    ) {
        init {
            require(targetTokens > 0) { "targetTokens 必须大于 0" }
            require(hardTokens >= targetTokens) { "hardTokens 不能小于 targetTokens" }
            require(minTokens > 0) { "minTokens 必须大于 0" }
        }
    }

    data class Chunk(
        val vectorId: String,
        val passageId: String,
        val charStart: Int,
        val charEnd: Int,
        val contentHash: String,
        val text: String,
        val tokenCount: Int,
    )

    internal data class Unit(val start: Int, val end: Int)

    private const val HARD_SENTENCE_END = "。！？!?；;…\n"

    suspend fun split(
        passage: KnowledgePassage,
        budget: Budget,
        countTokens: suspend (String) -> Int,
    ): List<Chunk> {
        if (passage.text.isBlank()) return emptyList()
        val wholeTokens = countTokens(passage.text)
        if (wholeTokens <= budget.hardTokens) {
            return listOf(chunk(passage, passage.charStart, passage.charEnd, passage.text, wholeTokens))
        }

        val units = buildUnits(
            text = passage.text,
            hardTokens = budget.hardTokens,
            countTokens = countTokens,
        )
        val merged = mergeUnits(
            text = passage.text,
            units = units,
            budget = budget,
            countTokens = countTokens,
        )
        return merged.mapNotNull { range ->
            val start = trimmedStart(passage.text, range.start, range.end)
            val end = trimmedEnd(passage.text, start, range.end)
            if (end <= start) return@mapNotNull null
            val text = passage.text.substring(start, end)
            val tokens = countTokens(text)
            if (tokens > budget.hardTokens) {
                error("向量子块超过硬上限：$tokens > ${budget.hardTokens}")
            }
            chunk(
                passage = passage,
                absoluteStart = passage.charStart + start,
                absoluteEnd = passage.charStart + end,
                text = text,
                tokenCount = tokens,
            )
        }
    }

    internal fun chunk(
        passage: KnowledgePassage,
        absoluteStart: Int,
        absoluteEnd: Int,
        text: String,
        tokenCount: Int,
    ): Chunk {
        val contentHash = KnowledgePassageChunker.sha256(
            listOf(
                passage.contentHash,
                VERSION.toString(),
                absoluteStart.toString(),
                absoluteEnd.toString(),
                text,
            ).joinToString("\u0000"),
        )
        return Chunk(
            vectorId = KnowledgePassageChunker.sha256(
                passage.passageId + "\u0000" + contentHash,
            ),
            passageId = passage.passageId,
            charStart = absoluteStart,
            charEnd = absoluteEnd,
            contentHash = contentHash,
            text = text,
            tokenCount = tokenCount,
        )
    }

    internal suspend fun buildUnits(
        text: String,
        hardTokens: Int,
        countTokens: suspend (String) -> Int,
        sentenceFirst: Boolean = false,
    ): List<Unit> {
        val out = ArrayList<Unit>()
        var cursor = 0
        while (cursor < text.length) {
            while (cursor < text.length && text[cursor] == '\n') cursor++
            if (cursor >= text.length) break
            val start = cursor
            while (cursor < text.length && text[cursor] != '\n') cursor++
            val end = trimmedEnd(text, start, cursor)
            if (end > start) {
                addParagraphUnits(
                    text = text,
                    start = start,
                    end = end,
                    hardTokens = hardTokens,
                    sentenceFirst = sentenceFirst,
                    countTokens = countTokens,
                    out = out,
                )
            }
        }
        return out
    }

    private suspend fun addParagraphUnits(
        text: String,
        start: Int,
        end: Int,
        hardTokens: Int,
        sentenceFirst: Boolean,
        countTokens: suspend (String) -> Int,
        out: MutableList<Unit>,
    ) {
        if (!sentenceFirst && countTokens(text.substring(start, end)) <= hardTokens) {
            out += Unit(start, end)
            return
        }

        var sentenceStart = start
        var cursor = start
        while (cursor < end) {
            if (text[cursor] in HARD_SENTENCE_END) {
                val sentenceEnd = cursor + 1
                addBoundedUnit(
                    text,
                    sentenceStart,
                    sentenceEnd,
                    hardTokens,
                    countTokens,
                    out,
                )
                sentenceStart = sentenceEnd
            }
            cursor++
        }
        if (sentenceStart < end) {
            addBoundedUnit(text, sentenceStart, end, hardTokens, countTokens, out)
        }
    }

    private suspend fun addBoundedUnit(
        text: String,
        start: Int,
        end: Int,
        hardTokens: Int,
        countTokens: suspend (String) -> Int,
        out: MutableList<Unit>,
    ) {
        val unitStart = trimmedStart(text, start, end)
        val unitEnd = trimmedEnd(text, unitStart, end)
        if (unitEnd <= unitStart) return
        if (countTokens(text.substring(unitStart, unitEnd)) <= hardTokens) {
            out += Unit(unitStart, unitEnd)
            return
        }
        splitByTokens(text, unitStart, unitEnd, hardTokens, countTokens, out)
    }

    private suspend fun splitByTokens(
        text: String,
        start: Int,
        end: Int,
        hardTokens: Int,
        countTokens: suspend (String) -> Int,
        out: MutableList<Unit>,
    ) {
        var cursor = start
        while (cursor < end) {
            var low = cursor + 1
            var high = end
            var best = cursor + 1
            while (low <= high) {
                var mid = (low + high) ushr 1
                if (mid > cursor + 1 && mid < end && Character.isLowSurrogate(text[mid])) {
                    mid--
                }
                val tokens = countTokens(text.substring(cursor, mid))
                if (tokens <= hardTokens) {
                    best = mid
                    low = mid + 1
                } else {
                    high = mid - 1
                }
            }
            if (best <= cursor) best = safeNextBoundary(text, cursor, end)
            val chunkEnd = trimmedEnd(text, cursor, best)
            if (chunkEnd > cursor) out += Unit(cursor, chunkEnd)
            cursor = best
            while (cursor < end && text[cursor].isWhitespace()) cursor++
        }
    }

    private suspend fun mergeUnits(
        text: String,
        units: List<Unit>,
        budget: Budget,
        countTokens: suspend (String) -> Int,
    ): List<Unit> {
        if (units.isEmpty()) return emptyList()
        val merged = ArrayList<Unit>()
        var current = units.first()
        var currentTokens = countTokens(text.substring(current.start, current.end))
        units.drop(1).forEach { next ->
            val start = trimmedStart(text, current.start, current.end)
            val candidate = Unit(start, next.end)
            val candidateTokens = countTokens(text.substring(start, next.end))
            val canExtend = candidateTokens <= budget.targetTokens ||
                (currentTokens < budget.minTokens && candidateTokens <= budget.hardTokens)
            if (canExtend) {
                current = candidate
                currentTokens = candidateTokens
            } else {
                merged += current
                current = next
                currentTokens = countTokens(text.substring(next.start, next.end))
            }
        }
        merged += current
        return merged
    }

    private fun safeNextBoundary(text: String, start: Int, end: Int): Int {
        if (start >= end) return end
        return if (start < end - 1 &&
            Character.isHighSurrogate(text[start]) &&
            Character.isLowSurrogate(text[start + 1])
        ) {
            start + 2
        } else {
            start + 1
        }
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
}
