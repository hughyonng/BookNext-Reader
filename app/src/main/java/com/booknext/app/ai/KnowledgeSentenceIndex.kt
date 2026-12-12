package com.booknext.app.ai

data class KnowledgeSentenceSlice(
    val id: Int,
    val start: Int,
    val end: Int,
    val text: String,
)

/** 为事件确认和候选补提取生成稳定的原句 ID 与精确字符范围。 */
object KnowledgeSentenceIndex {
    private const val MAX_SENTENCE_CHARS = 320
    private const val BOUNDARY = "。！？!?；;…\n"

    fun split(source: String): List<KnowledgeSentenceSlice> {
        if (source.isBlank()) return emptyList()
        val result = ArrayList<KnowledgeSentenceSlice>()
        var cursor = 0
        while (cursor < source.length) {
            while (cursor < source.length && source[cursor].isWhitespace()) cursor++
            if (cursor >= source.length) break
            val start = cursor
            var end = start
            while (end < source.length && end - start < MAX_SENTENCE_CHARS) {
                val ch = source[end]
                end++
                if (ch in BOUNDARY) break
            }
            while (end > start && source[end - 1].isWhitespace()) end--
            if (end > start && source.substring(start, end).trim().length >= 6) {
                result += KnowledgeSentenceSlice(
                    id = result.size + 1,
                    start = start,
                    end = end,
                    text = source.substring(start, end),
                )
            }
            cursor = end.coerceAtLeast(cursor + 1)
        }
        return result
    }

    fun eventCandidate(
        slice: KnowledgeSentenceSlice,
        text: String,
        participants: List<String>,
        actor: String,
        patient: String,
        eventType: String,
        importance: String,
    ): KnowledgeEvidenceCandidate = KnowledgeEvidenceCandidate(
        quote = slice.text,
        text = text,
        participants = participants,
        actorMention = actor,
        patientMention = patient,
        eventType = eventType,
        importance = importance,
        charStart = slice.start.toLong(),
        charEnd = slice.end.toLong(),
    )
}
