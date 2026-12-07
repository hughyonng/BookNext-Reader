package com.booknext.app.ai

import java.text.Normalizer

object KnowledgeEvidenceMatcher {
    data class Match(val found: Boolean, val normalizedQuote: String, val normalizedSource: String)

    fun verify(source: String, quote: String): Match {
        val normalizedSource = normalize(source)
        val normalizedQuote = normalize(quote)
        return Match(
            found = normalizedQuote.isNotBlank() && normalizedSource.contains(normalizedQuote),
            normalizedQuote = normalizedQuote,
            normalizedSource = normalizedSource,
        )
    }

    fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC)
            .lowercase()
            .replace(Regex("\\s+"), "")
            .replace(Regex("[\\p{Punct}，。！？；：“”‘’、（）《》【】…—]+"), "")
}
