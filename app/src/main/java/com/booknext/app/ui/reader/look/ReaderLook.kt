package com.booknext.app.ui.reader.look

import kotlin.math.pow

/**
 * 阅读外观（纯 Kotlin，不依赖安卓，方便写单元测试）：
 *  - 6 套正文主题 + 跟随外观（设计文档 §六）
 *  - Look：所有阅读排版设置
 *  - Scenes：夜读 / 护眼 / 墨水屏 / 大字 / 沉浸 五个场景，开时记下被改的设置，关时写回
 */

/** 一套正文主题：背景、文字色、默认字体、默认行距 */
data class ReadTheme(
    val id: String,
    val name: String,
    val bg: Int,
    val fg: Int,
    /** "sans" 黑体 / "serif" 宋体 / "kai" 楷体（系统没有时退回黑体） */
    val font: String,
    val lineSpacing: Float,
    val night: Boolean,
)

object ReadThemes {
    val WHITE = ReadTheme("white", "素白", 0xFFFBFBF9.toInt(), 0xFF1E1E1E.toInt(), "sans", 1.8f, false)
    val PAPER = ReadTheme("paper", "宣纸", 0xFFF2EADB.toInt(), 0xFF3B3024.toInt(), "serif", 1.8f, false)
    val CELADON = ReadTheme("celadon", "青瓷", 0xFFDFE8E1.toInt(), 0xFF1F2E27.toInt(), "sans", 1.8f, false)
    val DUSK = ReadTheme("dusk", "暮色", 0xFF3A3D42.toInt(), 0xFFDAD6CE.toInt(), "kai", 1.9f, true)
    val INK = ReadTheme("ink", "墨夜", 0xFF17181A.toInt(), 0xFFC7C2B8.toInt(), "sans", 1.8f, true)
    val BLACK = ReadTheme("black", "纯黑", 0xFF000000.toInt(), 0xFFA3A3A3.toInt(), "sans", 1.8f, true)
    val ALL = listOf(WHITE, PAPER, CELADON, DUSK, INK, BLACK)
    const val FOLLOW = "follow"

    /** 主题 id → 实际主题；跟随外观：浅色 → 素白，深色 → 墨夜 */
    fun resolve(id: String, systemDark: Boolean): ReadTheme =
        if (id == FOLLOW) (if (systemDark) INK else WHITE) else ALL.firstOrNull { it.id == id } ?: WHITE

    // ── WCAG 对比度 ──
    private fun channel(v: Int): Double {
        val c = v / 255.0
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    fun luminance(argb: Int): Double {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)
    }

    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    fun hex(argb: Int): String = "#%06X".format(argb and 0xFFFFFF)
}

/** 所有阅读排版设置（全局，按书记住的设置另存） */
data class Look(
    val theme: String = "white",
    /** 微调过的背景 / 文字色；null = 用主题自带的。有值时主题名显示「自定义」 */
    val customBg: Int? = null,
    val customFg: Int? = null,
    /** "" = 用主题默认字体；"system" / "sans" / "serif" / "kai" / "file:<路径>" */
    val font: String = "",
    val fontSize: Int = 18,
    /** 0 = 用主题默认行距 */
    val lineSpacing: Float = 0f,
    val paraSpacing: Float = 0.5f,
    val indent: Boolean = true,
    /** 左右边距，占屏宽百分比 */
    val margin: Int = 6,
    val justify: Boolean = true,
    val letterSpacing: Float = 0f,
    val boldText: Boolean = false,
    /** 调暗 0～0.6 */
    val dim: Float = 0f,
    /** true = 翻页；false = 上下滚动 */
    val paged: Boolean = true,
    /** "slide" 滑动 / "cover" 覆盖 / "none" 无 */
    val pageAnim: String = "slide",
    val volumeKeys: Boolean = false,
    /** 正文边缘的淡色小字（章节、时间、电量、进度） */
    val edgeInfo: Boolean = true,
    /** 点击区域："lr" 左右 / "tb" 上下 */
    val tapMode: String = "lr",
    val immersive: Boolean = false,
    // ── 场景 ──
    /** 打开的场景，按打开顺序 */
    val scenes: List<String> = emptyList(),
    /** 每个场景打开前的设置（只用其中被这个场景改过的字段） */
    val saved: Map<String, Look> = emptyMap(),
    val nightAuto: Boolean = false,
    val nightFrom: Int = 22 * 60,
    val nightTo: Int = 7 * 60,
    /** 夜读是定时打开的（只有定时开的才会被定时关） */
    val nightByTimer: Boolean = false,
    val eyeMinutes: Int = 30,
    /** 大字：1 = 大（24），2 = 特大（30） */
    val bigLevel: Int = 1,
    val autoPage: Boolean = false,
    /** 自动翻页：每页秒数 */
    val autoSeconds: Int = 20,
    val oneHand: Boolean = false,
    // ── 界面外观 ──
    /** "system" / "light" / "dark" */
    val appearance: String = "system",
    val dynamicColor: Boolean = false,
) {
    fun readTheme(systemDark: Boolean): ReadTheme = ReadThemes.resolve(theme, systemDark)
    fun bg(systemDark: Boolean): Int = customBg ?: readTheme(systemDark).bg
    fun fg(systemDark: Boolean): Int = customFg ?: readTheme(systemDark).fg
    fun isNight(systemDark: Boolean): Boolean =
        if (customBg != null) ReadThemes.luminance(customBg) < 0.2 else readTheme(systemDark).night
    fun effectiveFont(systemDark: Boolean): String = font.ifBlank { readTheme(systemDark).font }
    fun effectiveLineSpacing(systemDark: Boolean): Float = if (lineSpacing > 0f) lineSpacing else readTheme(systemDark).lineSpacing
    val isCustomColor: Boolean get() = customBg != null || customFg != null
}

