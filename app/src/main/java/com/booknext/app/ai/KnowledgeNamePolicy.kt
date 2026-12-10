package com.booknext.app.ai

/** 知识实体名和别名的统一清洗规则。 */
object KnowledgeNamePolicy {
    private val placeholders = setOf("无", "暂无", "未知", "不详", "待定", "未命名")
    private val genericTitles = setOf(
        "殿下", "王子", "公主", "大人", "先生", "小姐", "女士",
        "主教", "大主教", "祭司", "神官", "国王", "女王", "首领", "队长",
    )
    private val genericPeople = setOf(
        "老汉", "姑娘", "大娘", "小孩", "男人", "女人", "众人", "大家",
        "顾主", "顾主们", "娃子", "小猪", "小胡子", "同志们", "人们",
        "王后", "国王", "女王", "王子", "公主", "骑士", "首席骑士", "猎户",
        "侍女", "卫兵", "士兵", "大臣", "助理", "官员", "长老", "领主",
        "夫人", "大人", "队长", "组长", "支书", "团支书", "代理支书",
    )
    private val genericFactions = setOf(
        "党的", "控制", "赶场", "力量", "组织", "势力", "队伍",
    )
    private val genericItems = setOf(
        "希望", "控制", "情况", "事情", "问题", "意见", "消息", "时间",
        "力量", "生命", "世界", "书籍", "东西", "衣服", "纸条", "点心",
        "矿石", "食物", "水", "钱", "票子", "物品", "工具",
    )
    private val firstPersonAliases = setOf("我", "俺", "咱")
    private val factionSuffixes = listOf(
        "党委", "党支部", "支部", "教会", "教廷", "王国", "帝国", "公国",
        "联邦", "联盟", "同盟", "公司", "商会", "议会", "委员会", "指挥部",
        "军队", "兵团", "军团", "骑士团", "教团", "家族", "城邦",
        "党", "军", "部", "局", "队", "团", "宗", "门", "派", "帮", "会", "族",
    )

    fun splitNames(raw: String, type: String): List<String> {
        val normalizedType = normalizeType(type)
        // 人名可能合法包含「，」「、」「/」，只按模型约定输出的人名分隔符拆。
        val delimiters = if (normalizedType == "PERSON") charArrayOf('|')
        else charArrayOf('|', '；', ';', '、', '，', ',', '/')
        return raw.split(*delimiters)
            .map { it.trim() }
            .filter { usableEntityName(it, normalizedType) }
            .distinct()
    }

    fun usableEntityName(name: String): Boolean {
        return name.trim() !in firstPersonAliases && usableAlias(name)
    }

    fun usableEntityName(name: String, type: String): Boolean {
        if (name.trim() in firstPersonAliases) return false
        if (!usableAlias(name)) return false
        val normalized = ChapterIdentityPlanner.normalizeForIdentity(name)
        return when (normalizeType(type)) {
            "PERSON" -> {
                normalized !in genericPeople &&
                    !Regex("""^[一二三四五六七八九十百千万0-9]+王子$""").matches(normalized)
            }
            "FACTION" -> {
                normalized !in genericFactions &&
                    !normalized.endsWith("的") &&
                    factionSuffixes.any(normalized::endsWith)
            }
            "ITEM" -> normalized !in genericItems
            else -> true
        }
    }

    /** 本地小模型常见称呼/错字归一；返回空串表示不应作为实体。 */
    fun canonicalLocalName(name: String, type: String): String {
        var clean = name.trim()
        if (!usableEntityName(clean, type)) return ""
        // 小模型常把相邻汉字重复输出，例如“郑百百如”“金顺玉玉大娘”。
        clean = clean.replace(Regex("""([\p{IsHan}])\1"""), "$1")
        if (normalizeType(type) == "PERSON") {
            if (Regex("""^[一二三四五六七八九十]+姑娘$""").matches(clean)) return ""
            if (Regex("""^[一二三四五六七八九十百千万0-9]+王子$""").matches(clean)) return ""
            clean = clean.replace(Regex("""^[一二三四五六七八九十]+姑娘(.+)$"""), "$1")
            clean = clean.replace(Regex("""^(.+?)老汉$"""), "$1")
        }
        return clean.trim().takeIf { usableEntityName(it, type) }.orEmpty()
    }

    fun usableAlias(alias: String): Boolean {
        val clean = alias.trim()
        if (clean in firstPersonAliases) return true
        if (clean.length < 2) return false
        if (clean in placeholders || clean in genericTitles) return false
        return ChapterIdentityPlanner.normalizeForIdentity(clean).isNotBlank()
    }

    fun normalizeType(type: String): String = when (type.trim().uppercase()) {
        "CHAR", "CHARACTER", "CHARACTERS", "PERSON", "PEOPLE" -> "PERSON"
        "LOC", "LOCATION", "LOCATIONS", "PLACE", "PLACES" -> "PLACE"
        "ORG", "ORGANIZATION", "ORGANIZATIONS", "FACTION", "FACTIONS", "FORCE" -> "FACTION"
        "OBJECT", "OBJECTS", "ITEM", "ITEMS" -> "ITEM"
        else -> type.trim().uppercase()
    }
}
