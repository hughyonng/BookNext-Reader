package com.booknext.app.ai

import com.booknext.app.data.local.db.KnowledgeConfidence
import com.booknext.app.data.local.db.KnowledgeType

data class KnowledgeEvidenceCandidate(
    /** 逐字摘自所属章节、可供代码核对的证据短句。 */
    val quote: String,
    /** 模型概括出的事件描述；为空时退回 [quote]。 */
    val text: String = quote,
    val participants: List<String> = emptyList(),
    val knowledgeType: String = KnowledgeType.EXPLICIT.name,
    val confidence: String = KnowledgeConfidence.HIGH.name,
    val actorMention: String = "",
    val patientMention: String = "",
    val eventType: String = "ACTION",
    val importance: String = "NORMAL",
    val charStart: Long = 0L,
    val charEnd: Long = 0L,
)

data class KnowledgeChapterDraft(
    val chapterIndex: Int,
    val summary: String,
    val summaryEvidence: String,
    val events: List<KnowledgeEvidenceCandidate>,
    val characters: List<KnowledgeNamedDraft>,
    val places: List<KnowledgeNamedDraft>,
    val factions: List<KnowledgeNamedDraft>,
    val items: List<KnowledgeNamedDraft>,
    val eventsConfirmedEmpty: Boolean = false,
    val endAnchor: String = "",
)

data class KnowledgeNamedDraft(
    val name: String,
    val note: String,
    val evidence: String,
    val aliases: List<String> = emptyList(),
    val knowledgeType: String = KnowledgeType.EXPLICIT.name,
    val confidence: String = KnowledgeConfidence.HIGH.name,
    val charStart: Long = 0L,
    val charEnd: Long = 0L,
)

data class KnowledgeChunkDraft(
    val blockSummary: String?,
    val chapters: List<KnowledgeChapterDraft>,
    val issues: List<String> = emptyList(),
)

/**
 * V2 分块抽取协议。使用 XML 风格标签替代斜杠分隔；解析器逐章提取并校验章节编号和证据短语。
 */
object KnowledgeChunkPrompts {
    /** V2 分块抽取协议和解析格式版本；用于尝试审计与断点缓存失效。 */
    const val PROMPT_VERSION = 10
    const val SCHEMA_VERSION = 6

    private val chapterRegex = Regex(
        """(?is)<CH\s+[^>]*?\bid\s*=\s*["']?(\d+)["']?[^>]*>(.*?)(?=<CH\s+[^>]*?\bid\s*=|</BLOCK>|$)""",
    )
    private val blockSummaryRegex = Regex("""(?is)<BLOCK_SUMMARY>(.*?)</BLOCK_SUMMARY>""")
    private val summaryRegex = Regex("""(?is)<SUMMARY(?:\s+[^>]*)?>(.*?)</SUMMARY>""")
    private val eventRegex = Regex("""(?is)<EVENT(?:\s+[^>]*)?>(.*?)</EVENT>""")
    private val noEventsRegex = Regex("""(?is)<NO_EVENTS\s*/>""")
    private val namedRegex = Regex("""(?is)<(CHAR|PLACE|FACTION|ITEM)\s+([^>]*?)/?>""")
    private val attrRegex = Regex("""([A-Za-z_][A-Za-z0-9_-]*)\s*=\s*["']([^"']*)["']""")

