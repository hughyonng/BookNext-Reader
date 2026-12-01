package com.booknext.app.ai

/**
 * 提示词与判断规则（设计文档第二节）：查词 / 翻译 / 解读 / 换问法 / 追问，纯 Kotlin，可单元测试。
 */
object Prompts {

    /** 「译成」可选语言：代码 → 名称（auto 单独处理） */
    val LANGS: List<Pair<String, String>> = listOf(
        "zh-CN" to "简体中文", "zh-TW" to "繁体中文", "en" to "英文", "ja" to "日文", "ko" to "韩文",
        "fr" to "法文", "de" to "德文", "es" to "西班牙文", "ru" to "俄文",
    )

    fun langName(code: String): String = LANGS.firstOrNull { it.first == code }?.second ?: code

    private fun isCjk(c: Char): Boolean {
        val b = Character.UnicodeBlock.of(c)
        return b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS || b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            b == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
    }

    private fun isKana(c: Char): Boolean {
        val b = Character.UnicodeBlock.of(c)
        return b == Character.UnicodeBlock.HIRAGANA || b == Character.UnicodeBlock.KATAKANA || b == Character.UnicodeBlock.HANGUL_SYLLABLES
    }

    /** 文字以中文为主 */
    fun isMostlyChinese(text: String): Boolean {
        val letters = text.filter { it.isLetter() }
        if (letters.isEmpty()) return false
        if (letters.any { isKana(it) }) return false
        return letters.count { isCjk(it) } * 2 >= letters.length
    }

    /**
     * 查词还是翻译：中文 ≤ 4 个字、外文 ≤ 3 个词（且没有句末标点）算「查词」，其余算「翻译」。
     */
    fun isLookup(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        if (t.any { it in "。！？；!?;\n" }) return false
        val cjk = t.count { isCjk(it) || isKana(it) }
        if (cjk > 0) {
            val other = t.count { it.isLetter() && !isCjk(it) && !isKana(it) }
            return other == 0 && cjk <= 4
        }
        val words = t.split(Regex("[\\s\\u00A0]+")).filter { w -> w.any { it.isLetterOrDigit() } }
        return words.size in 1..3 && t.length <= 40
    }

    /** 「自动」：中文译英文，其他语言译中文；指定了就用指定的 */
    fun autoTarget(text: String, chosen: String): String =
        if (chosen != "auto" && chosen.isNotBlank()) chosen else if (isMostlyChinese(text)) "en" else "zh-CN"

    /**
     * 只发选区之前的内容（不剧透）：取 [before] 的最后 [max] 个字，并尽量从一句话的开头起。
     */
    fun contextBefore(before: String, max: Int = 1500): String {
        val t = before.trimEnd()
        if (t.length <= max) return t.trim()
        val cut = t.substring(t.length - max)
        val i = cut.indexOfFirst { it in "。！？.!?\n" }
        return (if (i in 0 until 200) cut.substring(i + 1) else cut).trim()
    }

    data class BookCtx(
        val title: String = "",
        val author: String = "",
        val chapter: String = "",
        /** 选区之前的内容（会再截到 1500 字以内） */
        val before: String = "",
        /** 选区所在的整段 */
        val paragraph: String = "",
    )

    private const val SYS_BASE = "你是电子书阅读器里的阅读助手，回答简洁、准确、不编造。"

    fun lookupMessages(word: String, sentence: String, target: String): List<ChatMessage> {
        val lang = langName(target)
        val user = buildString {
            append("请用").append(if (target.startsWith("zh")) lang else "简体中文").append("解释下面这个词或短语。\n")
            append("格式：\n第一行：读音（中文给拼音，外文给音标）\n**在这句话里的意思**：…\n**常见义项**：用列表列 2～4 条\n**例句**：一个例句")
            if (!target.startsWith("zh")) append("（附").append(lang).append("翻译）")
            append("\n不要寒暄，不要重复题目。\n\n词：").append(word.trim())
            if (sentence.isNotBlank() && sentence.trim() != word.trim()) append("\n所在句子：").append(sentence.trim().take(400))
        }
        return listOf(ChatMessage("system", SYS_BASE), ChatMessage("user", user))
    }

    fun translateMessages(text: String, target: String): List<ChatMessage> {
        val lang = langName(target)
        return listOf(
            ChatMessage("system", "你是专业翻译。把用户给的文字翻译成$lang，只输出译文，不要解释，不要加引号，保留原有分段。"),
            ChatMessage("user", text.trim()),
        )
    }

    /** C2：在线 AI / 离线 AI 一次翻 5～8 段，用固定标记把结果拆回去。 */
    fun translateBatchMessages(texts: List<String>, target: String): List<ChatMessage> {
        val lang = langName(target)
        val body = texts.mapIndexed { i, text -> "<<<${i + 1}>>>\n${text.trim()}" }.joinToString("\n\n")
        return listOf(
            ChatMessage(
                "system",
                "你是专业翻译。把每一段独立翻译成$lang。必须保留 <<<编号>>> 标记，" +
                    "编号和顺序都不能改；每段只输出译文，不要解释。不要合并段落。",
            ),
            ChatMessage("user", body),
        )
    }

    /** 解析批量译文；缺段、空段或编号不对时返回 null，让调用方退回逐段重试。 */
    fun parseBatchTranslations(raw: String, expected: Int): List<String>? {
        if (expected <= 0) return null
        val found = mutableMapOf<Int, String>()
        val re = Regex("(?s)<<<(\\d+)>>>(.*?)(?=<<<\\d+>>>|\\z)")
        var next = 1
        for (m in re.findAll(raw)) {
            val i = m.groupValues[1].toIntOrNull()?.takeIf { it in 1..expected } ?: continue
            if (i != next) return null
            val text = m.groupValues[2].trim()
            if (text.isEmpty()) return null
            found[i] = text
            next++
        }
        return (1..expected).map { found[it] }.takeIf { it.all { v -> !v.isNullOrBlank() } }?.map { it!! }
    }

