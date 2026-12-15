package com.booknext.app.ai

data class KnowledgeChapterSegmentPlan(
    val original: BookChapter,
    val segments: List<BookChapter>,
    val segmentStarts: List<Int> = segments.map { 0 },
) {
    val requiresSplit: Boolean get() = segments.size > 1

    fun rebaseDraft(draft: KnowledgeChapterDraft, segmentIndex: Int): KnowledgeChapterDraft {
        val start = segmentStarts.getOrElse(segmentIndex) { 0 }
        fun rebaseEvent(value: KnowledgeEvidenceCandidate): KnowledgeEvidenceCandidate =
            if (value.charEnd > value.charStart) {
                value.copy(
                    charStart = value.charStart + start,
                    charEnd = value.charEnd + start,
                )
            } else {
                value
            }
        fun rebaseNamed(value: KnowledgeNamedDraft): KnowledgeNamedDraft =
            if (value.charEnd > value.charStart) {
                value.copy(
                    charStart = value.charStart + start,
                    charEnd = value.charEnd + start,
                )
            } else {
                value
            }
        return draft.copy(
            chapterIndex = original.index,
            events = draft.events.map(::rebaseEvent),
            characters = draft.characters.map(::rebaseNamed),
            places = draft.places.map(::rebaseNamed),
            factions = draft.factions.map(::rebaseNamed),
            items = draft.items.map(::rebaseNamed),
        )
    }
}

/**
 * V2 超长章节分块。只按句末边界切分，不改原始章号；
 * 抽取结果会在 [KnowledgeChapterSegmentMerger] 中合并回同一章。
 */
object KnowledgeChapterSegmenter {
    fun plan(chapter: BookChapter, generator: TextGenerator): KnowledgeChapterSegmentPlan {
        val target = segmentChars(generator)
        if (chapter.text.length <= target) {
            return KnowledgeChapterSegmentPlan(chapter, listOf(chapter))
        }
        val pieces = ChapterExtractor.splitIntoChunks(chapter.text, target)
        var cursor = 0
        val starts = ArrayList<Int>(pieces.size)
        val segments = pieces.mapIndexed { index, text ->
            val start = chapter.text.indexOf(text, cursor)
            require(start >= cursor) { "分段无法映射到原文" }
            starts += start
            cursor = start + text.length
            BookChapter(
                index = index,
                title = "${chapter.title}（第 ${index + 1}/${pieces.size} 段）",
                text = text,
                href = chapter.href,
            )
        }
        return KnowledgeChapterSegmentPlan(chapter, segments, starts)
    }

    fun segmentChars(generator: TextGenerator): Int {
        val outputDriven = generator.knowledgeOutputTokensPerChapter.coerceAtLeast(600) * 2
        val inputDriven = (generator.inputCharLimit - 2_000).coerceAtLeast(2_400)
        return minOf(outputDriven, inputDriven).coerceIn(2_400, 6_000)
    }
}

object KnowledgeChapterSegmentMerger {
    fun merge(plan: KnowledgeChapterSegmentPlan, drafts: List<KnowledgeChapterDraft>): KnowledgeChapterDraft? {
        if (drafts.isEmpty()) return null
        val chapters = drafts.map { it.copy(chapterIndex = plan.original.index) }
        val summaries = chapters.map { it.summary.trim() }.filter { it.isNotBlank() }.distinct()
        val events = mergeEvents(chapters.flatMap { it.events })
        return KnowledgeChapterDraft(
            chapterIndex = plan.original.index,
            summary = summaries.joinToString("；").take(1_500),
            summaryEvidence = "",
            events = events,
            characters = mergeNamed(chapters.flatMap { it.characters }),
            places = mergeNamed(chapters.flatMap { it.places }),
            factions = mergeNamed(chapters.flatMap { it.factions }),
            items = mergeNamed(chapters.flatMap { it.items }),
            eventsConfirmedEmpty = events.isEmpty() && chapters.isNotEmpty() &&
                chapters.all { it.eventsConfirmedEmpty || it.events.isNotEmpty() },
            endAnchor = chapters.lastOrNull()?.endAnchor.orEmpty(),
        )
    }

    private fun mergeEvents(values: List<KnowledgeEvidenceCandidate>): List<KnowledgeEvidenceCandidate> {
        val seen = LinkedHashMap<String, KnowledgeEvidenceCandidate>()
        values.forEach { value ->
            val key = listOf(ChapterIdentityPlanner.normalizeForIdentity(value.quote), value.charStart, value.charEnd,
                value.actorMention, value.patientMention, value.eventType).joinToString("\u0000")
            val previous = seen[key]
            seen[key] = if (previous == null) {
                value
            } else {
                previous.copy(
                    text = previous.text.takeIf { it.length >= value.text.length } ?: value.text,
                    participants = (previous.participants + value.participants)
                        .distinctBy(ChapterIdentityPlanner::normalizeForIdentity),
                    actorMention = previous.actorMention.ifBlank { value.actorMention },
                    patientMention = previous.patientMention.ifBlank { value.patientMention },
                    eventType = if (previous.eventType == "ACTION") value.eventType else previous.eventType,
                    importance = strongerImportance(previous.importance, value.importance),
                )
            }
        }
        return seen.values.toList()
    }

    private fun mergeNamed(values: List<KnowledgeNamedDraft>): List<KnowledgeNamedDraft> {
        val merged = ArrayList<KnowledgeNamedDraft>()
        values.forEach { value ->
            if (value.name.isBlank()) return@forEach
            val index = merged.indexOfFirst { existing ->
                ChapterIdentityPlanner.normalizeForIdentity(existing.name) == ChapterIdentityPlanner.normalizeForIdentity(value.name)
            }
            if (index < 0) {
                merged += value
            } else {
                val existing = merged[index]
                val canonicalName = if (value.name.length > existing.name.length) {
                    value.name
                } else {
                    existing.name
                }
                merged[index] = existing.copy(
                    name = canonicalName,
                    aliases = (existing.aliases + value.aliases + existing.name + value.name)
                        .distinctBy(ChapterIdentityPlanner::normalizeForIdentity)
                        .filterNot {
                            ChapterIdentityPlanner.normalizeForIdentity(it) ==
                                ChapterIdentityPlanner.normalizeForIdentity(canonicalName)
                        },
                    note = existing.note.takeIf { it.length >= value.note.length } ?: value.note,
                    evidence = existing.evidence.takeIf { it.isNotBlank() } ?: value.evidence,
                    charStart = existing.charStart.takeIf { existing.charEnd > it } ?: value.charStart,
                    charEnd = existing.charEnd.takeIf { it > existing.charStart } ?: value.charEnd,
                )
            }
        }
        return merged
    }

    private fun strongerImportance(a: String, b: String): String = when {
        a == "KEY" || b == "KEY" -> "KEY"
        a == "NORMAL" || b == "NORMAL" -> "NORMAL"
        else -> "MINOR"
    }
}
