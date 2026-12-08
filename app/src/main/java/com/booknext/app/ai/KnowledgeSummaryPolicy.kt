package com.booknext.app.ai

/** 本地小模型摘要的轻量质量收敛，避免复读字和异常长摘要直接进入知识库。 */
object KnowledgeSummaryPolicy {
    private const val MAX_CHARS = 220
    private const val MIN_CHARS = 12
    private val punctuation = setOf('。', '！', '？', '!', '?', '；', ';')

    fun sanitize(raw: String): String {
        var text = raw.replace(Regex("\\s+"), " ").trim()
        if (text.isBlank()) return ""
        Regex("(?is)<SUMMARY[^>]*>(.*?)</SUMMARY>").find(text)?.let {
            text = it.groupValues[1].trim()
        }
        text = text.replace(Regex("(?i)^```(?:xml)?\\s*"), "")
            .replace(Regex("""^\s*<?\s*\d{0,3}\s*[~～-]?\s*\d{0,3}\s*字摘要\s*>?\s*"""), "")
            .removePrefix("SUMMARY:")
            .removePrefix("摘要:")
            .trim()
        // 三个及以上相同汉字通常是解码复读，例如“茫茫茫”“重重重”。
        text = text.replace(Regex("""([\p{IsHan}])\1{2,}"""), "$1")
        if (text.length > MAX_CHARS) {
            val cut = text.take(MAX_CHARS)
            val lastPunctuation = cut.indexOfLast { it in punctuation }
            text = if (lastPunctuation >= MIN_CHARS) cut.take(lastPunctuation + 1) else cut.trimEnd() + "…"
        }
        return text.takeIf { it.length >= MIN_CHARS }.orEmpty()
    }
}