    fun messages(
        title: String,
        author: String,
        chapters: List<BookChapter>,
        includeBlockSummary: Boolean,
        includeEvents: Boolean = true,
    ): List<ChatMessage> {
        val sys = """
            你是在给电子书建立可核对的结构化知识，不是在聊天。
            只允许使用用户给出的章节原文。不得补充书外知识，不得猜测，不得把一章的人物或事件写到另一章。
            ${if (includeEvents) """
             每个事件必须提供一个 evidence 属性，值必须是所属章节原文中 6～40 字的连续短句，
            必须逐字复制，不得改写、拼接、概括或使用省略号；无法逐字复制时不要输出该事件。
             actor/patient 填原文中出现的人物提及，event_type 填 action/dialogue/conflict/travel/discovery/state_change。
            事件按改变情节、人物关系、目标、处境或认知的完整场景合并，不要把一个场景拆成走路、坐下、看人、
            穿衣、吃饭、问好、开门等连续微动作。事件数量不是配额，完全由原文中独立状态变化的数量决定；
            过渡分节可以没有事件，信息密集分节也可以有较多事件。删去重复敲门、寒暄、日常起居和没有后续影响的动作。
            如果本章确实没有具体事件，必须在对应 CH 内输出 <NO_EVENTS/>；有有效 EVENT 时不要输出该标记。
            """.trimIndent() else """
            本轮是本地基础知识首轮：不要输出 EVENT，等后续按需补齐事件。
            CHAR 只输出有具体姓名的单个人物，不输出“王子、王后、骑士、猎户、顾主、老汉、姑娘”等身份或泛称。
            如果本章采用第一人称叙述，必须把叙述者输出为 CHAR；原文出现姓名或称呼时 name 使用原文称呼，
            并在 aliases 中加入“我”“俺”“咱”等本章实际使用的第一人称写法。不要只输出“我”而省略叙述者实体。
            FACTION 只输出可识别的组织、机构、教会、军团、家族或国家，不输出动作、状态和描述短语。
            ITEM 输出本章可单独指认、且可能参与后续剧情的物品候选：有专名，或被获得、失去、交接、
            藏匿、毁坏、作为证据或线索使用。普通衣物、饭菜、家具只有在故事明确赋予上述作用时输出；
            没有个别作用的背景物不要输出。
            """.trimIndent()}
            实体 name 必须是本章原文中实际出现、可直接逐字定位的单一专名。
            不要把两个名字拼成一个实体，不要给地点附加“附近、山顶、地下、二层”等修饰，
            也不要把“某某的队伍”“某某的势力”“某某的旗帜”这类描述性短语当成专名。
            如果模型只记得别名或概括名，但原文没有完全相同写法，就不要输出该实体。
            participants 只能使用本章原文出现的 CHAR 名称。
            ITEM 输出剧情物品候选，而不是在第一次出现时判定它是否重要。候选包括有专名的武器、信物、
            密信、文书或证据，也包括虽然名称普通、但在本章被获得、失去、交接、赠送、购买、争夺、隐藏、
            毁坏、作为罪证或线索使用的物件。名称和 note 必须描述原文里这个具体物件及其本章作用。
            没有个别作用、只用于环境铺陈的衣服、食物、餐具、家具、农具、牲畜和普通生活用品不要输出。
            即使是普通物件，只要发生了上述状态动作，也应作为候选输出，后续由质量分级决定是否进入核心图谱。
            地点、人物、动物、植物、抽象概念和机构不能放进 ITEM。
            SUMMARY、人物、地点、势力、物品不要输出 evidence，也不要重复粘贴原文供核对。
            knowledge_type 只能是 explicit / inferred / uncertain；confidence 只能是 high / medium / low。
            只输出指定 XML，不输出其他说明。
        """.trimIndent()
        val user = buildString {
            if (title.isNotBlank()) append("<BOOK title=\"").append(escapeAttr(title)).append("\"/>\n")
            if (author.isNotBlank()) append("<AUTHOR name=\"").append(escapeAttr(author)).append("\"/>\n")
            append("<CHAPTERS>\n")
            chapters.sortedBy { it.index }.forEachIndexed { position, chapter ->
                append("<SOURCE id=\"").append(position + 1).append("\" title=\"")
                    .append(escapeAttr(chapter.title)).append("\">\n")
                append(chapter.text.trim()).append("\n</SOURCE>\n")
            }
            append("</CHAPTERS>\n")
            append(
                """
                请输出：
                ${if (includeBlockSummary) "<BLOCK_SUMMARY>本块 10 章的阶段主线，不得跨出本块</BLOCK_SUMMARY>" else ""}
                <CH id="对应 SOURCE 的 id（1、2、3…）" end_anchor="本章末尾6～30字的连续原文">
                  <SUMMARY>本章 100~150 字摘要</SUMMARY>
                  ${if (includeEvents) """<EVENT evidence="从本章原文逐字复制的6~40字短句" participants="人物A|人物B" actor="人物A" patient="人物B" event_type="action" type="explicit" confidence="high">一个具体事件</EVENT>""" else ""}
                  <CHAR name="人物名" aliases="别名A|别名B" role="本章身份/关系" type="explicit" confidence="high"/>
                  <PLACE name="地点" type="explicit" confidence="high"/>
                  <FACTION name="势力" type="explicit" confidence="high"/>
                  <ITEM name="关键物品或专名" note="对剧情的具体作用" type="explicit" confidence="high"/>
                </CH>
                每个 SOURCE id 必须且只能输出一个 CH；不得缺章、不得重复、不得改变 id 顺序。
                没有某类内容就不输出该类标签。${if (includeEvents) "事件确实为零时必须输出 <NO_EVENTS/>；只有 EVENT 需要原创文证据；" else ""}不要输出“原文短句”、省略号或跨章引用。
                如果某个实体或事件无法确认确实是原文内容，宁可不输出，也不要猜测。
                如果本章没有任何符合条件的 EVENT，必须只输出 <CH id="对应 SOURCE id"><NO_EVENTS/></CH>。
                """.trimIndent(),
            )
        }
        return listOf(ChatMessage("system", sys), ChatMessage("user", user))
    }

