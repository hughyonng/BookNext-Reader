package com.booknext.app.ui.reader

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.booknext.app.ui.common.tnum
import com.booknext.app.ui.reader.epub.BilingualProbe
import com.booknext.app.ui.reader.look.Fonts
import com.booknext.app.ui.reader.look.Look
import com.booknext.app.ui.reader.look.ReadThemes
import com.booknext.app.ui.reader.look.Scenes
import com.booknext.app.util.zh.ZhMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Aa 面板：顶部切换「排版 / 模式」两页，改了马上在后面的正文里看到 */
@Composable
fun AaPanel(onOrientationChange: (String) -> Unit) {
    val b = LocalReaderBridge.current ?: return
    var tab by remember { mutableIntStateOf(0) }
    Column {
        TabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("排版") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("模式") })
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (tab == 0) {
                if (b.kind == "pdf") PdfLayoutPage(b) else TypographyPage(b, onOrientationChange)
            } else ModesPage(b)
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun Label(t: String) = Text(t, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(options: List<Pair<T, String>>, selected: T?, enabled: Boolean = true, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { (k, label) ->
            FilterChip(selected = selected == k, onClick = { onSelect(k) }, label = { Text(label) }, enabled = enabled,
                modifier = Modifier.heightIn(min = 40.dp))
        }
    }
}

