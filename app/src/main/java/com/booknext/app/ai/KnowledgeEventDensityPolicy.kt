package com.booknext.app.ai

/**
 * 事件密度的后置守门。
 *
 * Prompt 只提供软先验；模型仍可能把场景拆成大量微动作。这里不静默截断前 N 条，
 * 而是把过密章节判为失败并交给重试/拆批，避免错误地把前半章动作当全部事件。
 */
object KnowledgeEventDensityPolicy {
    data class Decision(
        val textLength: Int,
        val softMax: Int,
        val hardMax: Int,
        val eventCount: Int,
        val overdense: Boolean,
    ) {
        val densityPerThousandChars: Double
            get() = if (textLength <= 0) 0.0 else eventCount * 1_000.0 / textLength
    }

    fun evaluate(textLength: Int, eventCount: Int): Decision {
        val softMax = when {
            textLength <= 8_000 -> (textLength / 700).coerceIn(3, 12)
            else -> (textLength / 700).coerceIn(12, 36)
        }
        val hardMax = hardMaxFor(softMax, textLength > 8_000)
        return Decision(
            textLength = textLength,
            softMax = softMax,
            hardMax = hardMax,
            eventCount = eventCount,
            overdense = eventCount > hardMax,
        )
    }

    fun hardMaxFor(softMax: Int, longChapter: Boolean = softMax > 8): Int =
        if (!longChapter) {
            16
        } else {
            (softMax + maxOf(8, softMax / 2)).coerceIn(24, 48)
        }
}