    /**
     * 速度模式的三遍协议。每次只处理一章，字段少、输出短，失败时只补当前这一遍。
     */
    fun localPassMessages(
        title: String,
        author: String,
        chapter: BookChapter,
        pass: KnowledgeLocalPass,
        knownCharacters: List<String> = emptyList(),
    ): List<ChatMessage> {
        val passRule = when (pass) {
            KnowledgeLocalPass.SUMMARY_AND_CHARACTERS -> """
                本轮只提取本章摘要和主要人物。
                - SUMMARY：100～150 字，概括本章发生的事。
                - CHAR：只输出有具体姓名的单个人物，列出原文出现过的别名和本章身份。
                - 如果本章采用第一人称叙述，必须输出叙述者；原文姓名或称呼填入 name，
                  aliases 加入“我”“俺”“咱”等本章实际使用的第一人称写法。
                - 不输出地点、势力、物品和事件。
            """.trimIndent()
            KnowledgeLocalPass.WORLD_ENTITIES -> """
                本轮只补地点、势力、物品和上一轮遗漏的人物。若没有任何新增实体，必须在 CH 内只写 <NO_ENTITIES/>。
                - PLACE：只输出原文中出现的具体地名。
                - FACTION：只输出可识别的国家、家族、教会、军团、组织或机构。
                - ITEM：输出可单独指认的剧情物品候选。除专名物品外，普通物件只要被获得、失去、交接、
                  赠送、购买、争夺、隐藏、毁坏、作为证据或线索使用，也要输出；纯背景衣物、食物和家具不要输出。
                - CHAR：补漏掉的有名人物；如果已知人物出现新别名，可用原名再输出一次并填写新别名。
                - 不输出 SUMMARY 和 EVENT。
            """.trimIndent()
            KnowledgeLocalPass.EVENTS -> """
                本轮只提取改变剧情状态的重要事件。每个事件至少有一个本章原文出现的有名人物参与；
                单人做出的决定、发现、求助、投河、分财、恢复职务等也可以是重要事件，不要因为只有一个人物就漏掉。
                - 事件必须至少改变一项：人物关系、人物认知、目标或决定、资源归属、身份地位、身体状态、剧情处境。
                - 只有动作、对话、情绪或场景转换、但没有产生上述状态变化的，不算事件。
                - 不要把同一场景拆成走路、坐下、开门、寒暄、穿衣、吃饭等连续微动作。
                - 不设每章事件数量配额；只按实际发生的独立状态变化输出，不要为了凑数或节省输出而增删事件。
                - 每个 EVENT 的 evidence 必须是本章原文中 6～40 字的连续短句，逐字复制。
                - participants 只填写本章原文出现的有名人物，用 | 分隔。
                - 如果原文用“我/俺/咱”指叙述者，且已知人物别名包含该写法，participants 填归一后的人物名，不要填“我”。
                - actor/patient 填写原文中出现的人物提及，不能猜代词指代。
                - event_type 只能是 action/dialogue/conflict/travel/discovery/state_change。
                - 本章确实没有任何符合条件的事件时，输出 <NO_EVENTS/>；不要省略该标记。
                - evidence 不得改写、拼接、概括或使用省略号；无法逐字复制就不要输出。
                - 不输出 SUMMARY、CHAR、PLACE、FACTION 和 ITEM。
            """.trimIndent()
        }
        val output = when (pass) {
            KnowledgeLocalPass.SUMMARY_AND_CHARACTERS -> """
                <CH id="1">
                  <SUMMARY>本章 100~150 字摘要</SUMMARY>
                  <CHAR name="人物名" aliases="别名A|别名B" role="本章身份"/>
                </CH>
            """.trimIndent()
            KnowledgeLocalPass.WORLD_ENTITIES -> """
                <CH id="1">
                  <CHAR name="新人物或已知人物原名" aliases="原文出现过的别名" role="本章身份"/>
                  <PLACE name="原文出现的地名"/>
                  <FACTION name="原文出现的势力或组织"/>
                  <ITEM name="具体物品候选或专名" note="在本章发生的具体作用或状态动作"/>
                </CH>
            """.trimIndent()
            KnowledgeLocalPass.EVENTS -> """
                <CH id="1">
                  <EVENT evidence="从本章原文逐字复制的6~40字短句" participants="人物A" actor="人物A" patient="" event_type="state_change">一个改变状态的具体事件</EVENT>
                </CH>
            """.trimIndent()
        }
        val known = if (
            pass in setOf(KnowledgeLocalPass.WORLD_ENTITIES, KnowledgeLocalPass.EVENTS) &&
            knownCharacters.isNotEmpty()
        ) {
            "上一轮已提取的主要人物：" + knownCharacters.distinct().joinToString("、") + "\n"
        } else {
            ""
        }
        val sys = """
            你是在给电子书建立可核对的结构化知识，不是在聊天。
            只允许使用用户给出的这一章原文。不得补充书外知识，不得猜测，不得把其他章节的内容写进本章。
            实体 name 必须是本章原文中实际出现、可直接逐字定位的单一专名。
            不要输出占位词、身份泛称、动作、状态或描述性短语。
            只输出指定 XML，不输出解释、Markdown 或思考过程。
            $passRule
        """.trimIndent()
        val user = buildString {
            if (title.isNotBlank()) append("<BOOK title=\"").append(escapeAttr(title)).append("\"/>\n")
            if (author.isNotBlank()) append("<AUTHOR name=\"").append(escapeAttr(author)).append("\"/>\n")
            append("<SOURCE id=\"1\" title=\"").append(escapeAttr(chapter.title)).append("\">\n")
            append(chapter.text.trim()).append("\n</SOURCE>\n")
            if (known.isNotBlank()) append(known)
            append("请只输出：\n").append(output).append('\n')
            append("必须输出唯一一个 CH，id 固定为 1。没有对应内容就不输出该类标签。")
            if (pass == KnowledgeLocalPass.EVENTS) {
                append("如果本章没有任何符合条件的 EVENT，必须严格输出：")
                append("<CH id=\"1\"><NO_EVENTS/></CH>")
            }
        }
        return listOf(ChatMessage("system", sys), ChatMessage("user", user))
    }

