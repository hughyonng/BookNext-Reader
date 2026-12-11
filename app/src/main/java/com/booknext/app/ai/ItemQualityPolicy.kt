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
    private val nonItemExact = setOf(
        "母鸡", "公鸡", "鸡婆", "黄牛", "水牛", "猪", "狗", "猫",
        "破屋", "灶头", "天地", "金沙江",
        "时辰八字", "袖里乾坤", "太祖长拳", "太祖棒", "天竺佛指", "大金刚掌",
    )
    private val nonItemSuffixes = listOf(
        "江", "河", "湖", "海", "山", "岭", "沟", "坝", "村", "镇",
        "县", "市", "街", "路", "巷", "屋", "房", "院", "场", "店", "楼",
    )
    private val plotActionVerbs = listOf(
        "交给", "交出", "送给", "赠给", "递给", "传给", "抢", "夺", "偷",
        "藏", "埋", "烧", "撕", "砸", "毁", "丢失", "遗失", "捡到", "拾到",
        "买", "卖", "抵押", "交换", "换取", "作为", "当作", "证明", "记录",
        "写下", "签下", "打开", "锁上", "藏有", "藏进", "带走", "留下",
    )
    private val keyRoleSignals = listOf(
        "关键", "重要", "证据", "线索", "信物", "遗物", "定情", "婚约", "遗嘱",
        "凶器", "赃物", "密信", "秘密", "奖品", "纪念", "传家", "祖传", "唯一",
        "藏有", "记录着", "证明", "罪证", "线索物",
        "作用类似", "揭示", "推动", "阻止", "构成", "组成部分",
        "用于制作", "用于施展", "用于替", "召来", "已破", "招阴", "捆住",
    )
    private val genericWeaponNames = setOf(
        "剑", "刀", "枪", "弓", "杖", "长剑", "短剑", "利剑", "宝剑",
        "单刀", "短刀", "钢刀", "弯刀", "快刀", "匕首", "软鞭", "长鞭",
        "铁拐杖", "拐杖", "圆盾", "钢盾", "短箭", "长箭", "黑色小箭",
    )
    private val namedWeaponSuffixes = listOf(
        "剑", "刀", "枪", "弓", "杖", "令牌", "盾", "鞭",
    )
    private val keyObjectSuffixes = listOf(
        "玉佩", "印章", "日记本", "笔记本", "笔记", "地图", "钥匙",
        "密信", "遗书", "情书", "离婚书", "证据", "账本", "账册",
        "拓片", "钿盒", "钿盒子", "金钿小盒", "解药", "灵药",
    )
    private val keyObjectNames = setOf(
        "英雄帖", "乔峰拜上", "玉钗",
    )

    fun filter(
        items: List<KnowledgeNamedDraft>,
        events: List<KnowledgeEvidenceCandidate>,
    ): ItemQualityFilterResult {
        val kept = ArrayList<KnowledgeNamedDraft>()
        val filtered = ArrayList<KnowledgeNamedDraft>()
        val decisions = ArrayList<ItemQualityDecision>()
        items.forEach { item ->
            val normalized = ChapterIdentityPlanner.normalizeForIdentity(item.name)
            val itemClass = classify(item.name)
            val eventBound = normalized.isNotBlank() &&
                events.any { event ->
                    val eventSource = ChapterIdentityPlanner.normalizeForIdentity(
                        event.text + "\u0000" + event.quote,
                    )
                    val index = eventSource.indexOf(normalized)
                    index >= 0 && plotActionVerbs.any { verb ->
                        val start = (index - 12).coerceAtLeast(0)
                        val end = (index + normalized.length + 18).coerceAtMost(eventSource.length)
                        eventSource.substring(start, end).contains(verb)
                    }
                }
            val keyRole = keyRoleSignals.any {
                item.note.contains(it) || item.evidence.contains(it)
            }
            val namedWeapon = itemClass == ItemClass.WEAPON &&
                normalized.length >= 3 &&
                normalized !in genericWeaponNames &&
                normalized.endsWithAny(*namedWeaponSuffixes.toTypedArray())
            val personalPhotograph = (
                item.name.contains("相片") ||
                    item.name.contains("照片")
                ) &&
                item.name.contains("的")
            val properObject = item.name.contains("《") ||
                item.name.contains("》") ||
                normalized in keyObjectNames ||
                normalized.endsWithAny(*keyObjectSuffixes.toTypedArray()) ||
                namedWeapon ||
                personalPhotograph
            val generic = normalized in genericItems ||
                item.name.trim() in genericItems ||
                normalized.endsWithAny(*genericSuffixes.toTypedArray())
            val ordinaryClass = itemClass in setOf(
                ItemClass.FOOD,
                ItemClass.CLOTHING,
                ItemClass.FURNITURE,
                ItemClass.TOOL,
                ItemClass.TRANSPORT,
            )
            val notAnItem = normalized in nonItemExact ||
                normalized.endsWithAny(*nonItemSuffixes.toTypedArray())
            if (notAnItem || (!eventBound && !keyRole && !properObject)) {
                filtered += item
                decisions += ItemQualityDecision(
                    item = item,
                    itemClass = itemClass,
                    importance = ItemImportance.LOW,
                    accepted = false,
                    eventBound = eventBound,
                    reason = when {
                        notAnItem -> "地点、动物或建筑被误分类为物品"
                        generic || ordinaryClass -> "普通生活物品，缺少专名或关键剧情作用"
                        else -> "缺少专名、关键作用或剧情动作依据"
                    },
                )
            } else {
                kept += item
                val keyImportance = keyRole || properObject
                decisions += ItemQualityDecision(
                    item = item,
                    itemClass = itemClass,
                    importance = if (keyImportance) {
                        ItemImportance.KEY
                    } else {
                        ItemImportance.NORMAL
                    },
                    accepted = true,
                    eventBound = eventBound,
                    reason = when {
                        keyRole -> "名称或说明包含关键作用特征"
                        properObject -> "有专名、书名或剧情物件特征"
                        eventBound -> "被剧情动作绑定，作为阶段性重要物品保留"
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
            normalized.endsWithAny("剑", "刀", "枪", "弓", "杖", "令牌", "盾", "鞭", "匕首") ->
                ItemClass.WEAPON
            value.contains("相片") || value.contains("照片") ->
                if (value.contains("的")) ItemClass.KEY_OBJECT else ItemClass.OTHER
            value.contains("《") ||
                value.contains("》") ||
                normalized.endsWithAny(
                    "密信", "日记本", "笔记本", "笔记", "地图", "申请书", "文件",
                    "报纸", "表", "草稿", "遗书", "情书", "离婚书", "账本", "账册",
                ) ->
                ItemClass.DOCUMENT
            normalized.endsWithAny("药", "片", "丸", "膏") -> ItemClass.MEDICINE
            normalized.endsWithAny("车", "船", "轿") -> ItemClass.TRANSPORT
            normalized.endsWithAny("衣服", "裤子", "鞋", "袄", "围巾", "帽子", "布", "哔叽") ->
                ItemClass.CLOTHING
            normalized.endsWithAny("饭", "汤", "肉", "糖", "面", "菜", "水", "酒") ->
                ItemClass.FOOD
            normalized.endsWithAny("锄头", "扁担", "斗笠", "背篼", "桶", "罐", "工具") ->
                ItemClass.TOOL
            normalized.endsWithAny("柜", "桌", "椅", "床") -> ItemClass.FURNITURE
            normalized.endsWithAny("玉佩", "印章", "钥匙", "钿盒", "金钿小盒") ->
                ItemClass.KEY_OBJECT
            else -> ItemClass.OTHER
        }
    }

    private fun String.endsWithAny(vararg suffixes: String): Boolean =
        suffixes.any(::endsWith)
}
