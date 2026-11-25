package com.booknext.app.ui.reader

import com.booknext.app.data.local.db.AnnotationEntity

/**
 * 划线样式：4 种颜色各有含义（黄 · 重点、绿 · 认同、蓝 · 疑问、粉 · 喜欢），旁边同时写名称（照顾色弱，无障碍朗读也读这个）；
 * 3 种画法（背景高亮 / 直线下划线 / 波浪线），存在 AnnotationEntity.type 里。
 * 存的 color 是不透明色，显示时亮色主题约 0.42、暗色主题约 0.27 透明度。
 */
data class HighlightStyle(val key: String, val label: String, val color: Int, val underline: Boolean = false)

/** 划线的画法 */
enum class MarkKind(val key: String, val label: String) {
    HIGHLIGHT("highlight", "背景高亮"),
    UNDERLINE("underline", "下划线"),
    WAVY("wavy", "波浪线");

    /** 「样式」按钮点一下换下一种 */
    fun next(): MarkKind = entries[(ordinal + 1) % entries.size]

    companion object {
        fun of(type: String?): MarkKind = when (type) {
            "underline" -> UNDERLINE
            "wavy" -> WAVY
            else -> HIGHLIGHT
        }
    }
}

object HighlightStyles {
    val YELLOW = HighlightStyle("yellow", "黄 · 重点", 0xFFF2C94C.toInt())
    val GREEN = HighlightStyle("green", "绿 · 认同", 0xFF7BC47F.toInt())
    val BLUE = HighlightStyle("blue", "蓝 · 疑问", 0xFF6FA8DC.toInt())
    val PINK = HighlightStyle("pink", "粉 · 喜欢", 0xFFE88FA6.toInt())
    /** 旧版本的「朱砂下划线」（只用于显示以前存的数据） */
    val UNDERLINE = HighlightStyle("underline", "朱砂下划线", 0xFFB3422E.toInt(), underline = true)
    /** 长按菜单第一行的 4 种颜色 */
    val COLORS = listOf(YELLOW, GREEN, BLUE, PINK)
    val ALL = COLORS + UNDERLINE

    fun alpha(night: Boolean): Float = if (night) 0.27f else 0.42f

    fun byKey(key: String?): HighlightStyle = COLORS.firstOrNull { it.key == key } ?: YELLOW

    /** 这条划线是哪种颜色（旧颜色对应到新的 4 色） */
    fun colorOf(a: AnnotationEntity): HighlightStyle {
        val c = a.color or (0xFF shl 24)
        return ALL.firstOrNull { it.color == c } ?: when (c) {
            0xFFFFD700.toInt() -> YELLOW
            0xFF4CAF50.toInt() -> GREEN
            0xFF2196F3.toInt() -> BLUE
            0xFFF44336.toInt() -> PINK
            else -> YELLOW
        }
    }

    /** 显示用：颜色 + 名称（下划线 / 波浪线会在名称后面注明） */
    fun of(a: AnnotationEntity): HighlightStyle {
        val col = colorOf(a)
        val kind = MarkKind.of(a.type)
        if (col == UNDERLINE) return UNDERLINE
        return if (kind == MarkKind.HIGHLIGHT) col else col.copy(label = col.label + " · " + kind.label, underline = true)
    }

    /** 想法前面的标签：AI 解读存下来的标「AI 解读」 */
    fun noteLabel(a: AnnotationEntity): String = when (a.source) {
        "ai" -> "AI 解读"
        "translate" -> "译文"
        else -> "想法"
    }
}