    /** 一次只判断“有没有具体事件”的聚焦复核，避免完整输出协议里顺带漏写 NO_EVENTS。 */
    fun eventPresenceMessages(
        title: String,
        author: String,
        chapter: BookChapter,
    ): List<ChatMessage> {
        val system = """
            你只负责判断这一章原文是否存在至少一个具体的剧情事件。
            只使用用户给出的原文，不得补充书外知识，不得猜测。
            具体事件必须有原文中实际出现的人物参与，并至少改变一项：人物关系、人物认知、
            目标或决定、资源归属、身份地位、身体状态或剧情处境。
            纯环境描写、背景说明、抒情、目录、版权和总结不算事件。
            只输出以下两种标签之一，不要输出解释、Markdown 或其他 XML：
            <EVENT_STATUS>PRESENT</EVENT_STATUS>
            <EVENT_STATUS>NONE</EVENT_STATUS>
            如果不确定，也必须选择更保守的 NONE。
        """.trimIndent()
        val user = buildString {
            if (title.isNotBlank()) append("<BOOK title=\"").append(escapeAttr(title)).append("\"/>\n")
            if (author.isNotBlank()) append("<AUTHOR name=\"").append(escapeAttr(author)).append("\"/>\n")
            append("<SOURCE id=\"1\" title=\"").append(escapeAttr(chapter.title)).append("\">\n")
            append(chapter.text.trim()).append("\n</SOURCE>")
        }
        return listOf(ChatMessage("system", system), ChatMessage("user", user))
    }

