package com.booknext.app.ai

/** 选中内容的类型：决定 AI 解读从哪些角度讲 */
enum class ContentKind(val label: String) {
    NOVEL("小说"),
    NONFICTION("社科 / 知识"),
    CLASSICAL("古文诗词"),
    FOREIGN("外文"),
    GENERAL("一般"),
}

/** 解读的详细程度：面板里「简要 / 详细」切换 */
enum class ExplainDepth(val key: String, val label: String) {
    BRIEF("brief", "简要"),
    DETAILED("detailed", "详细");

    companion object {
        fun of(key: String?): ExplainDepth = entries.firstOrNull { it.key == key } ?: BRIEF
    }
}

/** 解读回答拆开后的三部分 */
data class ParsedAnswer(
    /** 「一句话」结论（没有时为空） */
    val oneLine: String,
    /** 正文（去掉一句话和追问之后） */
    val body: String,
    /** 现场生成的追问建议（最多 3 个） */
    val followUps: List<String>,
)

/**
 * AI 解读完整版、问这本书、章节工具的提示词和结果解析（纯 Kotlin，可单元测试）。
 * 原则：只给已读的前文（防剧透）；中文自然、简洁；要求模型不知道就说不知道，不编造。
 */
object ReadPrompts {

    private const val SYS = "你是电子书阅读器里的读书助手，像一位学识扎实、说话平实的老师。回答准确、简洁、不编造；" +
        "只依据给出的内容和公认的常识；不透露、不猜测用户还没读到的后文。用简体中文，可以用加粗和列表。"

    private val CLASSICAL_MARKS = "之乎者也矣焉哉兮曰尔汝吾其乃亦耶欤"
    private val MODERN_MARKS = "的了吗呢着们这那么"

    /**
     * 判断选中文字是什么类型：
     * 外文（不以中文为主）→ 古文诗词（文言虚词多、几乎没有现代白话虚词，或整齐的短句）→ 小说（对话引号、叙事动词）→ 社科（论述用词）→ 一般。
     */
    fun detectKind(selected: String, context: String = "", title: String = ""): ContentKind {
        val s = selected.trim()
        if (s.isEmpty()) return ContentKind.GENERAL
        val letters = s.filter { it.isLetter() }
        if (letters.isNotEmpty() && !Prompts.isMostlyChinese(s)) return ContentKind.FOREIGN
        val sample = (s + context.takeLast(800)).filter { !it.isWhitespace() }
        val han = sample.count { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }.coerceAtLeast(1)
        val classical = sample.count { it in CLASSICAL_MARKS }.toDouble() / han
        val modern = sample.count { it in MODERN_MARKS }.toDouble() / han
        if (classical >= 0.04 && modern < 0.02) return ContentKind.CLASSICAL
        if (isVerse(s)) return ContentKind.CLASSICAL
        val ctx = s + context.takeLast(1200)
        val quotes = Regex("[“「『][^”」』]{1,80}[”」』]").findAll(ctx).count()
        val narrative = Regex("(说道|笑道|问道|喊道|叹道|心想|转身|点了点头|摇了摇头|皱起眉)").findAll(ctx).count()
        if (quotes >= 2 || narrative >= 2 || Regex("(小说|传奇|演义)").containsMatchIn(title)) return ContentKind.NOVEL
        val argue = Regex("(因此|所以|然而|理论|概念|研究|认为|意味着|本质|原因|结果|定义|即|换言之|社会|经济|历史|心理)").findAll(ctx).count()
        if (argue >= 2) return ContentKind.NONFICTION
        return ContentKind.GENERAL
    }

    /** 诗词：至少两行（或两句），每句 4～9 个汉字、长短整齐 */
    fun isVerse(text: String): Boolean {
        val parts = text.split(Regex("[，。！？；、\\n,.!?;]+")).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return false
        val lens = parts.map { p -> p.count { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN } }
        if (lens.any { it !in 4..9 }) return false
        if (parts.any { p -> p.any { it in MODERN_MARKS } }) return false
        return lens.maxOrNull()!! - lens.minOrNull()!! <= 2
    }

