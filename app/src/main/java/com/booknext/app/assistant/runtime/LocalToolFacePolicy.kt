package com.booknext.app.assistant.runtime

import com.booknext.app.assistant.tool.AppToolDefinition

/**
 * Keeps the local-model tool schema small. Cloud models receive the full set;
 * local models receive a stable core plus tools suggested by the current text.
 */
object LocalToolFacePolicy {
    fun select(
        tools: List<AppToolDefinition>,
        local: Boolean,
        question: String,
        maxTools: Int = 8,
    ): List<AppToolDefinition> {
        if (!local) return tools
        val byName = tools.associateBy { it.name }
        val selected = LinkedHashSet<String>()
        val text = question.lowercase()

        fun add(vararg names: String) {
            names.forEach { name ->
                if (selected.size < maxTools && name in byName) selected += name
            }
        }

        add(
            "library.findBooks",
            "library.recentBooks",
            "app.openBookByTitle",
            "app.openBook",
            "book.ask",
        )
        if (listOf("收藏", "favorite").any(text::contains)) {
            add("library.setFavorite")
        }
        if (listOf("分类", "归类", "category", "move to").any(text::contains)) {
            add("library.setCategory")
        }
        if (listOf("字号", "字体", "行距", "主题", "font size", "theme", "line spacing").any(text::contains)) {
            add("app.setReaderStyle")
        }
        if (listOf("知识库", "knowledge").any(text::contains)) {
            add("knowledge.getStatus", "app.openKnowledge")
        }
        if (listOf("记住", "偏好", "以后", "remember", "preference").any(text::contains)) {
            add("memory.rememberPreference")
        }
        if (listOf("设置", "setting").any(text::contains)) {
            add("app.openSettings")
        }
        return selected.mapNotNull(byName::get)
    }
}
