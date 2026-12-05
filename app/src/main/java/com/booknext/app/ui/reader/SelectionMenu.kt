package com.booknext.app.ui.reader

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.booknext.app.data.local.db.AnnotationEntity

/** 长按菜单第二行的功能。默认顺序由 [companion.defaultOrder] 固定。 */
enum class MenuAction(val key: String, val label: String, val icon: ImageVector) {
    COPY("copy", "复制", Icons.Default.ContentCopy),
    PARAGRAPH("para", "选中本段", Icons.Default.ViewHeadline),
    TRANSLATE("translate", "翻译", Icons.Default.Translate),
    AI("ai", "AI解读", Icons.Default.AutoAwesome),
    TTS("tts", "朗读", Icons.Default.RecordVoiceOver),
    QUOTE("quote", "收藏（金句卡片）", Icons.Default.Star),
    NOTE("note", "批注（写想法）", Icons.Default.EditNote),
    BILINGUAL_RETRANSLATE("retranslate", "换引擎重翻", Icons.Default.Refresh);

    companion object {
        val defaultOrder = listOf(COPY, PARAGRAPH, TRANSLATE, AI, TTS, QUOTE, NOTE, BILINGUAL_RETRANSLATE)
        val defaultHidden = setOf(BILINGUAL_RETRANSLATE)
        fun byKey(k: String): MenuAction? = entries.firstOrNull { it.key == k }
    }
}

/**
 * 长按菜单的设置：功能顺序、隐藏哪些、上次用的划线样式和颜色、金句卡片是否同时存划线。
 * 存在 SharedPreferences「selection_menu」（属于阅读设置，不含任何密钥）。
 */
class SelectionMenuPrefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("selection_menu", Context.MODE_PRIVATE)
    init {
        // 2026-12-06：菜单改成七项固定名称和顺序。旧版本保存的顺序要迁移一次，
        // 否则用户永远看不到新默认值。
        if (p.getInt("menu_version", 0) < 2) {
            p.edit()
                .putString("order", MenuAction.defaultOrder.joinToString(",") { it.key })
                .putString("hidden", MenuAction.defaultHidden.joinToString(",") { it.key })
                .putInt("menu_version", 2)
                .apply()
        }
    }

    /** 全部功能按用户排好的顺序（新增的功能排到最后） */
    var order: List<MenuAction>
        get() = parseOrder(p.getString("order", null))
        set(v) { p.edit().putString("order", v.joinToString(",") { it.key }).apply() }

    var hidden: Set<MenuAction>
        get() = (p.getString("hidden", "") ?: "").split(',').mapNotNull { MenuAction.byKey(it) }.toSet()
        set(v) { p.edit().putString("hidden", v.joinToString(",") { it.key }).apply() }

    val visible: List<MenuAction> get() = order.filter { it !in hidden }

    var lastKind: MarkKind
        get() = MarkKind.of(p.getString("kind", "highlight"))
        set(v) { p.edit().putString("kind", v.key).apply() }

    var lastColor: HighlightStyle
        get() = HighlightStyles.byKey(p.getString("color", "yellow"))
        set(v) { p.edit().putString("color", v.key).apply() }

    var quoteSavesMark: Boolean
        get() = p.getBoolean("quote_mark", true)
        set(v) { p.edit().putBoolean("quote_mark", v).apply() }

    /** 金句卡片：上次选的比例、字体、是否显示日期 */
    var quoteRatio: String
        get() = p.getString("quote_ratio", QuoteRatio.PORTRAIT.key) ?: QuoteRatio.PORTRAIT.key
        set(v) { p.edit().putString("quote_ratio", v).apply() }
    var quoteFont: String
        get() = p.getString("quote_font", QuoteFont.AUTO.key) ?: QuoteFont.AUTO.key
        set(v) { p.edit().putString("quote_font", v).apply() }
    var quoteDate: Boolean
        get() = p.getBoolean("quote_date", false)
        set(v) { p.edit().putBoolean("quote_date", v).apply() }

    companion object {
        fun parseOrder(s: String?): List<MenuAction> {
            val saved = (s ?: "").split(',').mapNotNull { MenuAction.byKey(it.trim()) }.distinct()
            return saved + MenuAction.defaultOrder.filter { it !in saved }
        }
    }
}

/** 选中的文字和它的上下文（交给翻译、AI 解读、金句卡片、写想法用） */
data class SelectionPayload(
    val text: String,
    /** Readium Locator 的 JSON（EPUB），或 txt_line_行_起_止（TXT） */
    val locatorJson: String,
    val chapter: String = "",
    /** 这一章里选区之前的文字（AI 解读只用最后约 1500 字） */
    val before: String = "",
    /** 选区所在的整段 */
    val paragraph: String = "",
    /** 点的是已有的划线 */
    val existing: AnnotationEntity? = null,
    /** 「从这里朗读」：从选区所在的句子到本章结尾 */
    val fromHere: String = "",
)

/** 阅读页（ReaderScreen）处理长按菜单的动作：划线存数据库、打开阅读助手 / 金句卡片 / 写想法、开始朗读 */
class SelectionHandlers(
    /** 新划线 */
    val onMark: (SelectionPayload, MarkKind, HighlightStyle) -> Unit,
    /** 已有划线换样式或颜色 */
    val onRestyle: (AnnotationEntity, MarkKind, HighlightStyle) -> Unit,
    val onDelete: (AnnotationEntity) -> Unit,
    /** 写想法、翻译、AI 解读、金句卡片、从这里朗读（复制和选中本段由各格式自己处理） */
    val onAction: (MenuAction, SelectionPayload) -> Unit,
)