    /** 每种类型从哪些角度展开 */
    fun angles(kind: ContentKind): String = when (kind) {
        ContentKind.NOVEL -> "人物（性格、动机、彼此关系）、这段在情节里的作用和可能的伏笔（只就已读内容）、写法上的妙处"
        ContentKind.NONFICTION -> "核心概念是什么、作者怎样论证（前提—推理—结论）、可以怎样理解和运用，必要时补充反方看法"
        ContentKind.CLASSICAL -> "逐句白话释义、难字难词（读音和意思）、典故和出处、意境或言外之意"
        ContentKind.FOREIGN -> "准确的中文译文、难点（生词、语法、习语）、相关的文化背景"
        ContentKind.GENERAL -> "字面意思、在上下文里的含义、相关的背景"
    }

    fun depthHint(depth: ExplainDepth): String = when (depth) {
        ExplainDepth.BRIEF -> "全部内容控制在 220 字以内，展开部分 2 个小标题"
        ExplainDepth.DETAILED -> "可以充分展开，500～800 字，展开部分 3～4 个小标题"
    }

    const val FOLLOW_MARK = "【追问】"
    private const val FOLLOW_ASK = "回答正文结束后，另起一行写「【追问】」，下面列 2～3 个可以直接点击继续追问的问题，每行以「- 」开头，每个不超过 20 字，只能基于当前已读内容。"

    /** AI 解读（完整版）：一句话结论 + 按类型分角度展开 + 3 个追问建议 */
    fun explainMessages(
        selected: String,
        ctx: Prompts.BookCtx,
        kind: ContentKind,
        depth: ExplainDepth,
        custom: String = "",
    ): List<ChatMessage> {
        val sys = buildString {
            append(SYS)
            if (custom.isNotBlank()) append("\n用户的长期要求：").append(custom.trim())
        }
        val user = buildString {
            bookHeader(ctx.title, ctx.author, ctx.chapter)
            val pre = Prompts.contextBefore(ctx.before)
            if (pre.isNotBlank()) append("\n【前文（读到这里为止）】\n").append(pre).append('\n')
            if (ctx.paragraph.isNotBlank() && ctx.paragraph.trim() != selected.trim())
                append("\n【所在段落】\n").append(ctx.paragraph.trim().take(1200)).append('\n')
            append("\n【选中的文字】\n").append(selected.trim()).append("\n\n")
            append("这段内容属于「").append(kind.label).append("」。请按下面的格式解读：\n")
            append("1. 第一行以「**一句话**：」开头，用一句话说出最核心的理解。\n")
            append("2. 空一行后分小标题展开（小标题用 **加粗**），角度：").append(angles(kind)).append("。没有可讲的角度就跳过，不要硬凑。\n")
            append("3. 最后单独一行写「").append(FOLLOW_MARK).append("」，下面列 3 个读者可能想接着问的问题，每行以「- 」开头，每个不超过 20 字，只能基于已读内容。\n")
            append(depthHint(depth)).append("。不要寒暄，不要重复题目。")
        }
        return listOf(ChatMessage("system", sys), ChatMessage("user", user))
    }

    /** 自定义指令（换问法）：接在已有对话后面，并要求同样给出追问建议 */
    fun instructionMessages(history: List<ChatMessage>, instruction: String): List<ChatMessage> =
        history + ChatMessage("user", instruction.trim() + "\n回答完后同样单独一行写「$FOLLOW_MARK」，列 3 个追问建议。")

    /** 自由追问 */
    fun followUpMessages(history: List<ChatMessage>, question: String): List<ChatMessage> =
        history + ChatMessage("user", question.trim() + "\n（简洁回答；最后单独一行写「$FOLLOW_MARK」并列 3 个追问建议）")

    private val FOLLOW_SPLIT = Regex("""\n?\s*(?:【\s*追问\s*】|\*\*\s*追问\s*\*\*[：:]?|追问建议[：:]|#+\s*追问)\s*\n?""")
    private val ONE_LINE = Regex("""^\s*\**\s*一句话\s*\**\s*[：:]\s*\**\s*(.*)$""")

