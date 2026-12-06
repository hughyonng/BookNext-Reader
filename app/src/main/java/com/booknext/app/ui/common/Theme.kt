package com.booknext.app.ui.common

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/*
 * 界面配色「纸墨 + 朱砂」（设计文档 §六）：中性的纸色和墨色分层，不用阴影；
 * 唯一的品牌色朱砂只用在选中、主要按钮、统计数字上。
 */
object Ink {
    val Bg = Color(0xFFF6F5F2)
    val Card = Color(0xFFFFFFFF)
    val Text = Color(0xFF1C1B19)
    val Text2 = Color(0xFF5D5A54)
    val Line = Color(0xFFDAD6CE)
    val Cinnabar = Color(0xFFB3422E)
    val CinnabarSoft = Color(0xFFF6E3DE)

    val BgDark = Color(0xFF141312)
    val CardDark = Color(0xFF1F1E1C)
    val TextDark = Color(0xFFE8E5DF)
    val Text2Dark = Color(0xFFA39E95)
    val LineDark = Color(0xFF3A3835)
    val CinnabarDark = Color(0xFFE8826D)
    val OnCinnabarDark = Color(0xFF2A120C)
    val CinnabarSoftDark = Color(0xFF3A2520)
}

val InkLight = lightColorScheme(
    primary = Ink.Cinnabar,
    onPrimary = Color.White,
    primaryContainer = Ink.CinnabarSoft,
    onPrimaryContainer = Color(0xFF5C1D12),
    secondary = Ink.Text2,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFECE9E3),
    onSecondaryContainer = Ink.Text,
    tertiary = Ink.Cinnabar,
    background = Ink.Bg,
    onBackground = Ink.Text,
    surface = Ink.Bg,
    onSurface = Ink.Text,
    surfaceVariant = Color(0xFFEDEBE6),
    onSurfaceVariant = Ink.Text2,
    surfaceContainerLowest = Ink.Card,
    surfaceContainerLow = Ink.Card,
    surfaceContainer = Ink.Card,
    surfaceContainerHigh = Color(0xFFF1EFEB),
    surfaceContainerHighest = Color(0xFFEAE7E1),
    outline = Ink.Line,
    outlineVariant = Ink.Line,
    error = Color(0xFFB3261E),
)

val InkDark = darkColorScheme(
    primary = Ink.CinnabarDark,
    onPrimary = Ink.OnCinnabarDark,
    primaryContainer = Ink.CinnabarSoftDark,
    onPrimaryContainer = Color(0xFFFFDAD2),
    secondary = Ink.Text2Dark,
    onSecondary = Ink.BgDark,
    secondaryContainer = Color(0xFF2A2927),
    onSecondaryContainer = Ink.TextDark,
    tertiary = Ink.CinnabarDark,
    background = Ink.BgDark,
    onBackground = Ink.TextDark,
    surface = Ink.BgDark,
    onSurface = Ink.TextDark,
    surfaceVariant = Color(0xFF26251F),
    onSurfaceVariant = Ink.Text2Dark,
    surfaceContainerLowest = Ink.CardDark,
    surfaceContainerLow = Ink.CardDark,
    surfaceContainer = Ink.CardDark,
    surfaceContainerHigh = Color(0xFF282725),
    surfaceContainerHighest = Color(0xFF302F2C),
    outline = Ink.LineDark,
    outlineVariant = Ink.LineDark,
    error = Color(0xFFF2B8B5),
)

// 旧设置页用过的主题列表，保留定义以免旧代码引用出错（界面已不再显示）
data class AppTheme(val id: String, val name: String, val primary: Color, val background: Color, val surface: Color)
val AppThemes = listOf(AppTheme("ink", "纸墨", Ink.Cinnabar, Ink.Bg, Ink.Card))
val LocalAppTheme = compositionLocalOf { AppThemes[0] }

/** 当前界面是不是深色 */
val LocalDarkUi = staticCompositionLocalOf { false }

/** 数字等宽（进度、时间、页码） */
fun TextStyle.tnum(): TextStyle = copy(fontFeatureSettings = "tnum")

@Composable
fun BookNextTheme(
    /** "system" / "light" / "dark" */
    appearance: String = "system",
    dynamicColor: Boolean = false,
    uiFontScale: Float = 1.0f,
    content: @Composable () -> Unit,
) {
    val sysDark = isSystemInDarkTheme()
    val dark = when (appearance) { "light" -> false; "dark" -> true; else -> sysDark }
    val ctx = LocalContext.current
    val colors = when {
        dynamicColor && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> InkDark
        else -> InkLight
    }
    // 状态栏 / 导航栏图标颜色跟着 App 里选的浅色 / 深色走（之前选「深色」时状态栏还是深色图标，看不清）
    val view = androidx.compose.ui.platform.LocalView.current
    if (!view.isInEditMode) {
        LaunchedEffect(dark) {
            val w = (view.context as? android.app.Activity)?.window ?: return@LaunchedEffect
            androidx.core.view.WindowCompat.getInsetsController(w, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    CompositionLocalProvider(LocalAppTheme provides AppThemes[0], LocalDarkUi provides dark) {
        MaterialTheme(colorScheme = colors, typography = uiTypography(uiFontScale), content = content)
    }
}

private fun uiTypography(scale: Float): Typography {
    val b = Typography()
    fun TextStyle.s(): TextStyle = copy(
        fontSize = (fontSize.value * scale).sp,
        lineHeight = (lineHeight.value * scale).sp,
        fontFamily = FontFamily.SansSerif,
    )
    return Typography(
        displayLarge = b.displayLarge.s(),
        displayMedium = b.displayMedium.s(),
        displaySmall = b.displaySmall.s(),
        // 全 App 统一：页面标题 26 / 分组 13 / 主文字 16 / 说明 13
        headlineLarge = b.headlineLarge.copy(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold).s(),
        headlineMedium = b.headlineMedium.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold).s(),
        headlineSmall = b.headlineSmall.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold).s(),
        titleLarge = b.titleLarge.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium).s(),
        titleMedium = b.titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold).s(),
        titleSmall = b.titleSmall.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium).s(),
        bodyLarge = b.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp).s(),
        bodyMedium = b.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp).s(),
        bodySmall = b.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp).s(),
        labelLarge = b.labelLarge.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium).s(),
        labelMedium = b.labelMedium.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium).s(),
        labelSmall = b.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium).s(),
    )
}
