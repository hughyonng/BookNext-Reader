package com.booknext.app.ui.reader.look

import android.content.Context
import android.graphics.Typeface
import java.io.File

/**
 * 正文字体：不内置任何字体，只用系统字体（检测得到才显示宋体 / 楷体）+ 用户导入的 ttf / otf。
 * key："system" 系统默认 / "sans" 黑体 / "serif" 宋体 / "kai" 楷体 / "file:<路径>" 导入的字体
 */
object Fonts {
    data class Opt(val key: String, val label: String)

    private val systemFiles: List<String> by lazy {
        try { File("/system/fonts").list()?.toList() ?: emptyList() } catch (_: Exception) { emptyList() }
    }

    private val kaiFile: File? by lazy {
        systemFiles.firstOrNull { n -> val l = n.lowercase(); l.contains("kai") || n.contains("楷") }?.let { File("/system/fonts", it) }
    }

    val hasSerifCjk: Boolean by lazy {
        systemFiles.any { n -> val l = n.lowercase(); (l.contains("serif") && (l.contains("cjk") || l.contains("sc") || l.contains("han"))) || l.contains("song") }
    }

    val hasKai: Boolean get() = kaiFile != null

    fun imported(ctx: Context): List<File> =
        File(ctx.filesDir, "fonts").listFiles()?.filter { it.isFile && it.extension.lowercase() in setOf("ttf", "otf") }?.sortedBy { it.name } ?: emptyList()

    fun options(ctx: Context): List<Opt> = buildList {
        add(Opt("system", "系统默认"))
        add(Opt("sans", "黑体"))
        if (hasSerifCjk) add(Opt("serif", "宋体"))
        if (hasKai) add(Opt("kai", "楷体"))
        imported(ctx).forEach { add(Opt("file:" + it.absolutePath, it.nameWithoutExtension.take(12))) }
    }

    /** 主题默认字体在这台手机上不可用时退回黑体 */
    fun resolve(key: String): String = when {
        key == "serif" && !hasSerifCjk -> "serif"
        key == "kai" && !hasKai -> "sans"
        key.startsWith("file:") && !File(key.removePrefix("file:")).exists() -> "sans"
        else -> key
    }

    /** EPUB（Readium）用的字体名 */
    fun readium(key: String): org.readium.r2.navigator.preferences.FontFamily? = when (resolve(key)) {
        "sans" -> org.readium.r2.navigator.preferences.FontFamily.SANS_SERIF
        "serif" -> org.readium.r2.navigator.preferences.FontFamily.SERIF
        "kai" -> org.readium.r2.navigator.preferences.FontFamily("KaiTi")
        "system" -> null
        else -> null
    }

    /** TXT / Compose 正文用的字体 */
    fun typeface(key: String): Typeface = when (val k = resolve(key)) {
        "serif" -> Typeface.SERIF
        "kai" -> kaiFile?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() } ?: Typeface.SANS_SERIF
        "system" -> Typeface.DEFAULT
        else -> if (k.startsWith("file:")) runCatching { Typeface.createFromFile(k.removePrefix("file:")) }.getOrDefault(Typeface.SANS_SERIF) else Typeface.SANS_SERIF
    }

    /** 旧版 TXT 阅读器用的字体名（fontFamily 参数） */
    fun legacyName(key: String): String = when (resolve(key)) {
        "serif" -> "serif"
        "system" -> "sans-serif"
        else -> "sans-serif"
    }
}