    /**
     * 事件补提取协议：模型只返回原句 ID，代码负责把 ID 回填成逐字原文和字符范围。
     * 这避免模型复制引号、截断 evidence 或改写原文导致整条事件被丢弃。
     */
    fun eventCandidateMessages(
        title: String,
        author: String,
        chapter: BookChapter,
        sentences: List<KnowledgeSentenceSlice>,
    ): List<ChatMessage> {
        val system = """
            你只从给定的原句列表中提取具体剧情事件。
            每个事件必须使用一个原句 id，不能自己复制、改写或拼接原文。
            事件描述要简洁具体；participants/actor/patient 只填写原句中有名有姓的人物提及。
            event_type 只能是 action/dialogue/conflict/travel/discovery/state_change。
            输出所有满足状态变化定义的事件，不设数量配额；同一事件不要拆成多条，不要逐句罗列普通动作。
            如果没有任何符合条件的完整事件，输出 <NO_EVENTS/>。
            只输出 XML，不输出解释或 Markdown。
        """.trimIndent()
        val user = buildString {
            if (title.isNotBlank()) append("<BOOK title=\"").append(escapeAttr(title)).append("\"/>\n")
            if (author.isNotBlank()) append("<AUTHOR name=\"").append(escapeAttr(author)).append("\"/>\n")
            append("<SENTENCES chapter=\"").append(escapeAttr(chapter.title)).append("\">\n")
            sentences.forEach { sentence ->
                append("<S id=\"").append(sentence.id).append("\">")
                    .append(escapeText(sentence.text))
                    .append("</S>\n")
            }
            append("</SENTENCES>\n")
            append(
                """
                每个事件输出一行：
                <EVENT sentence="原句id" participants="人物A|人物B" actor="人物A" patient="人物B" event_type="action">一个具体事件</EVENT>
                没有任何事件时只输出 <NO_EVENTS/>。
                不要输出没有 sentence id 的事件。
                """.trimIndent(),
            )
        }
        return listOf(ChatMessage("system", system), ChatMessage("user", user))
    }

