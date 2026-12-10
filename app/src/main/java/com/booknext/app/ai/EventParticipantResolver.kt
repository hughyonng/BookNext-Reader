package com.booknext.app.ai

import com.booknext.app.data.local.db.KnowledgeConfidence

data class EventParticipantResolution(
    val names: List<String>,
    val confidence: String,
    val method: String,
    val unresolvedHints: List<String> = emptyList(),
)

/**
 * 保守的事件参与者解析。
 *
 * 第一版只把原文证据中直接出现的本章人物/别名，以及模型明确给出的参与者提示绑定到已有人物；
 * 无法从证据和本章人物表确认的提及不会被硬塞进最终关系。
 */
object EventParticipantResolver {
    fun resolve(
        event: KnowledgeEvidenceCandidate,
        characters: List<KnowledgeNamedDraft>,
    ): EventParticipantResolution {
        val known = characters.flatMap { person ->
            (listOf(person.name) + person.aliases)
                .filter { usable(it) }
                .map { mention -> mention to person.name }
        }.distinctBy { (mention, canonical) ->
            ChapterIdentityPlanner.normalizeForIdentity(mention) + "\u0000" +
                ChapterIdentityPlanner.normalizeForIdentity(canonical)
        }
        if (known.isEmpty()) {
            return EventParticipantResolution(emptyList(), KnowledgeConfidence.LOW.name, "none")
        }
        val evidence = ChapterIdentityPlanner.normalizeForIdentity(event.quote)
        val direct = known.filter { (mention, _) ->
            val normalized = ChapterIdentityPlanner.normalizeForIdentity(mention)
            normalized.length >= 2 && evidence.contains(normalized)
        }.map { it.second }.distinct()
        val hints = (event.participants + listOfNotNull(
            event.actorMention.takeIf { it.isNotBlank() },
            event.patientMention.takeIf { it.isNotBlank() },
        )).map(ChapterIdentityPlanner::normalizeForIdentity).filter { it.isNotBlank() }.toSet()
        val hinted = known.filter { (mention, _) ->
            ChapterIdentityPlanner.normalizeForIdentity(mention).let { it.isNotBlank() && it in hints }
        }.map { it.second }.distinct()
        // 证据直接命中时只采用证据中的人物；模型提示只在证据没有直接命中时兜底，
        // 避免把“证据中明确出现的人”和“模型顺带提示的人”一起升级成 HIGH。
        val names = if (direct.isNotEmpty()) direct else hinted
        val unresolved = hints.filter { hint ->
            known.none { (mention, _) ->
                ChapterIdentityPlanner.normalizeForIdentity(mention) == hint
            }
        }
        return when {
            direct.isNotEmpty() -> EventParticipantResolution(
                names = names,
                confidence = KnowledgeConfidence.HIGH.name,
                method = "evidence_name",
            )
            hinted.isNotEmpty() -> EventParticipantResolution(
                names = names,
                confidence = KnowledgeConfidence.MEDIUM.name,
                method = "model_hint",
                unresolvedHints = unresolved,
            )
            else -> EventParticipantResolution(
                names = emptyList(),
                confidence = KnowledgeConfidence.LOW.name,
                method = "none",
                unresolvedHints = unresolved,
            )
        }
    }

    private fun usable(value: String): Boolean =
        value.trim().length >= 2 && KnowledgeNamePolicy.usableAlias(value)
}
