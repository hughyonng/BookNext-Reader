package com.booknext.app.ai

import kotlinx.coroutines.CancellationException

/**
 * 结构优先的 embedding 语义分块。
 *
 * 实验实现：参考 Chonkie 的句级相似度边界、LlamaIndex 的相邻句组比较，以及
 * LightRAG 的“语义块超限后递归兜底”原则。六书验证没有证明它优于结构分块，
 * 因此暂不接入默认索引路径；保留给后续模型和样本继续评估。
 */
object KnowledgeSemanticChunker {
    const val VERSION = 2
    private const val SIMILARITY_THRESHOLD = 0.80f
    private const val MAX_SEMANTIC_UNITS = 12

    suspend fun split(
        passage: KnowledgePassage,
        budget: KnowledgeEmbeddingChunker.Budget,
        countTokens: suspend (String) -> Int,
        embedUnit: suspend (String) -> FloatArray,
    ): List<KnowledgeEmbeddingChunker.Chunk> {
        if (passage.text.isBlank()) return emptyList()
        val wholeTokens = countTokens(passage.text)
        if (wholeTokens <= budget.targetTokens) {
            return listOf(
                KnowledgeEmbeddingChunker.chunk(
                    passage = passage,
                    absoluteStart = passage.charStart,
                    absoluteEnd = passage.charEnd,
                    text = passage.text,
                    tokenCount = wholeTokens,
                ),
            )
        }

        val units = KnowledgeEmbeddingChunker.buildUnits(
            text = passage.text,
            hardTokens = budget.hardTokens,
            countTokens = countTokens,
            sentenceFirst = true,
        )
        if (units.size <= 1 || units.size > MAX_SEMANTIC_UNITS) {
            return KnowledgeEmbeddingChunker.split(passage, budget, countTokens)
        }

        val vectors = try {
            units.map { unit ->
                embedUnit(passage.text.substring(unit.start, unit.end)).also {
                    if (it.isEmpty()) return KnowledgeEmbeddingChunker.split(passage, budget, countTokens)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return KnowledgeEmbeddingChunker.split(passage, budget, countTokens)
        }

        val groups = group(
            text = passage.text,
            units = units,
            vectors = vectors,
            budget = budget,
            countTokens = countTokens,
        )
        val mergedTail = mergeShortTail(text = passage.text, groups = groups, budget = budget, countTokens = countTokens)
        return mergedTail.mapNotNull { group ->
            val start = trimmedStart(passage.text, group.start, group.end)
            val end = trimmedEnd(passage.text, start, group.end)
            if (end <= start) return@mapNotNull null
            val text = passage.text.substring(start, end)
            val tokens = countTokens(text)
            if (tokens > budget.hardTokens) {
                return@mapNotNull null
            }
            KnowledgeEmbeddingChunker.chunk(
                passage = passage,
                absoluteStart = passage.charStart + start,
                absoluteEnd = passage.charStart + end,
                text = text,
                tokenCount = tokens,
            )
        }.ifEmpty {
            KnowledgeEmbeddingChunker.split(passage, budget, countTokens)
        }
    }

    private suspend fun group(
        text: String,
        units: List<KnowledgeEmbeddingChunker.Unit>,
        vectors: List<FloatArray>,
        budget: KnowledgeEmbeddingChunker.Budget,
        countTokens: suspend (String) -> Int,
    ): List<KnowledgeEmbeddingChunker.Unit> {
        val groups = ArrayList<KnowledgeEmbeddingChunker.Unit>()
        var current = units.first()
        var currentTokens = countTokens(text.substring(current.start, current.end))

        units.drop(1).forEachIndexed { offset, next ->
            val candidateTokens = countTokens(text.substring(current.start, next.end))
            val paragraphBreak = text.substring(current.end, next.start).contains('\n')
            val similarity = cosineSimilarity(vectors[offset], vectors[offset + 1])
            val shouldSplit = candidateTokens > budget.hardTokens ||
                (currentTokens >= budget.minTokens &&
                    (similarity < SIMILARITY_THRESHOLD || (paragraphBreak && currentTokens >= budget.targetTokens)))
            if (shouldSplit) {
                groups += current
                current = next
                currentTokens = countTokens(text.substring(next.start, next.end))
            } else {
                current = KnowledgeEmbeddingChunker.Unit(current.start, next.end)
                currentTokens = candidateTokens
            }
        }
        groups += current
        return groups
    }

    private suspend fun mergeShortTail(
        text: String,
        groups: List<KnowledgeEmbeddingChunker.Unit>,
        budget: KnowledgeEmbeddingChunker.Budget,
        countTokens: suspend (String) -> Int,
    ): List<KnowledgeEmbeddingChunker.Unit> {
        if (groups.size < 2) return groups
        val last = groups.last()
        val before = groups[groups.size - 2]
        val lastTokens = countTokens(text.substring(last.start, last.end))
        val mergedTokens = countTokens(text.substring(before.start, last.end))
        return if (lastTokens < budget.minTokens && mergedTokens <= budget.hardTokens) {
            groups.dropLast(2) + KnowledgeEmbeddingChunker.Unit(before.start, last.end)
        } else {
            groups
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