    /** 把回答拆成「一句话 / 正文 / 追问建议」 */
    fun parseAnswer(raw: String): ParsedAnswer {
        val text = raw.replace("\r\n", "\n")
        val m = FOLLOW_SPLIT.find(text)
        val main = if (m != null) text.substring(0, m.range.first) else text
        val tail = if (m != null) text.substring(m.range.last + 1) else ""
        val followUps = tail.lines().map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { it.replace(Regex("""^(?:[-*•·]|\d+[.、)）])\s*"""), "").trim().trim('*').trim() }
            .filter { it.isNotEmpty() && it.length <= 40 }
            .distinct().take(3)
        val lines = main.trim().lines()
        val first = lines.firstOrNull().orEmpty()
        val lm = ONE_LINE.find(first)
        return if (lm != null) {
            val one = lm.groupValues[1].trim().trimEnd('*').trim()
            ParsedAnswer(one, lines.drop(1).joinToString("\n").trim(), followUps)
        } else ParsedAnswer("", main.trim(), followUps)
    }

    /** 边生成边显示时：追问标记出现后就不再显示后面的内容（也隐藏刚写出半个的「【追」） */
    fun visiblePart(raw: String): String {
        val m = FOLLOW_SPLIT.find(raw)
        var t = if (m != null) raw.substring(0, m.range.first) else raw
        val partial = listOf("【追问", "【追", "【")
        for (p in partial) if (t.endsWith(p)) { t = t.removeSuffix(p); break }
        return t.trimEnd()
    }

    private fun StringBuilder.bookHeader(title: String, author: String, chapter: String) {
        if (title.isNotBlank()) append("书名：《").append(title.trim()).append("》\n")
        if (author.isNotBlank()) append("作者：").append(author.trim()).append('\n')
        if (chapter.isNotBlank()) append("章节：").append(chapter.trim()).append('\n')
    }

    // ── 问这本书 ──

    /** 摘录的显示格式：[1]（第 3 节 · 标题）原文… */
    fun excerptLine(n: Int, p: Passage): String = "[$n]（${p.title.ifBlank { "第 ${p.chapter + 1} 节" }}）${p.text.trim()}"

