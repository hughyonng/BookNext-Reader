package com.booknext.app.ui.common

import com.booknext.app.ui.reader.look.ReadThemes

/**
 * 按书封面取色：把封面主色调到和背景的对比度 ≥ 3:1（浅色界面压暗、深色界面提亮）；
 * 取不到（0）时退回朱砂。纯函数，方便测试。
 */
object BookAccent {
    private const val CINNABAR = 0xFFB3422E.toInt()
    private const val CINNABAR_DARK = 0xFFE8826D.toInt()
    private const val BG = 0xFFF6F5F2.toInt()
    private const val BG_DARK = 0xFF141312.toInt()

    private fun mix(c: Int, target: Int, t: Float): Int {
        fun ch(v: Int, s: Int) = (((v shr s) and 0xFF) * (1 - t) + ((target shr s) and 0xFF) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(c, 16) shl 16) or (ch(c, 8) shl 8) or ch(c, 0)
    }

    fun accent(cover: Int?, dark: Boolean): Int {
        if (cover == null || cover == 0) return if (dark) CINNABAR_DARK else CINNABAR
        val bg = if (dark) BG_DARK else BG
        val toward = if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        var c = cover or (0xFF shl 24)
        var t = 0f
        while (ReadThemes.contrast(c, bg) < 3.0 && t < 1f) {
            t += 0.08f
            c = mix(cover or (0xFF shl 24), toward, t)
        }
        return c
    }

    /** 卡片底色：强调色的低饱和浅色 / 深色变体 */
    fun container(accent: Int, dark: Boolean): Int =
        if (dark) mix(accent, BG_DARK, 0.78f) else mix(accent, 0xFFFFFFFF.toInt(), 0.86f)
}
