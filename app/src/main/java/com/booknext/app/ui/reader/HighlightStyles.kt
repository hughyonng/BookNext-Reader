package com.booknext.app.ui.reader

import com.booknext.app.data.local.db.AnnotationEntity

/**
 * 划线样式（设计文档 §六）：4 种颜色各有含义，旁边同时写名称（照顾色弱）；另有朱砂下划线。
 * 存的 color 是不透明色，显示时亮色主题约 0.42、暗色主题约 0.27 透明度。
 */
data class HighlightStyle(val key: String, val label: String, val color: Int, val underline: Boolean = false)

object HighlightStyles {
    val YELLOW = HighlightStyle("yellow", "黄 · 重点", 0xFFF2C94C.toInt())
    val GREEN = HighlightStyle("green", "绿 · 认同", 0xFF7BC47F.toInt())
    val BLUE = HighlightStyle("blue", "蓝 · 疑问", 0xFF6FA8DC.toInt())
    val PINK = HighlightStyle("pink", "粉 · 喜欢", 0xFFE88FA6.toInt())
    val UNDERLINE = HighlightStyle("underline", "朱砂下划线", 0xFFB3422E.toInt(), underline = true)
    val ALL = listOf(YELLOW, GREEN, BLUE, PINK, UNDERLINE)

    fun alpha(night: Boolean): Float = if (night) 0.27f else 0.42f

    fun of(a: AnnotationEntity): HighlightStyle {
        if (a.type == "underline") return UNDERLINE
        val c = a.color or (0xFF shl 24)
        return ALL.firstOrNull { it.color == c } ?: when {
            // 旧版本的颜色（金黄 / 绿 / 蓝 / 红）对应到新的 4 色
            c == 0xFFFFD700.toInt() -> YELLOW
            c == 0xFF4CAF50.toInt() -> GREEN
            c == 0xFF2196F3.toInt() -> BLUE
            c == 0xFFF44336.toInt() -> PINK
            else -> YELLOW
        }
    }
}
