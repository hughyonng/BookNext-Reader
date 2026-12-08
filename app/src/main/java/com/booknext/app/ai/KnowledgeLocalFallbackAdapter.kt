package com.booknext.app.ai

import com.booknext.app.data.local.db.KnowledgeConfidence
import com.booknext.app.data.local.db.KnowledgeType

/**
 * 把本地小模型稳定输出的旧格式转换成新版知识草稿。
 *
 * 摘要视为本地基础事实；人物、地点、势力和物品只有在原文中能定位到名字时才保留，
 * 证据与字符偏移全部由代码生成。事件必须能在原文中逐字找到，否则作为增强信息丢弃，
 * 不让整章失败。
 */
object KnowledgeLocalFallbackAdapter {
    fun chapterDraft(
        chapterIndex: Int,
        source: String,
        extraction: ExtractPrompts.ChapterExtraction,
    ): KnowledgeChapterDraft? {
        val summary = KnowledgeSummaryPolicy.sanitize(extraction.summary)
        if (summary.isBlank()) return null
        val events = extraction.events.mapNotNull { event ->
            val hit = KnowledgeEvidenceMatcher.verifyStrict(source, event)
            if (!hit.found) return@mapNotNull null
            KnowledgeEvidenceCandidate(
                quote = hit.originalQuote,
                text = event,
                knowledgeType = KnowledgeType.LOCAL_FALLBACK.name,
                confidence = KnowledgeConfidence.MEDIUM.name,
                charStart = hit.start.toLong(),
                charEnd = hit.end.toLong(),
            )
        }
        return KnowledgeChapterDraft(
            chapterIndex = chapterIndex,
            summary = summary,
            summaryEvidence = "",
            events = events,
            characters = named(source, "PERSON", extraction.characters.map { it.name to it.note }),
            places = named(source, "PLACE", extraction.places.map { it to "" }),
            factions = named(source, "FACTION", extraction.factions.map { it to "" }),
            items = named(source, "ITEM", extraction.items.map { it.name to it.note }),
        )
    }

    private fun named(
        source: String,
        type: String,
        values: List<Pair<String, String>>,
    ): List<KnowledgeNamedDraft> =
        values.mapNotNull { (name, note) ->
            val canonical = KnowledgeNamePolicy.canonicalLocalName(name, type)
            if (canonical.isBlank()) return@mapNotNull null
            val hit = KnowledgeEvidenceMatcher.locateName(source, name)
                .takeIf { it.found }
                ?: KnowledgeEvidenceMatcher.locateName(source, canonical)
            if (!hit.found) return@mapNotNull null
            KnowledgeNamedDraft(
                name = canonical,
                note = note,
                evidence = hit.originalQuote,
                knowledgeType = KnowledgeType.LOCAL_FALLBACK.name,
                confidence = KnowledgeConfidence.MEDIUM.name,
                charStart = hit.start.toLong(),
                charEnd = hit.end.toLong(),
            )
        }
}
