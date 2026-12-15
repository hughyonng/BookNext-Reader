package com.booknext.app.data.repository

import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.ChapterIdentityPlanner
import com.booknext.app.ai.KnowledgeChapterDraft
import com.booknext.app.ai.KnowledgeChunkExtractor
import com.booknext.app.ai.KnowledgeEvidenceCandidate
import com.booknext.app.ai.KnowledgeLocalPass
import com.booknext.app.ai.KnowledgeNamedDraft
import com.booknext.app.ai.MiniJson
import com.booknext.app.data.local.db.KnowledgeLocalPassDao
import com.booknext.app.data.local.db.KnowledgeLocalPassEntity

/** 正序号保存整轮验证结果，负序号保存已完成片段。原始响应仅供诊断。 */
internal class KnowledgePassCheckpoint(
    private val dao: KnowledgeLocalPassDao,
    private val rows: MutableMap<Int, KnowledgeLocalPassEntity>,
    private val template: KnowledgeLocalPassEntity,
    private val dependency: String,
) : KnowledgeChunkExtractor.SegmentCheckpoints {
    private fun slot(index: Int) = if (index < 0) template.passIndex else -(index * 4 + template.passIndex)

    override suspend fun save(index: Int, draft: KnowledgeChapterDraft, raw: String) {
        val key = slot(index)
        val data = encode(draft)
        val body = MiniJson.write(mapOf("draft" to data, "raw" to raw,
            "check" to ChapterIdentityPlanner.sha256("$dependency:$key:$data")))
        val entry = template.copy(passIndex = key, rawOutput = body, updatedAt = System.currentTimeMillis())
        dao.upsert(entry)
        rows[key] = entry
    }

    override fun read(index: Int, chapter: BookChapter): KnowledgeChapterDraft? {
        val key = slot(index)
        val row = rows[key] ?: return null
        if (row.model != template.model || row.chapterIndex != template.chapterIndex) return null
        return runCatching {
            val body = MiniJson.obj(MiniJson.parse(row.rawOutput))!!
            val data = body["draft"] as String
            require(body["check"] == ChapterIdentityPlanner.sha256("$dependency:$key:$data"))
            val values = MiniJson.arr(MiniJson.parse(data))!!
            fun List<*>.text(i: Int) = get(i) as String
            fun List<*>.strings(i: Int) = (get(i) as List<*>).map { it as String }
            fun List<*>.num(i: Int) = (get(i) as Number).toLong()
            fun list(i: Int) = (values[i] as List<*>).map { it as List<*> }
            fun names(i: Int) = list(i).map { a ->
                KnowledgeNamedDraft(a.text(0), a.text(1), a.text(2), a.strings(3), a.text(4), a.text(5), a.num(6), a.num(7))
            }
            val events = list(3).map { a ->
                KnowledgeEvidenceCandidate(a.text(0), a.text(1), a.strings(2), a.text(3), a.text(4),
                    a.text(5), a.text(6), a.text(7), a.text(8), a.num(9), a.num(10))
            }
            val draft = KnowledgeChapterDraft(values.num(0).toInt(), values.text(1), values.text(2),
                events, names(4), names(5), names(6), names(7), values[8] as Boolean, values.text(9))
            require(draft.chapterIndex == chapter.index)
            require(events.all { it.charStart >= 0 && it.charEnd <= chapter.text.length &&
                it.charEnd > it.charStart && chapter.text.substring(it.charStart.toInt(), it.charEnd.toInt()) == it.quote })
            when (template.passIndex) {
                4 -> require(draft.summary.isNotBlank())
                KnowledgeLocalPass.SUMMARY_AND_CHARACTERS.index -> require(draft.summary.isNotBlank())
                KnowledgeLocalPass.EVENTS.index -> require(events.isNotEmpty() xor draft.eventsConfirmedEmpty)
            }
            draft
        }.getOrNull()
    }

    companion object {
        fun encode(draft: KnowledgeChapterDraft): String {
            fun names(rows: List<KnowledgeNamedDraft>) = rows.map {
                listOf(it.name, it.note, it.evidence, it.aliases, it.knowledgeType, it.confidence, it.charStart, it.charEnd)
            }
            val events = draft.events.map {
                listOf(it.quote, it.text, it.participants, it.knowledgeType, it.confidence, it.actorMention,
                    it.patientMention, it.eventType, it.importance, it.charStart, it.charEnd)
            }
            return MiniJson.write(listOf(draft.chapterIndex, draft.summary, draft.summaryEvidence, events,
                names(draft.characters), names(draft.places), names(draft.factions), names(draft.items),
                draft.eventsConfirmedEmpty, draft.endAnchor))
        }
    }
}
