package com.booknext.app.ai

data class ItemQualityFilterResult(
    val kept: List<KnowledgeNamedDraft>,
    val filtered: List<KnowledgeNamedDraft>,
)

/**
 * 物品价值过滤：在三遍合并后执行。
 *
 * 第一版只过滤明确的日常泛指物；专名、书名、带剧情动作绑定的物品继续保留。
 * 普通物品如果被事件文本或原文证据直接提到，也保留，避免把后续线索误删。
 */
object ItemQualityPolicy {
    private val genericItems = setOf(
        "衣服", "毛线衣", "棉袄", "小花棉袄", "皮袄", "草绿色裤子",
        "草绿色咔叽", "白底细红花布", "红花衣服", "水胶鞋",
        "布包", "包袱", "小包袱", "讲义夹", "纸封",
        "扁担", "斗笠", "背篼", "煤油", "柴油桶", "油罐", "锄头",
        "挂面", "机器挂面", "杂糖", "肘子肉", "红苕汤", "井水", "向阳花",
        "豌豆", "石头", "相片", "照片", "皮子", "机器零件", "鞋底", "顶针",
    )
    private val genericSuffixes = listOf(
        "衣服", "裤子", "鞋", "袄", "围巾", "帽子", "布",
        "汤", "水", "饭", "肉", "糖", "面", "桶", "罐", "包",
        "筐", "背篼", "斗笠", "锄头", "扁担", "纸封",
    )

    fun filter(
        items: List<KnowledgeNamedDraft>,
        events: List<KnowledgeEvidenceCandidate>,
    ): ItemQualityFilterResult {
        val eventText = events.joinToString("\u0000") { event ->
            ChapterIdentityPlanner.normalizeForIdentity(event.text) + "\u0000" +
                ChapterIdentityPlanner.normalizeForIdentity(event.quote)
        }
        val kept = ArrayList<KnowledgeNamedDraft>()
        val filtered = ArrayList<KnowledgeNamedDraft>()
        items.forEach { item ->
            val normalized = ChapterIdentityPlanner.normalizeForIdentity(item.name)
            val eventBound = normalized.isNotBlank() && eventText.contains(normalized)
            val properObject = item.name.contains("《") ||
                item.name.contains("》") ||
                item.name.contains("的") ||
                normalized.endsWithAny(
                    "剑", "刀", "枪", "弓", "杖", "令牌", "玉佩", "印章",
                    "日记本", "笔记", "地图", "药", "钥匙",
                )
            val generic = normalized in genericItems ||
                item.name.trim() in genericItems ||
                normalized.endsWithAny(*genericSuffixes.toTypedArray())
            if (generic && !eventBound && !properObject) {
                filtered += item
            } else {
                kept += item
            }
        }
        return ItemQualityFilterResult(kept, filtered)
    }

    private fun String.endsWithAny(vararg suffixes: String): Boolean =
        suffixes.any(::endsWith)
}
