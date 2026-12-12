package com.booknext.app.assistant.runtime

/**
 * Best-effort check that the user's current message explicitly asks for the
 * mutation. It is one defense among risk grading, confirmation and undo; it does
 * not claim to be a security boundary by itself.
 */
object ExplicitMutationIntent {
    fun matches(question: String, toolName: String): Boolean {
        val text = question.lowercase()
        val keywords = when (toolName) {
            "app.setReaderStyle" -> listOf(
                "字号", "字体", "行距", "主题", "夜间", "白天",
                "调大", "调小", "暗色", "亮色",
                "font size", "larger", "smaller", "line spacing", "theme",
            )
            "library.setFavorite" -> listOf("收藏", "取消收藏", "取消喜欢", "favorite")
            "library.setCategory" -> listOf("分类", "归类", "移到", "放到", "归到", "category", "move to")
            "memory.rememberPreference" -> listOf(
                "记住", "以后", "默认", "偏好", "习惯", "remember", "preference",
            )
            "app.undoLastAction" -> listOf("撤销", "恢复刚才", "恢复上一次")
            else -> emptyList()
        }
        return keywords.any(text::contains)
    }
}