object Scenes {
    const val NIGHT = "night"
    const val EYE = "eye"
    const val EINK = "eink"
    const val BIG = "big"
    const val IMMERSIVE = "immersive"
    val ALL = listOf(NIGHT, EYE, EINK, BIG, IMMERSIVE)

    fun label(s: String) = when (s) {
        NIGHT -> "夜读"; EYE -> "护眼"; EINK -> "墨水屏"; BIG -> "大字"; IMMERSIVE -> "沉浸"; else -> s
    }

    /** 每个场景会改哪些设置 */
    fun fields(s: String): List<String> = when (s) {
        NIGHT -> listOf("theme", "customBg", "customFg")
        EYE -> listOf("theme", "customBg", "customFg")
        EINK -> listOf("theme", "customBg", "customFg", "pageAnim", "paged", "boldText")
        BIG -> listOf("fontSize", "lineSpacing", "letterSpacing", "font")
        IMMERSIVE -> listOf("immersive")
        else -> emptyList()
    }

    private fun copyField(dst: Look, src: Look, f: String): Look = when (f) {
        "theme" -> dst.copy(theme = src.theme)
        "customBg" -> dst.copy(customBg = src.customBg)
        "customFg" -> dst.copy(customFg = src.customFg)
        "pageAnim" -> dst.copy(pageAnim = src.pageAnim)
        "paged" -> dst.copy(paged = src.paged)
        "boldText" -> dst.copy(boldText = src.boldText)
        "fontSize" -> dst.copy(fontSize = src.fontSize)
        "lineSpacing" -> dst.copy(lineSpacing = src.lineSpacing)
        "letterSpacing" -> dst.copy(letterSpacing = src.letterSpacing)
        "font" -> dst.copy(font = src.font)
        "immersive" -> dst.copy(immersive = src.immersive)
        else -> dst
    }

    private fun effect(l: Look, s: String): Look = when (s) {
        NIGHT -> l.copy(theme = ReadThemes.INK.id, customBg = null, customFg = null)
        EYE -> l.copy(theme = ReadThemes.PAPER.id, customBg = null, customFg = null)
        EINK -> l.copy(theme = ReadThemes.WHITE.id, customBg = 0xFFFFFFFF.toInt(), customFg = 0xFF000000.toInt(),
            pageAnim = "none", paged = true, boldText = true)
        BIG -> l.copy(fontSize = if (l.bigLevel >= 2) 30 else 24, lineSpacing = 2.0f, letterSpacing = 0.05f, font = "sans")
        IMMERSIVE -> l.copy(immersive = true)
        else -> l
    }

    /** 打开或关闭一个场景 */
    fun toggle(l: Look, s: String, on: Boolean): Look {
        if (on) {
            if (s in l.scenes) return l
            val snap = l.copy(scenes = emptyList(), saved = emptyMap())
            return effect(l, s).copy(scenes = l.scenes + s, saved = l.saved + (s to snap))
        }
        if (s !in l.scenes) return l
        val snap = l.saved[s] ?: return l.copy(scenes = l.scenes - s)
        var out = l
        val saved = l.saved.toMutableMap()
        val later = l.scenes.drop(l.scenes.indexOf(s) + 1)
        for (f in fields(s)) {
            val heir = later.firstOrNull { f in fields(it) }
            if (heir != null) {
                // 后开的场景也改了这一项：把「最早的原值」交给它，等它关时再写回
                saved[heir]?.let { saved[heir] = copyField(it, snap, f) }
            } else {
                out = copyField(out, snap, f)
            }
        }
        saved.remove(s)
        return out.copy(scenes = l.scenes - s, saved = saved, nightByTimer = if (s == NIGHT) false else out.nightByTimer)
    }

    /** 当前时刻（一天里的第几分钟）在不在夜读时段里；时段可以跨午夜 */
    fun inNightWindow(minute: Int, from: Int, to: Int): Boolean =
        if (from == to) false else if (from < to) minute in from until to else minute >= from || minute < to
}