@Composable
private fun SwitchLine(title: String, sub: String? = null, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun TypographyPage(b: ReaderBridge, onOrientationChange: (String) -> Unit) {
    val l = b.look
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var more by remember { mutableStateOf(false) }
    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val f = withContext(Dispatchers.IO) {
                runCatching {
                    val name = (uri.lastPathSegment ?: "font").substringAfterLast('/').substringAfterLast(':')
                    val ext = if (name.lowercase().endsWith(".otf")) "otf" else "ttf"
                    val dir = File(ctx.filesDir, "fonts").apply { mkdirs() }
                    val out = File(dir, name.substringBeforeLast('.').take(24) + "." + ext)
                    ctx.contentResolver.openInputStream(uri)?.use { i -> out.outputStream().use { i.copyTo(it) } }
                    android.graphics.Typeface.createFromFile(out); out
                }.getOrNull()
            }
            if (f != null) b.updateLook { it.copy(font = "file:" + f.absolutePath) }
            else Toast.makeText(ctx, "这个文件不是可用的字体（支持 ttf / otf）", Toast.LENGTH_LONG).show()
        }
    }

    // ── 文字 ──
    Label("文字")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("字号", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        FilledTonalIconButton(onClick = { b.updateLook { it.copy(fontSize = (it.fontSize - 1).coerceAtLeast(12)) } }, modifier = Modifier.size(48.dp)) {
            Text("A-", fontSize = 14.sp)
        }
        Text("${l.fontSize}", style = MaterialTheme.typography.titleMedium.tnum(), modifier = Modifier.widthIn(min = 48.dp).padding(horizontal = 12.dp))
        FilledTonalIconButton(onClick = { b.updateLook { it.copy(fontSize = (it.fontSize + 1).coerceAtMost(40)) } }, modifier = Modifier.size(48.dp)) {
            Text("A+", fontSize = 18.sp)
        }
    }
    val fonts = remember { Fonts.options(ctx) }
    Chips(fonts.map { it.key to it.label } + ("__import" to "导入字体…"), l.effectiveFont(b.systemDark)) { k ->
        if (k == "__import") fontPicker.launch("*/*") else b.updateLook { it.copy(font = k) }
    }
    Text("行距", style = MaterialTheme.typography.bodyMedium)
    Chips(listOf(1.4f to "紧凑", 1.6f to "较紧", 1.8f to "标准", 2.0f to "宽松", 2.3f to "很宽"), l.effectiveLineSpacing(b.systemDark)) { v ->
        b.updateLook { it.copy(lineSpacing = v) }
    }
    if (b.kind != "pdf") {
        Text("繁简", style = MaterialTheme.typography.bodyMedium)
        Chips(ZhMode.entries.map { it to it.label }, b.zhMode) { m -> b.updateBook { it.copy(zh = m.key) } }
        if (b.zhMode == ZhMode.TO_TW || b.zhMode == ZhMode.TO_HK) {
            SwitchLine("连用词一起转换", "如 软件 → 軟體、内存 → 記憶體", b.bookLook.zhPhrases) { v -> b.updateBook { it.copy(zhPhrases = v) } }
        }
        b.zhProgress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
    }

    // ── 配色 ──
    Label("配色")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        (ReadThemes.ALL.map { it.id to it } + (ReadThemes.FOLLOW to ReadThemes.resolve(ReadThemes.FOLLOW, b.systemDark))).forEach { (id, t) ->
            val sel = l.theme == id && !l.isCustomColor
            Column(horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                    b.updateLook { it.copy(theme = id, customBg = null, customFg = null, lineSpacing = 0f, font = "") }
                }.padding(2.dp).semantics { contentDescription = "正文主题 " + if (id == ReadThemes.FOLLOW) "跟随外观" else t.name }) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(Color(t.bg))
                    .border(if (sel) 3.dp else 1.dp, if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape),
                    contentAlignment = Alignment.Center) { Text("文", color = Color(t.fg), fontWeight = FontWeight.Bold) }
                Text(if (id == ReadThemes.FOLLOW) "跟随" else t.name, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    if (l.isCustomColor) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("自定义", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { b.updateLook { it.copy(customBg = null, customFg = null) } }) { Text("恢复主题默认") }
        }
    }
    Text("文字浓淡", style = MaterialTheme.typography.bodyMedium)
    val t = l.readTheme(b.systemDark)
    var strength by remember(l.theme) { mutableFloatStateOf(1f) }
    Slider(value = strength, onValueChange = { s ->
        strength = s
        b.updateLook { it.copy(customFg = if (s >= 0.99f) null else mixColor(t.fg, t.bg, 1f - s)) }
    }, valueRange = 0.6f..1f)
    Text("调暗 ${(l.dim * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
    Slider(value = l.dim, onValueChange = { v -> b.updateLook { it.copy(dim = v) } }, valueRange = 0f..0.6f)

    // ── 版式 ──
    Label("版式")
    if (b.kind == "epub") {
        Chips(listOf(false to "横排", true to "竖排"), b.vertical) { v -> b.updateBook { it.copy(vertical = v) } }
    }
    Chips(listOf(true to "翻页", false to "上下滚动"), if (b.vertical) true else l.paged, enabled = !b.vertical) { v -> b.updateLook { it.copy(paged = v) } }
    if (b.vertical) Text("竖排只支持翻页（从右往左翻）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("边距", style = MaterialTheme.typography.bodyMedium)
    Chips(listOf(3 to "窄", 6 to "标准", 9 to "宽", 12 to "很宽"), l.margin) { v -> b.updateLook { it.copy(margin = v) } }
    TextButton(onClick = { more = !more }) { Text(if (more) "收起" else "更多设置") }
    if (more) {
        Text("字距", style = MaterialTheme.typography.bodyMedium)
        Slider(value = l.letterSpacing, onValueChange = { v -> b.updateLook { it.copy(letterSpacing = v) } }, valueRange = 0f..0.2f)
        Text("段距 ${"%.1f".format(l.paraSpacing)} 行", style = MaterialTheme.typography.bodyMedium)
        Slider(value = l.paraSpacing, onValueChange = { v -> b.updateLook { it.copy(paraSpacing = v) } }, valueRange = 0f..1.5f)
        SwitchLine("两端对齐", null, l.justify) { v -> b.updateLook { it.copy(justify = v) } }
        SwitchLine("首行缩进 2 字", null, l.indent) { v -> b.updateLook { it.copy(indent = v) } }
        SwitchLine("正文边缘信息", "章节、时间、电量、进度", l.edgeInfo) { v -> b.updateLook { it.copy(edgeInfo = v) } }
        Text("屏幕方向", style = MaterialTheme.typography.bodyMedium)
        var ori by remember { mutableStateOf("auto") }
        Chips(listOf("auto" to "自动", "portrait" to "竖屏", "landscape" to "横屏"), ori) { k -> ori = k; onOrientationChange(k) }
    }
}

private fun mixColor(a: Int, b: Int, t: Float): Int {
    fun ch(v: Int, s: Int) = (((v shr s) and 0xFF) * (1 - t) + ((b shr s) and 0xFF) * t).toInt().coerceIn(0, 255)
    return (0xFF shl 24) or (ch(a, 16) shl 16) or (ch(a, 8) shl 8) or ch(a, 0)
}

@Composable
private fun PdfLayoutPage(b: ReaderBridge) {
    val bl = b.bookLook
    Label("视图")
    Chips(listOf(false to "连续滚动", true to "逐页翻页"), bl.pdfPaged) { v -> b.updateBook { it.copy(pdfPaged = v) } }
    Chips(listOf("width" to "适合宽度", "height" to "适合高度"), bl.pdfFit) { v -> b.updateBook { it.copy(pdfFit = v, pdfZoom = 1f) } }
    Label("配色")
    SwitchLine("夜间柔和反色", "黑底浅字，图片也会反色", bl.pdfInvert ?: b.look.isNight(b.systemDark)) { v -> b.updateBook { it.copy(pdfInvert = v) } }
    Text("调暗 ${(b.look.dim * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
    Slider(value = b.look.dim, onValueChange = { v -> b.updateLook { it.copy(dim = v) } }, valueRange = 0f..0.6f)
    b.pdfSwitch?.let { s ->
        if (!s.enabled) Text(s.reason ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SceneCard(icon: ImageVector, title: String, desc: String, on: Boolean, onChange: (Boolean) -> Unit, extra: @Composable ColumnScope.() -> Unit = {}) {
    Surface(shape = RoundedCornerShape(16.dp), color = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = on, onCheckedChange = onChange)
            }
            if (on) extra()
        }
    }
}

@Composable
private fun ModesPage(b: ReaderBridge) {
    val l = b.look
    Label("场景（关掉后自动恢复原来的设置）")
    SceneCard(Icons.Default.Bedtime, "夜读", "墨夜配色，插图降低亮度", Scenes.NIGHT in l.scenes, { b.toggleScene(Scenes.NIGHT, it) }) {
        SwitchLine("定时自动开关", "%02d:%02d – %02d:%02d".format(l.nightFrom / 60, l.nightFrom % 60, l.nightTo / 60, l.nightTo % 60), l.nightAuto) { v ->
            b.updateLook { it.copy(nightAuto = v) }
        }
        if (l.nightAuto) Chips(listOf((22 * 60 to 7 * 60) to "22:00–07:00", (21 * 60 to 6 * 60) to "21:00–06:00", (23 * 60 to 7 * 60) to "23:00–07:00"),
            l.nightFrom to l.nightTo) { (f, t) -> b.updateLook { it.copy(nightFrom = f, nightTo = t) } }
    }
    if (Scenes.NIGHT !in l.scenes && l.nightAuto) {
        SwitchLine("夜读定时", "%02d:%02d 自动打开夜读".format(l.nightFrom / 60, l.nightFrom % 60), true) { v -> b.updateLook { it.copy(nightAuto = v) } }
    }
    SceneCard(Icons.Default.Spa, "护眼", "宣纸暖色 + 定时提醒休息（手机屏幕没法真正过滤蓝光）", Scenes.EYE in l.scenes, { b.toggleScene(Scenes.EYE, it) }) {
        Chips(listOf(20 to "20 分钟", 30 to "30 分钟", 45 to "45 分钟"), l.eyeMinutes) { v -> b.updateLook { it.copy(eyeMinutes = v) } }
    }
    SceneCard(Icons.Default.Contrast, "墨水屏", "纯黑白、正文略加粗、没有翻页动画", Scenes.EINK in l.scenes, { b.toggleScene(Scenes.EINK, it) })
    SceneCard(Icons.Default.FormatSize, "大字", "加大字号、行距和字距，用黑体", Scenes.BIG in l.scenes, { b.toggleScene(Scenes.BIG, it) }) {
        Chips(listOf(1 to "大（24）", 2 to "特大（30）"), l.bigLevel) { v ->
            // 先关再开，按新的档位重新放大
            b.updateLook { it.copy(bigLevel = v) }
            b.toggleScene(Scenes.BIG, false); b.toggleScene(Scenes.BIG, true)
        }
    }
    SceneCard(Icons.Default.Fullscreen, "沉浸", "隐藏状态栏和导航栏，屏幕常亮", Scenes.IMMERSIVE in l.scenes, { b.toggleScene(Scenes.IMMERSIVE, it) })
    Label("翻页")
    SwitchLine("自动翻页", if (l.autoPage) "每页 ${l.autoSeconds} 秒（滚动模式下按这个速度慢慢滚）" else null, l.autoPage) { v -> b.updateLook { it.copy(autoPage = v) } }
    if (l.autoPage) Slider(value = l.autoSeconds.toFloat(), onValueChange = { v -> b.updateLook { it.copy(autoSeconds = v.toInt()) } }, valueRange = 5f..90f)
    SwitchLine("单手翻页", "点任意处下一页，双击呼出菜单，下滑回上一页", l.oneHand) { v -> b.updateLook { it.copy(oneHand = v) } }
    SwitchLine("音量键翻页", null, l.volumeKeys) { v -> b.updateLook { it.copy(volumeKeys = v) } }
    Text("翻页动画", style = MaterialTheme.typography.bodyMedium)
    Chips(listOf("slide" to "滑动", "cover" to "覆盖", "none" to "无"), l.pageAnim) { v -> b.updateLook { it.copy(pageAnim = v) } }
    // 第 4 轮 C0：双语对照的技术小样，只在测试版出现（正式版看不到）
    if (com.booknext.app.BuildConfig.DEBUG && b.kind != "pdf") BilingualProbeSection()
}

/** 双语小样（开发中）：用假译文比较「候选一：属性+样式」和「候选二：插入节点」，见 BilingualProbe */
@Composable
private fun BilingualProbeSection() {
    val s by BilingualProbe.state.collectAsState()
    Label("双语小样（开发中）")
    Text("只在测试版出现：用不联网的假译文比较两种显示方式（只对 EPUB / TXT 的电子书生效）",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Chips(BilingualProbe.Mode.entries.map { it to it.label }, s.mode) { m -> BilingualProbe.state.value = BilingualProbe.state.value.copy(mode = m) }
    SwitchLine("仅译文", "隐藏原文、只显示译文（看选区和划线怎么表现）", s.onlyTranslation, enabled = s.mode != BilingualProbe.Mode.OFF) { v ->
        BilingualProbe.state.value = BilingualProbe.state.value.copy(onlyTranslation = v)
    }
}
