package com.booknext.app.data.repository

object KnowledgeRankFusion {
    fun fuse(
        fts: List<KnowledgePassageStoredHit>,
        dense: List<KnowledgePassageStoredHit>,
        limit: Int = Int.MAX_VALUE,
        k: Int = 60,
    ): List<KnowledgePassageStoredHit> {
        if (dense.isEmpty()) return fts.take(limit)
        val merged = LinkedHashMap<String, Pair<KnowledgePassageStoredHit, Double>>()
        fts.forEachIndexed { rank, hit ->
            merged[hit.passageId] = hit to (1.0 / (k + rank + 1))
        }
        dense.forEachIndexed { rank, hit ->
            val previous = merged[hit.passageId]
            val score = 1.0 / (k + rank + 1)
            merged[hit.passageId] = (previous?.first ?: hit) to ((previous?.second ?: 0.0) + score)
        }
        return merged.values
            .sortedByDescending { it.second }
            .take(limit)
            .map { (hit, score) -> hit.copy(score = score) }
    }
}
