package com.booknext.app.data.repository

object KnowledgeRankFusion {
    /**
     * 保守融合：FTS 前排保持原顺序，Dense 只能补充尚未占用的尾部位置。
     *
     * 这避免一个弱 Dense 命中把本来正确的 FTS 结果挤出前 10，同时仍保留
     * Dense 找回 FTS 完全漏掉 passage 的能力。
     */
    fun fuseConservative(
        fts: List<KnowledgePassageStoredHit>,
        dense: List<KnowledgePassageStoredHit>,
        limit: Int = Int.MAX_VALUE,
        frozenFts: Int = 5,
        denseSupplementSlots: Int = 2,
        k: Int = 60,
        ftsWeight: Double = 1.0,
        denseWeight: Double = 0.35,
    ): List<KnowledgePassageStoredHit> {
        if (limit <= 0) return emptyList()
        if (dense.isEmpty()) return fts.take(limit)
        val frozenCount = minOf(limit, frozenFts.coerceAtLeast(0), fts.size)
        val frozen = fts.take(frozenCount)
        val used = frozen.mapTo(HashSet()) { it.passageId }
        val ftsIds = fts.mapTo(HashSet()) { it.passageId }
        val supplements = dense.asSequence()
            .filter { it.passageId !in ftsIds && it.passageId !in used }
            .take(denseSupplementSlots.coerceAtLeast(0))
            .toList()
        used += supplements.map { it.passageId }
        val head = frozen + supplements
        val remaining = limit - head.size
        if (remaining <= 0) return head.take(limit)
        val tail = fuse(
            fts = fts.drop(frozenCount),
            dense = dense.filterNot { it.passageId in used },
            limit = remaining,
            k = k,
            ftsWeight = ftsWeight,
            denseWeight = denseWeight,
        )
        return head + tail
    }

    fun fuse(
        fts: List<KnowledgePassageStoredHit>,
        dense: List<KnowledgePassageStoredHit>,
        limit: Int = Int.MAX_VALUE,
        k: Int = 60,
        ftsWeight: Double = 1.0,
        denseWeight: Double = 0.35,
    ): List<KnowledgePassageStoredHit> {
        if (dense.isEmpty()) return fts.take(limit)
        val merged = LinkedHashMap<String, Pair<KnowledgePassageStoredHit, Double>>()
        fts.forEachIndexed { rank, hit ->
            merged[hit.passageId] = hit to (ftsWeight / (k + rank + 1))
        }
        dense.forEachIndexed { rank, hit ->
            val previous = merged[hit.passageId]
            val score = denseWeight / (k + rank + 1)
            merged[hit.passageId] = (previous?.first ?: hit) to ((previous?.second ?: 0.0) + score)
        }
        return merged.values
            .sortedByDescending { it.second }
            .take(limit)
            .map { (hit, score) -> hit.copy(score = score) }
    }
}