/** 两行菜单的位置：浮在选区上方，空间不够时放到下方 */
fun menuOffset(anchor: Rect, menu: IntSize, container: IntSize, margin: Float, gap: Float, topSafe: Float): IntOffset {
    val w = menu.width.toFloat()
    val h = menu.height.toFloat()
    val x = (anchor.center.x - w / 2f).coerceIn(margin, (container.width - w - margin).coerceAtLeast(margin))
    val above = anchor.top - gap - h
    val y = if (above >= topSafe) above
    else (anchor.bottom + gap).coerceAtMost((container.height - h - margin).coerceAtLeast(topSafe))
    return IntOffset(x.toInt(), y.toInt())
}

/**
 * 长按选中后唯一的菜单（EPUB / TXT / PDF 电子书形态共用）。
 * 第一行：样式按钮（背景高亮 → 下划线 → 波浪线）+ 4 色；点已有划线时当前颜色带勾、最右边多一个「删除」。
 * 第二行：功能，可以左右滑。
 */
@Composable
fun SelectionMenu(
    anchor: Rect,
    containerSize: IntSize,
    kind: MarkKind,
    existing: AnnotationEntity?,
    actions: List<MenuAction>,
    night: Boolean,
    onKindChange: (MarkKind) -> Unit,
    onColor: (HighlightStyle) -> Unit,
    onDelete: () -> Unit,
    onAction: (MenuAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    var size by remember { mutableStateOf(IntSize.Zero) }
    val margin = with(density) { 8.dp.toPx() }
    val gap = with(density) { 10.dp.toPx() }
    val topSafe = with(density) { 24.dp.toPx() }
    val curColor = existing?.let { HighlightStyles.colorOf(it) }
    val bg = if (night) Color(0xFF2B2926) else Color(0xFFFFFCF7)
    val fg = if (night) Color(0xFFE8E2D8) else Color(0xFF2A2622)
    val line = fg.copy(alpha = 0.12f)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bg,
        contentColor = fg,
        shadowElevation = 10.dp,
        modifier = modifier
            .widthIn(max = 380.dp)
            .onSizeChanged { size = it }
            .offset { menuOffset(anchor, size, containerSize, margin, gap, topSafe) }
            .alpha(if (size == IntSize.Zero) 0f else 1f)
            .semantics { contentDescription = "长按菜单" },
    ) {
        Column {
            // 第一行：划线
            Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                val styleIcon = when (kind) {
                    MarkKind.HIGHLIGHT -> Icons.Default.FormatColorFill
                    MarkKind.UNDERLINE -> Icons.Default.FormatUnderlined
                    MarkKind.WAVY -> Icons.Default.Waves
                }
                Row(
                    Modifier.clip(RoundedCornerShape(10.dp)).clickable { onKindChange(kind.next()) }
                        .semantics { contentDescription = "划线样式：${kind.label}，点一下换下一种" }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(styleIcon, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(kind.label, fontSize = 12.sp)
                }
                Spacer(Modifier.width(6.dp))
                HighlightStyles.COLORS.forEach { st ->
                    val selected = curColor?.key == st.key
                    Box(
                        Modifier.padding(horizontal = 5.dp).size(30.dp).clip(CircleShape)
                            .background(Color(st.color))
                            .border(if (selected) 2.dp else 0.dp, if (selected) fg else Color.Transparent, CircleShape)
                            .clickable { onColor(st) }
                            .semantics { contentDescription = st.label + if (selected) "（当前）" else "" },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = Color(0xFF2A2622))
                    }
                }
                if (existing != null) {
                    Spacer(Modifier.weight(1f, fill = false).width(4.dp))
                    IconButton(onClick = onDelete, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "删除划线")
                    }
                }
            }
            HorizontalDivider(color = line)
            // 第二行：功能（可左右滑）
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 4.dp)) {
                actions.forEach { a ->
                    val itemWidth = when (a) {
                        MenuAction.TTS, MenuAction.QUOTE, MenuAction.NOTE -> 96.dp
                        else -> 64.dp
                    }
                    Column(
                        Modifier.width(itemWidth).clip(RoundedCornerShape(10.dp)).clickable { onAction(a) }.padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(a.icon, null, Modifier.size(22.dp))
                        Spacer(Modifier.height(2.dp))
                        Text(a.label, fontSize = 11.sp, maxLines = 1, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

/** 「从这里朗读」时底部的迷你播放条：暂停 / 继续、停止 */
@Composable
fun MiniTtsBar(
    playing: Boolean,
    paused: Boolean,
    onPauseResume: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    /** 一行进度：「本章 45% · 还要约 6 分钟　全书 12% · 约 5 小时」 */
    info: String? = null,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shadowElevation = 6.dp,
        modifier = modifier.semantics { contentDescription = "朗读播放条" },
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.RecordVoiceOver, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.widthIn(max = 240.dp)) {
                Text(if (paused) "已暂停" else if (playing) "正在朗读" else "准备朗读…", style = MaterialTheme.typography.labelLarge)
                if (!info.isNullOrBlank()) {
                    Text(info, fontSize = 11.sp, maxLines = 2, lineHeight = 14.sp,
                        modifier = Modifier.alpha(0.8f).semantics { contentDescription = "听书进度：$info" })
                }
            }
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = onPauseResume) {
                Icon(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause, contentDescription = if (paused) "继续朗读" else "暂停朗读")
            }
            IconButton(onClick = onStop) { Icon(Icons.Default.Stop, contentDescription = "停止朗读") }
        }
    }
}