    fun parse(raw: String, expectedChapterIds: List<Int>): KnowledgeChunkDraft {
        val issues = ArrayList<String>()
        val parsed = LinkedHashMap<Int, KnowledgeChapterDraft>()
        val expected = expectedChapterIds.sorted()
        val idToChapter = expected.mapIndexed { index, chapterIndex -> (index + 1) to chapterIndex }.toMap()
        chapterRegex.findAll(raw).forEach { match ->
            val rawId = match.groupValues[1].toIntOrNull()
            val body = match.groupValues[2]
            val endAnchor = attrs(match.groupValues[0].substringBefore('>'))
                .get("end_anchor").orEmpty().trim()
            // 新协议使用批内 1..N；兼容旧协议偶尔返回的真实章节下标。
            val id = rawId?.let { raw ->
                val local = idToChapter[raw]
                when {
                    local != null && local !in parsed -> local
                    raw in expected -> raw
                    local != null -> local
                    else -> null
                }
            }
            if (id == null) {
                issues += "无法解析章节 id"
                return@forEach
            }
            if (id in parsed) issues += "章节 $id 重复输出"
            val summary = summaryRegex.find(body)?.groupValues?.get(1)?.stripTags()?.trim().orEmpty()
            val summaryEvidence = summaryRegex.find(body)?.value?.let(::attrs)?.get("evidence").orEmpty()
            if (summary.isBlank()) issues += "章节 $id 缺少 SUMMARY"
            val eventsConfirmedEmpty = noEventsRegex.containsMatchIn(body)
            val events = eventRegex.findAll(body).mapNotNull { m ->
                val quote = attrs(m.value)["evidence"].orEmpty()
                val text = m.groupValues[1].stripTags().trim()
                if (text.isBlank() || quote.isBlank()) {
                    issues += "章节 $id 有事件缺少正文或 evidence"
                    null
                } else {
                    KnowledgeEvidenceCandidate(
                        quote = quote,
                        text = text,
                        participants = splitMultiValue(attrs(m.value)["participants"].orEmpty()),
                        knowledgeType = (attrs(m.value)["knowledge_type"] ?: attrs(m.value)["type"])
                            .orEmpty().validType(),
                        confidence = attrs(m.value)["confidence"].orEmpty().validConfidence(),
                        actorMention = attrs(m.value)["actor"].orEmpty().trim(),
                        patientMention = attrs(m.value)["patient"].orEmpty().trim(),
                        eventType = attrs(m.value)["event_type"].orEmpty().validEventType(),
                        importance = attrs(m.value)["importance"].orEmpty().validImportance(),
                    )
                }
            }.toList()
            val named = namedRegex.findAll(body).mapNotNull { m ->
                val tag = m.groupValues[1].uppercase()
                val a = attrs(m.value)
                val name = a["name"].orEmpty().trim()
                val evidence = a["evidence"].orEmpty().trim()
                if (name.isBlank()) {
                    issues += "章节 $id 的 $tag 缺少 name"
                    null
                } else {
                    tag to KnowledgeNamedDraft(
                        name = name,
                        note = a["role"] ?: a["note"].orEmpty(),
                        evidence = evidence,
                        aliases = splitMultiValue(a["aliases"].orEmpty()),
                        knowledgeType = a["type"].orEmpty().validType(),
                        confidence = a["confidence"].orEmpty().validConfidence(),
                    )
                }
            }.flatMap { (tag, named) ->
                KnowledgeNamePolicy.splitNames(named.name, tag).map { splitName ->
                    tag to named.copy(name = splitName)
                }
            }.toList()
            parsed[id] = KnowledgeChapterDraft(
                chapterIndex = id,
                summary = summary,
                summaryEvidence = summaryEvidence,
                events = events,
                characters = named.filter { it.first == "CHAR" }.map { it.second },
                places = named.filter { it.first == "PLACE" }.map { it.second },
                factions = named.filter { it.first == "FACTION" }.map { it.second },
                items = named.filter { it.first == "ITEM" }.map { it.second },
                eventsConfirmedEmpty = eventsConfirmedEmpty,
                endAnchor = endAnchor,
            )
        }
        val actual = parsed.keys.sorted()
        if (actual != expected) issues += "章节集合不一致：期望=$expected 实际=$actual"
        val block = blockSummaryRegex.find(raw)?.groupValues?.get(1)?.stripTags()?.trim()
        return KnowledgeChunkDraft(block, expected.mapNotNull { parsed[it] }, issues)
    }

    private fun String.validType(): String {
        val v = uppercase()
        return if (v in setOf(KnowledgeType.EXPLICIT.name, KnowledgeType.INFERRED.name, KnowledgeType.UNCERTAIN.name)) v else KnowledgeType.EXPLICIT.name
    }

    private fun String.validConfidence(): String {
        val v = uppercase()
        return if (v in setOf(KnowledgeConfidence.HIGH.name, KnowledgeConfidence.MEDIUM.name, KnowledgeConfidence.LOW.name)) {
            v
        } else {
            KnowledgeConfidence.HIGH.name
        }
    }

    private fun String.validEventType(): String {
        val value = uppercase()
        return if (value in setOf("ACTION", "DIALOGUE", "CONFLICT", "TRAVEL", "DISCOVERY", "STATE_CHANGE")) {
            value
        } else {
            "ACTION"
        }
    }

    private fun String.validImportance(): String {
        val value = uppercase()
        return if (value in setOf("KEY", "NORMAL", "MINOR")) value else "NORMAL"
    }

    private fun attrs(tag: String): Map<String, String> =
        attrRegex.findAll(tag).associate { it.groupValues[1].lowercase() to unescape(it.groupValues[2]) }

    private fun escapeAttr(value: String): String =
        value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")

    private fun escapeText(value: String): String =
        value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun unescape(value: String): String =
        value.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private fun splitMultiValue(value: String): List<String> =
        value.split('|', '、')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

    private fun String.stripTags(): String = replace(Regex("(?is)<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
}
