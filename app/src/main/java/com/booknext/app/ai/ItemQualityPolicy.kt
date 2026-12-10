package com.booknext.app.ai

data class ItemQualityFilterResult(
    val kept: List<KnowledgeNamedDraft>,
    val filtered: List<KnowledgeNamedDraft>,
    val decisions: List<ItemQualityDecision> = emptyList(),
)

enum class ItemClass {
    KEY_OBJECT,
    WEAPON,
    DOCUMENT,
    TOOL,
    MEDICINE,
    FOOD,
    CLOTHING,
    FURNITURE,
    TRANSPORT,
    OTHER,
}

enum class ItemImportance {
    KEY,
    NORMAL,
    LOW,
}

data class ItemQualityDecision(
    val item: KnowledgeNamedDraft,
    val itemClass: ItemClass,
    val importance: ItemImportance,
    val accepted: Boolean,
    val eventBound: Boolean,
    val reason: String,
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
        val decisions = ArrayList<ItemQualityDecision>()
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
                decisions += ItemQualityDecision(
                    item = item,
                    itemClass = classify(item.name),
                    importance = ItemImportance.LOW,
                    accepted = false,
                    eventBound = false,
                    reason = "普通生活物品，且未被事件或证据绑定",
                )
            } else {
                kept += item
                decisions += ItemQualityDecision(
                    item = item,
                    itemClass = classify(item.name),
                    importance = if (eventBound || properObject) ItemImportance.KEY else ItemImportance.NORMAL,
                    accepted = true,
                    eventBound = eventBound,
                    reason = when {
                        eventBound -> "被事件或原文证据直接绑定"
                        properObject -> "有专名、书名或剧情物件特征"
                        else -> "未命中普通物品过滤规则"
                    },
                )
            }
        }
        return ItemQualityFilterResult(kept, filtered, decisions)
    }

    fun classify(name: String): ItemClass {
        val normalized = ChapterIdentityPlanner.normalizeForIdentity(name)
        val value = name.trim()
        return when {
            normalized.endsWithAny("剑", "刀", "枪", "弓", "杖", "令牌") -> ItemClass.WEAPON
            value.contains("《") ||
                value.contains("》") ||
                normalized.endsWithAny("信", "日记本", "笔记", "地图", "申请书", "文件", "报纸") ->
                ItemClass.DOCUMENT
            normalized.endsWithAny("药", "片", "丸", "膏") -> ItemClass.MEDICINE
            normalized.endsWithAny("车", "船", "轿") -> ItemClass.TRANSPORT
            normalized.endsWithAny("衣服", "裤子", "鞋", "袄", "围巾", "帽子", "布") ->
                ItemClass.CLOTHING
            normalized.endsWithAny("饭", "汤", "肉", "糖", "面", "菜", "水", "酒") ->
                ItemClass.FOOD
            normalized.endsWithAny("锄头", "扁担", "斗笠", "背篼", "桶", "罐", "工具") ->
                ItemClass.TOOL
            normalized.endsWithAny("柜", "桌", "椅", "床") -> ItemClass.FURNITURE
            value.contains("的") ||
                normalized.endsWithAny("玉佩", "印章", "钥匙") ->
                ItemClass.KEY_OBJECT
            else -> ItemClass.OTHER
        }
    }

    private fun String.endsWithAny(vararg suffixes: String): Boolean =
        suffixes.any(::endsWith)
}
