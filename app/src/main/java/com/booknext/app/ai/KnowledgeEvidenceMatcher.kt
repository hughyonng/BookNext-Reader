package com.booknext.app.ai

import java.text.Normalizer

object KnowledgeEvidenceMatcher {
    data class Match(
        val found: Boolean,
        val normalizedQuote: String,
        val normalizedSource: String,
        val originalQuote: String = "",
        val start: Int = -1,
        val end: Int = -1,
        val approximate: Boolean = false,
    )

    private const val MIN_STRICT_EVIDENCE_CHARS = 6
    private const val MAX_STRICT_EVIDENCE_CHARS = 60
    private const val MIN_APPROXIMATE_EVIDENCE_CHARS = 8
    private const val MIN_APPROXIMATE_COVERAGE = 0.82
    private val stripped = Regex("[\\s\\p{Punct}，。！？；：“”‘’、（）《》【】…—·「」『』〈〉〔〕［］｛｝～]+")
    private val sentenceBoundary = setOf('。', '！', '？', '!', '?', '；', ';', '\n')

    fun verify(source: String, quote: String): Match {
        return locate(source, quote, minNormalizedLength = 1)
    }

    fun verifyNormalized(normalizedSource: String, quote: String): Match {
        val normalizedQuote = normalize(quote)
        return Match(
            found = normalizedQuote.isNotBlank() && normalizedSource.contains(normalizedQuote),
            normalizedQuote = normalizedQuote,
            normalizedSource = normalizedSource,
        )
    }

    fun verifyStrict(source: String, quote: String): Match =
        locate(
            source,
            quote,
            minNormalizedLength = MIN_STRICT_EVIDENCE_CHARS,
            maxNormalizedLength = MAX_STRICT_EVIDENCE_CHARS,
        )

    /**
     * 事件证据先逐字定位；只有模型轻微增删、代词或标点变化时才做高门槛近似对齐。
     * 返回的 [Match.originalQuote] 始终是正文里的连续原文，不保存模型改写文本作为证据。
     */
    fun verifyEventEvidence(source: String, quote: String): Match {
        val strict = verifyStrict(source, quote)
        if (strict.found) return strict
        val normalizedQuote = normalize(quote)
        if (normalizedQuote.length !in MIN_APPROXIMATE_EVIDENCE_CHARS..MAX_STRICT_EVIDENCE_CHARS) {
            return notFound(normalizedQuote, normalize(source))
        }
        var best: Match? = null
        var bestCoverage = 0.0
        KnowledgeSentenceIndex.split(source).forEach { sentence ->
            val normalizedSentence = normalizeWithOffsets(sentence.text)
            if (normalizedSentence.text.length < normalizedQuote.length * 0.72) return@forEach
            val matchedIndexes = lcsMatchedIndexes(normalizedQuote, normalizedSentence.text)
            val coverage = matchedIndexes.size.toDouble() / normalizedQuote.length
            if (coverage < MIN_APPROXIMATE_COVERAGE) return@forEach
            val first = matchedIndexes.firstOrNull() ?: return@forEach
            val last = matchedIndexes.last()
            if (last - first + 1 > MAX_STRICT_EVIDENCE_CHARS) return@forEach
            val start = sentence.start + normalizedSentence.starts[first]
            val end = sentence.start + normalizedSentence.ends[last]
            val candidate = Match(
                found = true,
                normalizedQuote = normalizedQuote,
                normalizedSource = normalizedSentence.text,
                originalQuote = source.substring(start, end),
                start = start,
                end = end,
                approximate = true,
            )
            if (coverage > bestCoverage) {
                best = candidate
                bestCoverage = coverage
            }
        }
        return best ?: notFound(normalizedQuote, normalize(source))
    }

