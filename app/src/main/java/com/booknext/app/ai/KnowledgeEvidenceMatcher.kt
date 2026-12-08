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
    )

    private const val MIN_STRICT_EVIDENCE_CHARS = 6
    private const val MAX_STRICT_EVIDENCE_CHARS = 60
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
