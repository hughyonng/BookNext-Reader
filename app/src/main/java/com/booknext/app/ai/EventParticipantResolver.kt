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
        narrator: KnowledgeNarratorIdentity? = null,
    ): EventParticipantResolution {
        val participantCharacters = if (narrator == null) {
            characters
        } else {
            characters + KnowledgeNamedDraft(
                name = narrator.name,
                note = "第一人称叙述者",
                evidence = narrator.evidence,
                aliases = FIRST_PERSON_MENTIONS.toList(),
            )
        }
        val known = participantCharacters.flatMap { person ->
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
        val eventText = ChapterIdentityPlanner.normalizeForIdentity(event.text)
        val direct = known.filter { (mention, _) ->
            val normalized = ChapterIdentityPlanner.normalizeForIdentity(mention)
            mentionUsable(mention, normalized) && evidence.contains(normalized)
        }.map { it.second }.distinct()
        val hints = (event.participants + listOfNotNull(
            event.actorMention.takeIf { it.isNotBlank() },
            event.patientMention.takeIf { it.isNotBlank() },
        )).map(ChapterIdentityPlanner::normalizeForIdentity).filter { it.isNotBlank() }.toSet()
        val hinted = known.filter { (mention, _) ->
            ChapterIdentityPlanner.normalizeForIdentity(mention).let { it.isNotBlank() && it in hints }
        }.map { it.second }.distinct()
        // 证据已经命中人物时，只补模型明确提示且同时出现在事件描述中的第二参与者；
        // 例如证据是“张哈子说”，事件描述里明确有赵子文，可以把赵子文补进来。
        val supplementalHints = if (direct.isEmpty()) {
            emptyList()
        } else {
            known.filter { (mention, canonical) ->
                canonical !in direct &&
                    ChapterIdentityPlanner.normalizeForIdentity(mention) in hints &&
                    mentionUsable(mention, ChapterIdentityPlanner.normalizeForIdentity(mention)) &&
                    (evidence.contains(ChapterIdentityPlanner.normalizeForIdentity(mention)) ||
                        eventText.contains(ChapterIdentityPlanner.normalizeForIdentity(mention)))
            }.map { it.second }.distinct()
        }
        val names = (direct + supplementalHints).distinct().ifEmpty { hinted }
        val unresolved = hints.filter { hint ->
            known.none { (mention, _) ->
                ChapterIdentityPlanner.normalizeForIdentity(mention) == hint
            }
        }
        return when {
            direct.isNotEmpty() && supplementalHints.isEmpty() -> EventParticipantResolution(
                names = names,
                confidence = KnowledgeConfidence.HIGH.name,
                method = "evidence_name",
            )
            names.isNotEmpty() -> EventParticipantResolution(
                names = names,
                confidence = KnowledgeConfidence.MEDIUM.name,
                method = if (direct.isEmpty()) "model_hint" else "evidence_and_text_hint",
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
        value.trim() in FIRST_PERSON_MENTIONS || (
            value.trim().length >= 2 &&
                KnowledgeNamePolicy.usableAlias(value)
            )

    private fun mentionUsable(mention: String, normalized: String): Boolean =
        normalized.length >= 2 || mention.trim() in FIRST_PERSON_MENTIONS

    private val FIRST_PERSON_MENTIONS = setOf("我", "俺", "咱")
}
