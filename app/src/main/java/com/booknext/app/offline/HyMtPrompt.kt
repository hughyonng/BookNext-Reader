package com.booknext.app.offline

/**
 * 混元 Hy-MT3 的提示词（按官方模型卡「默认翻译」模板）和对话格式（2026-11-26 读 GGUF 内置 chat_template 核对，和 MT2 相同）。
 * 官方要求：语言用全称；中文提示词配中文语言名，英文提示词配英文语言名；模型没有默认 system 提示词。
 */
object HyMtPrompt {
    /** 对话模板（GGUF 里 tokenizer.chat_template 的展开结果，只有一轮用户消息、要生成回答） */
    private const val BOS = "<｜hy_begin▁of▁sentence｜>"
    private const val USER = "<｜hy_User｜>"
    private const val ASSISTANT = "<｜hy_Assistant｜>"

    private val ZH_NAMES = mapOf(
        "zh-CN" to "中文", "zh-TW" to "繁体中文", "en" to "英语", "ja" to "日语", "ko" to "韩语",
        "fr" to "法语", "de" to "德语", "es" to "西班牙语", "ru" to "俄语",
    )
    private val EN_NAMES = mapOf(
        "zh-CN" to "Chinese", "zh-TW" to "Traditional Chinese", "en" to "English", "ja" to "Japanese", "ko" to "Korean",
        "fr" to "French", "de" to "German", "es" to "Spanish", "ru" to "Russian",
    )

    /** 这几种目标语言离线模型能翻（和阅读助手面板「译成」的选项一致） */
    fun supports(target: String): Boolean = target in ZH_NAMES

    /** 原文或目标是中文时用中文提示词，否则用英文提示词 */
    fun useChinesePrompt(sourceIsChinese: Boolean, target: String): Boolean = sourceIsChinese || target.startsWith("zh")

    /** 用户消息（不含对话标记） */
    fun userMessage(text: String, target: String, sourceIsChinese: Boolean): String =
        if (useChinesePrompt(sourceIsChinese, target)) {
            val lang = ZH_NAMES[target] ?: "中文"
            "将以下文本翻译为$lang，注意只需要输出翻译后的结果，不要额外解释：\n\n$text"
        } else {
            val lang = EN_NAMES[target] ?: "English"
            "Translate the following text into $lang. Note that you should only output the translated result without any additional explanation:\n\n$text"
        }

    /** 交给模型的完整输入 */
    fun fullPrompt(text: String, target: String, sourceIsChinese: Boolean): String =
        BOS + USER + userMessage(text, target, sourceIsChinese) + ASSISTANT

    /** 生成多少个 token 封顶：按原文长度估，留足余量，最多 1536 */
    fun maxTokensFor(chunk: String): Int = (chunk.length * 3 + 64).coerceIn(64, 1536)

    /** 去掉模型偶尔带出来的特殊标记和首尾空白 */
    fun clean(output: String): String =
        output.replace(Regex("<｜[^｜>]{1,40}｜>"), "").trim()

    /** 长文按段翻译时，把已完成段和当前段的流式内容拼成界面可见的累计译文。 */
    fun combine(done: List<String>, active: String): String =
        (done + active).filter { it.isNotEmpty() }.joinToString("\n").trimEnd()

    /**
     * 长文分段：一段最多 [maxChars] 字，优先在换行处断，其次在句末标点处断，实在没有就硬切。
     * 每段单独翻，翻完按原来的换行拼回去。
     */
    fun split(text: String, maxChars: Int = 600): List<String> {
        val t = text.trim()
        if (t.isEmpty()) return emptyList()
        if (t.length <= maxChars) return listOf(t)
        val out = ArrayList<String>()
        var start = 0
        while (start < t.length) {
            val end = (start + maxChars).coerceAtMost(t.length)
            if (end == t.length) { out.add(t.substring(start).trim()); break }
            val window = t.substring(start, end)
            var cut = window.lastIndexOf('\n')
            if (cut < maxChars / 3) cut = window.indexOfLast { it in "。！？；.!?;" }
            val at = if (cut >= maxChars / 3) start + cut + 1 else end
            out.add(t.substring(start, at).trim())
            start = at
        }
        return out.filter { it.isNotEmpty() }
    }
}
