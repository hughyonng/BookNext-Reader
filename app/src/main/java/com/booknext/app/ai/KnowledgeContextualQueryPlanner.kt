package com.booknext.app.ai

import com.booknext.app.data.repository.KnowledgeSnapshot

data class KnowledgeQueryPlan(
    val original: String,
    val parts: List<String>,
    val inheritedSubjects: List<String>,
) {
    val decomposed: Boolean get() = parts.size > 1
}

/**
 * LlamaIndex SubQuestion 模式的轻量确定性版本。
 *
 * 当前不调用 LLM，只做可审计的分句和主语继承。真正接入生产前必须用扩题后的
 * 多证据集证明它优于原始问题。
 */
object KnowledgeContextualQueryPlanner {
    private val pronounLeaders = setOf("他", "她", "其", "该", "此人", "后者", "他们", "她们")

    fun plan(
        snapshot: KnowledgeSnapshot,
        question: String,
    ): KnowledgeQueryPlan {
        val subjects = snapshot.aliases
            .filter { alias ->
                alias.aliasText.length >= 2 &&
                    question.contains(alias.aliasText, ignoreCase = true)
            }
            .groupBy { it.entityId }
            .keys
            .mapNotNull { entityId ->
                snapshot.entities.firstOrNull {
                    it.entityId == entityId && it.entityType == "PERSON"
                }?.canonicalName
            }
            .filter(String::isNotBlank)
            .distinct()
            .take(3)
        return plan(question, subjects)
    }

    fun plan(
        question: String,
        subjects: List<String>,
    ): KnowledgeQueryPlan {
        val rawParts = question
            .split('，', ',', '；', ';', '？', '?')
            .map(String::trim)
            .filter { it.length >= 2 }
        if (rawParts.size <= 1 || subjects.isEmpty()) {
            return KnowledgeQueryPlan(question, listOf(question), subjects)
        }
        val knownNames = subjects.toSet()
        val inherited = subjects.first()
        val parts = rawParts.mapIndexed { index, part ->
            if (index == 0) {
                part
            } else if (part.startsWithAny(pronounLeaders)) {
                "$inherited $part"
            } else if (knownNames.any { part.contains(it, ignoreCase = true) }) {
                part
            } else if (part.length <= 12) {
                "$inherited $part"
            } else {
                part
            }
        }.distinct()
        return KnowledgeQueryPlan(question, parts, subjects)
    }

    private fun String.startsWithAny(values: Set<String>): Boolean =
        values.any(::startsWith)
}