    fun askBookMessages(
        title: String,
        author: String,
        question: String,
        excerpts: List<Passage>,
        history: List<Pair<String, String>>,
        spoilerGuard: Boolean,
        /** 2026-12-05 A7 复核修复新增（P2）：问题被判定为"整体性问题"/"范围型问题"时，从知识库拼来的
         * 辅助材料（分层摘要/前情提要文字，或范围内的逐章摘要）；不传就是空列表，和之前行为完全一致 */
        knowledgeContext: List<String> = emptyList(),
        /** 2026-12-05 第三轮复核修复新增（漏项一）：[knowledgeContext] 的覆盖范围说明，例如
         * "基于已整理的第1~2章"——之前 KnowledgeCoverage.evaluate 算出来的这句话被直接扔掉了，
         * 没有告诉模型知识库材料覆盖到哪里，模型因此可能把"只有前两章的摘要"误当成"全书材料"
         * 一样使用。非空时会拼进【已整理的全书材料】标题里，强制模型看到覆盖边界。 */
        knowledgeCoverageNote: String = "",
        /** 2026-12-05 第三轮复核修复新增（漏项一）：问题看起来需要通览全书才能回答（人物一生、
         * 最终结局等），但知识库覆盖判定不够时置 true——不是直接拒答，而是在系统提示词里明确要求
         * 模型不能假装已经读完全书，涉及需要全书视角的结论必须说明信息不足。 */
        overviewInsufficientCoverage: Boolean = false,
        /** 知识库不完整或本次未检索到材料时，允许模型用通用知识补足，但必须与知识库分段标注。 */
        allowModelSupplement: Boolean = false,
    ): List<ChatMessage> {
        val sys = buildString {
            append(SYS)
            append("\n你会收到从书里检索出来的【原文摘录】，每段前面有编号。")
            if (!allowModelSupplement) append("请只根据摘录和对话回答问题；")
            append("引用某段时在句末用方括号标出编号，例如 [2]，可以标多个 [1][3]；")
            if (allowModelSupplement) {
                append("当前知识库不完整，或本次没有检索到足够的书内材料。能由知识库材料支撑的内容必须优先使用并保留引用；")
                append("缺失部分允许使用当前模型已有的通用知识补充，但这不代表已经实时联网搜索。")
                append("回答必须明确分为两段：先用「【来自知识库】」写有材料支持的内容；")
                append("再用「【来自通用模型补充（非知识库）】」写模型补充。没有对应内容时直接说明，不要硬凑。")
                append("不得把模型补充说成来自知识库，也不得声称已经搜索网页或获得联网结果。")
                if (spoilerGuard) {
                    append("模型补充若可能包含用户尚未读到的情节，必须在补充段开头提醒“可能涉及未读内容”；")
                    append("用户明确要求了解整本书时，可以概括模型已知的公开作品信息，但仍不能冒充书内证据。")
                }
            } else if (spoilerGuard) {
                // 2026-12-05 第三轮复核修复（漏项二）：防剧透开启时绝对禁止自动用书外常识/预训练印象
                // 补答案——这正是南宫婉、厉飞雨被模型凭错误常识编造身份和结局的入口，旧版"再给出一般性
                // 说明，并标明那是书外的常识"这句话不分防剧透开没开都生效，没有守住这个边界。
                append("摘录里找不到答案时直接说「书里（你已读的部分）没有提到」，禁止用书外知识、预训练常识")
                append("或你自己对这本书的既有印象去补充或猜测——这是小说类内容，防剧透开着时任何补充都可能")
                append("提前泄露后续情节。只有用户明确要求「用书外知识回答」时才可以回答书外内容，并且要清楚")
                append("标明那是书外内容，不能和书里的内容混在一段里。用户只读到摘录所在的位置，绝对不要提")
                append("后面的情节或结论。")
            } else {
                append("摘录里找不到答案时直接说「书里没有提到」，再给出一般性的说明，并标明那是书外的常识。")
            }
            if (overviewInsufficientCoverage) {
                append("\n这个问题看起来需要通览全书才能回答，但知识库目前覆盖范围不够（见下面的覆盖范围说明，")
                append("如果没有就是还没整理到当前阅读位置附近）。不要假装已经读完全书，涉及最终结局、人物最终")
                append("命运等需要全书视角才能下结论的内容时，必须明确说明信息不足，不能给出确定性答案。")
            }
        }
        val msgs = ArrayList<ChatMessage>()
        msgs.add(ChatMessage("system", sys))
        for ((q, a) in history.takeLast(4)) {
            msgs.add(ChatMessage("user", q.trim()))
            msgs.add(ChatMessage("assistant", a.trim().take(1500)))
        }
        val user = buildString {
            bookHeader(title, author, "")
            if (knowledgeContext.isNotEmpty()) {
                append("\n【已整理的全书材料")
                if (knowledgeCoverageNote.isNotBlank()) append("，$knowledgeCoverageNote")
                append("】（这是程序整理好的逐章摘要，不是原文逐字逐句，回答时可以参考但不要当成原文引用）\n")
                knowledgeContext.forEach { append(it.trim()).append("\n\n") }
            }
            if (excerpts.isEmpty()) append("\n【原文摘录】\n（没有检索到相关段落）\n")
            else {
                append("\n【原文摘录】\n")
                excerpts.forEachIndexed { i, p -> append(excerptLine(i + 1, p)).append("\n\n") }
            }
            append("【问题】\n").append(question.trim())
            append("\n\n").append(FOLLOW_ASK)
        }
        msgs.add(ChatMessage("user", user))
        return msgs
    }

    /** 回答里引用的编号（按第一次出现的顺序，去重，只保留 1..[count]），识别 [2]、【2】、[1,3]、[1、3] */
    fun citations(answer: String, count: Int): List<Int> {
        val out = LinkedHashSet<Int>()
        Regex("""[\[【]\s*(\d{1,2}(?:\s*[,，、]\s*\d{1,2})*)\s*[\]】]""").findAll(answer).forEach { m ->
            m.groupValues[1].split(Regex("[,，、]")).mapNotNull { it.trim().toIntOrNull() }.forEach { n -> if (n in 1..count) out.add(n) }
        }
        return out.toList()
    }

    // ── 章节工具 ──

    enum class Tool(val key: String, val label: String) {
        POINTS("points", "本章要点"),
        RECAP("recap", "前情提要"),
        PEOPLE("people", "人物关系"),
        TIMELINE("timeline", "时间线梳理"),
        MYSTERY("mystery", "伏笔疑点"),
    }

