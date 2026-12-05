package com.booknext.app.ui.reader

/** AI 读书页签字号的兼容纯函数（旧单测仍覆盖）。 */
object BookTabs {
    private const val TAB_PADDING_DP = 32f

    fun fontSizeSp(widthDp: Float, count: Int, chars: Int, fontScale: Float): Float {
        if (count <= 0 || chars <= 0) return 14f
        val perTab = widthDp / count - TAB_PADDING_DP
        val fit = perTab / (chars * fontScale.coerceAtLeast(0.5f))
        return fit.coerceIn(10f, 14f)
    }
}
