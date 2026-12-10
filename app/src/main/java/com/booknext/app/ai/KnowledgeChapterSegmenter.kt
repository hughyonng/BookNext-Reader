package com.booknext.app.ai

data class KnowledgeChapterSegmentPlan(
    val original: BookChapter,
    val segments: List<BookChapter>,
) {
    val requiresSplit: Boolean get() = segments.size > 1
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
        val segments = pieces.mapIndexed { index, text ->
            BookChapter(
                index = index,
                title = "${chapter.title}（第 ${index + 1}/${pieces.size} 段）",
                text = text,
                href = chapter.href,
            )
        }
        return KnowledgeChapterSegmentPlan(chapter, segments)
    }

    fun segmentChars(generator: TextGenerator): Int {
        val outputDriven = generator.knowledgeOutputTokensPerChapter.coerceAtLeast(600) * 3
        val inputDriven = (generator.inputCharLimit - 2_000).coerceAtLeast(2_400)
        return minOf(outputDriven, inputDriven).coerceIn(2_400, 6_000)
    }
}

object KnowledgeChapterSegmentMerger {
    fun merge(plan: KnowledgeChapterSegmentPlan, drafts: List<KnowledgeChapterDraft>): KnowledgeChapterDraft? {
        if (drafts.isEmpty()) return null
        val chapters = drafts.map { draft ->
            draft.copy(chapterIndex = plan.original.index)
        }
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
            val key = ChapterIdentityPlanner.normalizeForIdentity(value.quote)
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
            val key = ChapterIdentityPlanner.normalizeForIdentity(value.name)
            if (key.isBlank()) return@forEach
            val index = merged.indexOfFirst {
                ChapterIdentityPlanner.normalizeForIdentity(it.name) == key ||
                    (it.aliases + value.aliases).any { alias ->
                        ChapterIdentityPlanner.normalizeForIdentity(alias) == key
                    }
            }
            if (index < 0) {
                merged += value
            } else {
                val existing = merged[index]
                merged[index] = existing.copy(
                    aliases = (existing.aliases + value.aliases + value.name)
                        .distinctBy(ChapterIdentityPlanner::normalizeForIdentity)
                        .filterNot {
                            ChapterIdentityPlanner.normalizeForIdentity(it) ==
                                ChapterIdentityPlanner.normalizeForIdentity(existing.name)
                        },
                    note = existing.note.takeIf { it.isNotBlank() } ?: value.note,
                    evidence = existing.evidence.takeIf { it.isNotBlank() } ?: value.evidence,
                    charStart = existing.charStart.takeIf { it > 0 } ?: value.charStart,
                    charEnd = existing.charEnd.takeIf { it > 0 } ?: value.charEnd,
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