    fun toolMessages(tool: Tool, title: String, author: String, chapter: String, material: List<Passage>): List<ChatMessage> {
        val body = material.joinToString("\n") { it.text.trim() }
        val ask = when (tool) {
            Tool.POINTS -> "下面是《${title.ifBlank { "这本书" }}》「${chapter.ifBlank { "本章" }}」已读部分的原文（可能是节选）。" +
                "请列出本章要点：先用一句话概括，再用 3～6 条列表说明主要内容、关键观点或情节进展。只根据原文，不要补充后文。"
            Tool.RECAP -> "下面是用户已经读过的《${title.ifBlank { "这本书" }}》内容节选（越靠后越接近读到的位置）。" +
                "用户隔了一段时间回来接着读，请写一段「前情提要」：300 字以内，按时间顺序讲清来龙去脉，最后用一句话说明上次读到哪里。" +
                "只讲已读内容，绝对不要提后面的情节。"
            Tool.PEOPLE -> "下面是用户已经读过的《${title.ifBlank { "这本书" }}》内容节选。请整理到目前为止出场的主要人物：" +
                "用表格列出「人物 | 身份 / 特点 | 和其他人的关系」，最多 12 人；表格后用 2～3 句话说明最重要的几组关系。只根据节选，不要剧透。"
            Tool.TIMELINE -> "下面是用户已经读过的《${title.ifBlank { "这本书" }}》内容节选。请按事件实际发生的先后顺序整理一条时间线：" +
                "用 5～10 条说明重要事件和转折，每条写清阶段或章节、发生了什么、造成了什么结果。不要写成人物表，也不要补充后文。"
            Tool.MYSTERY -> "下面是用户已经读过的《${title.ifBlank { "这本书" }}》内容节选。请整理已经埋下的伏笔、可疑线索和仍未解释的问题：" +
                "分成「较明确的线索」和「尚不确定的疑点」两部分，每部分用列表说明依据；不要把猜测写成事实，不要补充后文。"
        }
        val user = buildString {
            bookHeader(title, author, "")
            append('\n').append(ask).append("\n\n").append(FOLLOW_ASK).append("\n\n【原文】\n").append(body)
        }
        return listOf(ChatMessage("system", SYS), ChatMessage("user", user))
    }

    // ── B7：前情提要 / 人物关系改用 B4/B5 持久化知识库，不再临时抽样原文 ──

    /**
     * 前情提要：[summaries] 是 [com.booknext.app.data.repository.ChapterKnowledgeRepository.recapMaterial]
     * 已经按顺序拼好的材料（分层摘要 + 没凑够一层的尾部逐章摘要）——不是原文，是之前整理好的结果，
     * 所以不会再出现"均匀抽样硬塞原文"导致的跨章节内容串用。
     */
    fun recapMessages(title: String, author: String, summaries: List<String>): List<ChatMessage> {
        val body = summaries.joinToString("\n\n") { it.trim() }
        val ask = "下面是《${title.ifBlank { "这本书" }}》已读部分按顺序整理好的摘要（不是原文，是之前逐章/分段整理出来的结果）。" +
            "用户隔了一段时间回来接着读，请写一段「前情提要」：300 字以内，按时间顺序讲清来龙去脉，最后用一句话说明读到哪里。" +
            "只依据这些摘要，不要补充摘要里没有的细节，绝对不要提后面的情节。"
        val user = buildString {
            bookHeader(title, author, "")
            append('\n').append(ask).append("\n\n").append(FOLLOW_ASK).append("\n\n【摘要】\n").append(body)
        }
        return listOf(ChatMessage("system", SYS), ChatMessage("user", user))
    }