    /** 实体不再由模型给证据：代码在章文中找名字，并取包含它的一个短句。 */
    fun locateName(source: String, name: String): Match {
        val clean = name.trim()
        if (clean.isBlank()) return notFound(normalize(name), normalize(source))
        val hit = source.indexOf(clean, ignoreCase = true)
        if (hit < 0) return notFound(normalize(clean), normalize(source))
        var start = hit
        while (start > 0 && source[start - 1] !in sentenceBoundary && hit - start < 40) start--
        var end = hit + clean.length
        while (end < source.length && source[end] !in sentenceBoundary && end - hit < 80) end++
        if (end < source.length && source[end] in sentenceBoundary) end++
        val quote = source.substring(start, end).trim()
        return locate(source, quote, minNormalizedLength = 1, preferredStart = start)
    }

    private fun locate(
        source: String,
        quote: String,
        minNormalizedLength: Int,
        maxNormalizedLength: Int = Int.MAX_VALUE,
        preferredStart: Int? = null,
    ): Match {
        val normalizedQuote = normalize(quote)
        if (normalizedQuote.length !in minNormalizedLength..maxNormalizedLength) {
            return notFound(normalizedQuote, normalize(source))
        }
        val normalized = normalizeWithOffsets(source)
        var normalizedIndex = normalized.text.indexOf(normalizedQuote)
        if (normalizedIndex < 0 && preferredStart != null) {
            normalizedIndex = normalized.text.indexOf(normalizedQuote, normalize(source.substring(0, preferredStart.coerceIn(0, source.length))).length)
        }
        if (normalizedIndex < 0) {
            return Match(
                found = false,
                normalizedQuote = normalizedQuote,
                normalizedSource = normalized.text,
            )
        }
        val start = normalized.starts[normalizedIndex]
        val end = normalized.ends[(normalizedIndex + normalizedQuote.length - 1).coerceAtLeast(normalizedIndex)]
        return Match(
            found = true,
            normalizedQuote = normalizedQuote,
            normalizedSource = normalized.text,
            originalQuote = source.substring(start, end),
            start = start,
            end = end,
        )
    }

    private fun notFound(normalizedQuote: String, normalizedSource: String) =
        Match(false, normalizedQuote, normalizedSource)

    fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC)
            .lowercase()
            .replace(stripped, "")

    /**
     * 返回 quote 与 source 的 LCS 在 source 中的字符位置。
     * 句子已限制在 320 字以内，DP 复杂度可控；近似命中的连续跨度仍限制在 strict 证据长度上限。
     */
    private fun lcsMatchedIndexes(quote: String, source: String): IntArray {
        if (quote.isEmpty() || source.isEmpty()) return IntArray(0)
        val rows = quote.length + 1
        val cols = source.length + 1
        val dp = IntArray(rows * cols)
        for (i in 1 until rows) {
            for (j in 1 until cols) {
                val index = i * cols + j
                dp[index] = if (quote[i - 1] == source[j - 1]) {
                    dp[(i - 1) * cols + (j - 1)] + 1
                } else {
                    maxOf(dp[(i - 1) * cols + j], dp[i * cols + (j - 1)])
                }
            }
        }
        val reversed = ArrayList<Int>()
        var i = quote.length
        var j = source.length
        while (i > 0 && j > 0) {
            when {
                quote[i - 1] == source[j - 1] -> {
                    reversed += j - 1
                    i--
                    j--
                }
                dp[(i - 1) * cols + j] >= dp[i * cols + (j - 1)] -> i--
                else -> j--
            }
        }
        return reversed.asReversed().toIntArray()
    }

    private data class NormalizedSource(val text: String, val starts: IntArray, val ends: IntArray)

    private fun normalizeWithOffsets(source: String): NormalizedSource {
        val out = StringBuilder()
        val starts = ArrayList<Int>(source.length)
        val ends = ArrayList<Int>(source.length)
        var originalIndex = 0
        while (originalIndex < source.length) {
            val codePoint = source.codePointAt(originalIndex)
            val count = Character.charCount(codePoint)
            val end = originalIndex + count
            val normalized = normalize(source.substring(originalIndex, end))
            normalized.forEach {
                out.append(it)
                starts += originalIndex
                ends += end
            }
            originalIndex = end
        }
        return NormalizedSource(out.toString(), starts.toIntArray(), ends.toIntArray())
    }
}
