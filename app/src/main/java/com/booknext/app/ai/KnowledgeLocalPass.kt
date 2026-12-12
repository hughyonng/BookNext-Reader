package com.booknext.app.ai

import com.booknext.app.data.local.db.KnowledgeType

/**
 * 速度模式下逐章建立完整知识库的三遍协议。
 *
 * 每遍单独调用、单独持久化；只有三遍齐全并合并写入后，这一章才进入正式覆盖进度。
 */
enum class KnowledgeLocalPass(
    val index: Int,
    val maxOutputTokens: Int,
    val label: String,
) {
    SUMMARY_AND_CHARACTERS(1, 1_400, "摘要与主要人物"),
    WORLD_ENTITIES(2, 1_800, "地点、势力、物品与人物补全"),
    EVENTS(3, 2_400, "带原文锚点的事件"),
    ;

    companion object {
        /** 第 9 版要求第一人称章节输出叙述者，并让事件遍使用已知别名归一“我/俺/咱”。 */
        const val PROMPT_VERSION = 9

        fun ordered(): List<KnowledgeLocalPass> = entries.sortedBy { it.index }
    }
}

/** 三遍结果的纯数据合并器；数据库读写和模型调用都不在这里。 */
object KnowledgeLocalPassMerger {
    fun merge(chapters: List<KnowledgeChapterDraft>): KnowledgeChapterDraft {
        require(chapters.isNotEmpty()) { "至少需要一遍结果" }
        val ordered = chapters.sortedBy { it.chapterIndex }
        val chapterIndex = ordered.first().chapterIndex
        require(ordered.all { it.chapterIndex == chapterIndex }) {
            "合并结果必须属于同一章"
        }
        val summaries = ordered.map { it.summary.trim() }.filter { it.isNotBlank() }
        val mergedEvents = mergeEvents(ordered.flatMap { it.events })
        return KnowledgeChapterDraft(
            chapterIndex = chapterIndex,
            summary = summaries.firstOrNull().orEmpty(),
            summaryEvidence = "",
            events = mergedEvents,
            characters = mergeNamed(ordered.flatMap { it.characters }, "PERSON"),
            places = mergeNamed(ordered.flatMap { it.places }, "PLACE"),
            factions = mergeNamed(ordered.flatMap { it.factions }, "FACTION"),
            items = mergeNamed(ordered.flatMap { it.items }, "ITEM"),
            eventsConfirmedEmpty = mergedEvents.isEmpty() && ordered.any { it.eventsConfirmedEmpty },
        )
    }

    private fun mergeEvents(values: List<KnowledgeEvidenceCandidate>): List<KnowledgeEvidenceCandidate> {
        val seen = LinkedHashMap<String, KnowledgeEvidenceCandidate>()
        values.forEach { value ->
            val key = ChapterIdentityPlanner.normalizeForIdentity(value.quote)
            val previous = seen[key]
            seen[key] = if (previous == null) value else previous.copy(
                text = previous.text.takeIf { it.length >= value.text.length } ?: value.text,
                participants = (previous.participants + value.participants)
                    .map(ChapterIdentityPlanner::normalizeForIdentity)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .map { normalized ->
                        (previous.participants + value.participants).firstOrNull {
                            ChapterIdentityPlanner.normalizeForIdentity(it) == normalized
                        } ?: normalized
                    },
                actorMention = previous.actorMention.ifBlank { value.actorMention },
                patientMention = previous.patientMention.ifBlank { value.patientMention },
                eventType = if (previous.eventType == "ACTION") value.eventType else previous.eventType,
                importance = when {
                    previous.importance == "KEY" || value.importance == "KEY" -> "KEY"
                    previous.importance == "NORMAL" || value.importance == "NORMAL" -> "NORMAL"
                    else -> "MINOR"
                },
            )
        }
        return seen.values.toList()
    }

    private fun mergeNamed(
        values: List<KnowledgeNamedDraft>,
        entityType: String,
    ): List<KnowledgeNamedDraft> {
        val merged = ArrayList<KnowledgeNamedDraft>()
        values.forEach { value ->
            val canonical = KnowledgeNamePolicy.canonicalLocalName(value.name, entityType).ifBlank {
                value.name.trim()
            }
            if (canonical.isBlank()) return@forEach
            val keys = (value.aliases + value.name + canonical)
                .map(ChapterIdentityPlanner::normalizeForIdentity)
                .filter { it.isNotBlank() }
                .toSet()
            val matchIndex = merged.indexOfFirst { existing ->
                val existingKeys = (existing.aliases + existing.name)
                    .map(ChapterIdentityPlanner::normalizeForIdentity)
                    .filter { it.isNotBlank() }
                    .toSet()
                keys.any { it in existingKeys }
            }
            if (matchIndex < 0) {
                merged += value.copy(name = canonical)
            } else {
                val existing = merged[matchIndex]
                val aliases = (existing.aliases + value.aliases + value.name)
                    .filter(KnowledgeNamePolicy::usableAlias)
                    .filterNot {
                        ChapterIdentityPlanner.normalizeForIdentity(it) ==
                            ChapterIdentityPlanner.normalizeForIdentity(existing.name)
                    }
                    .distinctBy(ChapterIdentityPlanner::normalizeForIdentity)
                merged[matchIndex] = existing.copy(
                    aliases = aliases,
                    note = existing.note.ifBlank { value.note },
                    evidence = existing.evidence.ifBlank { value.evidence },
                    charStart = existing.charStart.takeIf { it > 0 } ?: value.charStart,
                    charEnd = existing.charEnd.takeIf { it > 0 } ?: value.charEnd,
                    knowledgeType = if (
                        existing.knowledgeType == KnowledgeType.EXPLICIT.name ||
                        value.knowledgeType == KnowledgeType.EXPLICIT.name
                    ) {
                        KnowledgeType.EXPLICIT.name
                    } else {
                        existing.knowledgeType
                    },
                )
            }
        }
        return merged
    }
}