    /** 时间线梳理 / 伏笔疑点使用程序整理好的摘要材料，不再重新从原文里抽样。 */
    fun summaryToolMessages(
        tool: Tool,
        title: String,
        author: String,
        summaries: List<String>,
        coverageNote: String = "",
    ): List<ChatMessage> {
        require(tool == Tool.TIMELINE || tool == Tool.MYSTERY)
        val body = summaries.joinToString("\n\n") { it.trim() }
        val ask = when (tool) {
            Tool.TIMELINE -> "下面是《${title.ifBlank { "这本书" }}》已读部分按顺序整理好的摘要。" +
                "请按事件实际发生的先后顺序整理时间线，用 5～10 条说明重要事件、转折和结果；" +
                "只依据摘要，不补充后文，不要把摘要里没有的因果关系写死。"
            Tool.MYSTERY -> "下面是《${title.ifBlank { "这本书" }}》已读部分按顺序整理好的摘要。" +
                "请整理已经埋下的伏笔、可疑线索和仍未解释的问题，分成「较明确的线索」和「尚不确定的疑点」；" +
                "只依据摘要，不要把猜测写成事实，不补充后文。"
        }
        val user = buildString {
            bookHeader(title, author, "")
            if (coverageNote.isNotBlank()) {
                append("\n【材料覆盖范围】\n").append(coverageNote).append('\n')
            }
            append('\n').append(ask).append("\n\n").append(FOLLOW_ASK)
            append("\n\n【摘要】\n").append(body)
        }
        return listOf(ChatMessage("system", SYS), ChatMessage("user", user))
    }

    /** 一个人物在人物出场记录里的一行：出场章数范围、可能的别名提示、备注时间线 */
    fun peopleMaterialLine(p: CharacterMerger.MergedCharacter): String = buildString {
        append(p.name).append("：出场 ").append(p.appearances).append(" 章（第 ").append(p.firstChapter + 1).append("～").append(p.lastChapter + 1).append(" 章）")
        if (p.possibleAliasOf != null) append("；可能和「").append(p.possibleAliasOf).append("」是同一人，待确认")
        if (p.notes.isNotEmpty()) append("；").append(p.notes.joinToString("；") { "第${it.chapterIndex + 1}章：${it.note}" })
    }

    /**
     * 人物关系：[people] 是 [CharacterMerger.merge] 已经按出场次数排好序、合并过同名备注、标好"可能是同一人"
     * 的结果——排序/合并这些都是程序逻辑（计划书 17.12.3 B4 原文），模型只负责从这份干净的记录里写出表格
     * 和几句话的关系说明，不用再自己从原文摘样里猜人物、猜关系。
     */
    fun peopleMessages(title: String, author: String, people: List<CharacterMerger.MergedCharacter>): List<ChatMessage> {
        val body = people.joinToString("\n") { peopleMaterialLine(it) }
        val ask = "下面是《${title.ifBlank { "这本书" }}》已读部分整理好的人物出场记录（程序按章节统计出来的，不是原文；" +
            "「可能是同一人，待确认」是程序按名字相似度猜的，不确定时要在表里注明，不要当成已经确认的事实）。" +
            "请基于这些记录整理「人物关系」：用表格列出「人物 | 出场情况 | 和其他人的关系」，按出场次数从多到少，最多 12 人；" +
            "表格后用 2～3 句话说明最重要的几组关系。只依据给出的记录，不要编造记录之外的细节。"
        val user = buildString {
            bookHeader(title, author, "")
            append('\n').append(ask).append("\n\n").append(FOLLOW_ASK).append("\n\n【人物出场记录】\n").append(body)
        }
        return listOf(ChatMessage("system", SYS), ChatMessage("user", user))
    }

    /**
     * B9：人物卡底部「让AI总结他到目前为止的经历」按钮——材料是这一个人物自己的出场记录（和
     * [peopleMessages] 同一份数据，只取这一条），不是原文；AI 只管把它写成一段连贯叙述，
     * 记录里没有的细节不要编。[card] 里的别名列表一并给出（系统不确定是不是同一人时也原样标注，
     * 不让模型当成已经确认的事实）。
     */
    fun characterSummaryMessages(title: String, author: String, card: CharacterCard.View): List<ChatMessage> {
        val aliasLine = if (card.aliases.isNotEmpty()) "；别名/曾用名（待确认）：${card.aliases.joinToString("、")}" else ""
        val material = peopleMaterialLine(card.character) + aliasLine
        val ask = "下面是《${title.ifBlank { "这本书" }}》里「${card.character.name}」的出场记录（程序按章节统计出来的，不是原文）。" +
            "请只基于这条记录，写一段他/她到目前为止的经历（150字以内，连贯的叙述，不要列表）；记录里没有的细节不要编。"
        val user = buildString {
            bookHeader(title, author, "")
            append('\n').append(ask).append("\n\n【出场记录】\n").append(material)
        }
        return listOf(ChatMessage("system", SYS), ChatMessage("user", user))
    }
}
