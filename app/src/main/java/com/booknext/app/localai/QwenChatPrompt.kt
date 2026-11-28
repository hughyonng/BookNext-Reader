package com.booknext.app.localai

/**
 * Qwen3.5 的文本对话模板。模板来自 Qwen 官方 tokenizer_config.json；
 * 本机 AI 默认关闭思考，避免翻译和读书回答先输出大段 think。
 */
object QwenChatPrompt {
    private const val START = "<|im_start|>"
    private const val END = "<|im_end|>"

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
}