    /**
     * D6～D7 重新设计（阶段三）：句级翻译请求。
     *
     * 整段原文只用来帮模型理解语境，明确告诉模型不要翻译这一整段；真正要逐句翻译的是
     * [sentences]——这份列表必须是 [com.booknext.app.ui.reader.epub.BilingualSentence.split]
     * 切出来的结果，调用方不能自己再切一遍，否则又会回到旧实现"两边切两次、互相不认账"的
     * 老问题（见设计文档第二节）。标记格式和 [translateBatchMessages] 一致，复用
     * [parseBatchTranslations] 校验编号和数量。
     */
    fun translateSentenceMessages(paragraphText: String, sentences: List<String>, target: String): List<ChatMessage> {
        val lang = langName(target)
        val body = buildString {
            append("整段原文（只帮助你理解语境，不要翻译这一整段，按下面的编号逐句翻译）：\n")
            append(paragraphText.trim())
            append("\n\n")
            sentences.forEachIndexed { i, s -> append("<<<${i + 1}>>>\n").append(s.trim()).append("\n\n") }
        }
        return listOf(
            ChatMessage(
                "system",
                "你是专业翻译。先读整段原文理解语境，再把下面按编号列出的每一句独立翻译成$lang。" +
                    "必须保留 <<<编号>>> 标记，编号和顺序都不能改；每句只输出译文，不要解释，" +
                    "不要把几句合并成一句，也不要把一句拆成更多句。",
            ),
            ChatMessage("user", body.trim()),
        )
    }

    /**
     * D6~D7：单句段落专用（标题、引文落款等没有句末标点、天然只有一句的段落）。
     *
     * 不用 [translateSentenceMessages] 的编号标记协议——真机实测发现，面对“只有一句”的任务，
     * 模型经常直接给出译文本身，不会按要求带上 `<<<1>>>` 标记（编号对一句话确实没有意义），
     * 导致 [parseBatchTranslations] 校验失败、重试一次仍失败，最终整段被标记为 Pending 永久
     * 不显示——这正是标题/引文类段落比普通段落更容易“漏译”的根因，不是随机性的网络问题。
     * 只有一句时没有编号/顺序需要校验，模型返回的任何非空文本本身就是译文，不需要协议。
     */
    fun translateSingleSentenceMessages(sentence: String, target: String): List<ChatMessage> {
        val lang = langName(target)
        return listOf(
            ChatMessage(
                "system",
                "你是专业翻译。把用户给出的这一句（可能是标题、引文落款等没有句末标点的短句）" +
                    "翻译成$lang。只输出译文本身，不要解释，不要加引号或多余的标点。",
            ),
            ChatMessage("user", sentence.trim()),
        )
    }

    fun detailHint(detail: String): String = when (detail) {
        "concise" -> "控制在 150 字左右"
        "detailed" -> "可以展开讲，控制在 600 字以内"
        else -> "控制在 300 字左右"
    }

    /** 解读：书名、作者、章节、前文（≤1500 字，不含选区之后的内容）、所在段落、选中文字 */
    fun explainMessages(selected: String, ctx: BookCtx, detail: String, custom: String): List<ChatMessage> {
        val sys = buildString {
            append(SYS_BASE)
            append("用户正在读一本书，会给你书的信息、读到这里为止的前文和选中的文字。")
            append("只依据给出的内容和公认的常识作答；不要透露或猜测后文情节。用简体中文，可以用加粗和列表。")
            if (custom.isNotBlank()) append("\n用户的额外要求：").append(custom.trim())
        }
        val user = buildString {
            if (ctx.title.isNotBlank()) append("书名：《").append(ctx.title.trim()).append("》\n")
            if (ctx.author.isNotBlank()) append("作者：").append(ctx.author.trim()).append('\n')
            if (ctx.chapter.isNotBlank()) append("章节：").append(ctx.chapter.trim()).append('\n')
            val pre = contextBefore(ctx.before)
            if (pre.isNotBlank()) append("\n【前文（读到这里为止）】\n").append(pre).append('\n')
            if (ctx.paragraph.isNotBlank() && ctx.paragraph.trim() != selected.trim())
                append("\n【所在段落】\n").append(ctx.paragraph.trim().take(1200)).append('\n')
            append("\n【选中的文字】\n").append(selected.trim()).append("\n\n")
            append("请简洁说明三点：1. 字面意思；2. 在上下文里的含义；3. 相关的背景或典故（有才讲，没有就不讲）。")
            append(detailHint(detail)).append("。")
        }
        return listOf(ChatMessage("system", sys), ChatMessage("user", user))
    }

    /** 一键换问法 */
    val REASKS: List<Pair<String, String>> = listOf(
        "说得更简单" to "请用更通俗、更简单的话再解释一遍，像讲给中学生听。",
        "讲讲背景" to "请多讲讲这段文字相关的时代背景、典故或作者背景（不要透露后文）。",
        "分析写法" to "请分析这段文字的写法：修辞、用词、结构和表达效果。",
        "举个例子" to "请举一个生活中的例子帮助理解这段话的意思。",
    )

    /** 追问：在已有对话后面接一句 */
    fun followUp(history: List<ChatMessage>, question: String): List<ChatMessage> = history + ChatMessage("user", question.trim())
}
