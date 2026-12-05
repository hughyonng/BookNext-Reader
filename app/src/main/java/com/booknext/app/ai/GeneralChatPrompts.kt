package com.booknext.app.ai

/** 通用聊天的提示词：不读取当前书，也不做防剧透或引用检索。 */
object GeneralChatPrompts {
    private const val SYSTEM = "你是一个通用 AI 助手。回答准确、自然、简洁；不知道时直接说明，" +
        "不要假装知道。可以使用 Markdown 的加粗、列表和小标题。"

    fun messages(history: List<Pair<String, String>>, question: String): List<ChatMessage> {
        val out = ArrayList<ChatMessage>()
        out.add(ChatMessage("system", SYSTEM))
        for ((q, a) in history.takeLast(8)) {
            if (q.isBlank() || a.isBlank()) continue
            out.add(ChatMessage("user", q.trim()))
            out.add(ChatMessage("assistant", a.trim().take(4000)))
        }
        out.add(ChatMessage("user", question.trim()))
        return out
    }
}
