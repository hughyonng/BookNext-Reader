package com.booknext.app.localai

/**
 * Qwen3.5 的文本对话模板。模板来自 Qwen 官方 tokenizer_config.json；
 * 本机 AI 默认关闭思考，避免翻译和读书回答先输出大段 think。
 */
object QwenChatPrompt {
    private const val START = "<|im_start|>"
    private const val END = "<|im_end|>"
    private val CONTROL_PREFIXES = listOf("<think>", "</think>", START, END)

    fun fullPrompt(parts: LocalPrompt.Parts): String = buildString {
        parts.system?.takeIf { it.isNotBlank() }?.let {
            append(START).append("system\n").append(it).append(END).append('\n')
        }
        parts.history.forEach { turn ->
            append(START).append(if (turn.fromUser) "user" else "assistant").append('\n')
            append(turn.text.trim()).append(END).append('\n')
        }
        append(START).append("user\n").append(parts.last.trim()).append(END).append('\n')
        append(START).append("assistant\n")
        append("<think>\n\n</think>\n\n")
    }

    fun clean(output: String): String =
        output
            .replace(Regex("(?s)<think>.*?</think>\\s*"), "")
            .substringBefore("<think>")
            .replace(END, "")
            .replace(Regex("<\\|[^|>]{1,40}\\|>"), "")
            .trim()

    /**
     * 可安全显示到界面的前缀。尾部如果只剩控制标记的一部分（例如 `<|im_`），先压住；
     * 其他正常文字必须立即显示，不能固定保留最后 32 个字。
     */
    fun visiblePrefix(output: String, force: Boolean): String {
        val clean = clean(output)
        if (force || clean.isEmpty()) return clean
        val open = clean.lastIndexOf('<')
        if (open < 0) return clean
        val suffix = clean.substring(open)
        return if (suffix.length <= 20 && CONTROL_PREFIXES.any { it.startsWith(suffix) }) {
            clean.substring(0, open)
        } else {
            clean
        }
    }
}
