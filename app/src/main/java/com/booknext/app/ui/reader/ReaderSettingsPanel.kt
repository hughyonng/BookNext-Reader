package com.booknext.app.ui.reader

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Spa
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.booknext.app.ui.common.tnum
import com.booknext.app.ui.reader.epub.BilingualProbe
import com.booknext.app.ui.reader.look.Fonts
import com.booknext.app.ui.reader.look.ReadThemes
import com.booknext.app.ui.reader.look.Scenes
import com.booknext.app.util.zh.ZhMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class ReaderSettingsTab(val label: String) {
    TEXT("文字"),
    COLOR("配色"),
    LAYOUT("版式"),
    SCENE("场景"),
}

/** Aa 面板：文字 / 配色 / 版式 / 场景四个等宽页签。 */
@Composable
fun ReaderSettingsPanel(onOrientationChange: (String) -> Unit) {
    val bridge = LocalReaderBridge.current ?: return
    val tabs = if (bridge.kind == "pdf") listOf(ReaderSettingsTab.COLOR, ReaderSettingsTab.LAYOUT)
    else ReaderSettingsTab.entries.toList()
    var selected by remember(bridge.kind) {
        mutableStateOf(if (bridge.kind == "pdf") ReaderSettingsTab.LAYOUT else ReaderSettingsTab.TEXT)
    }

    Column {
        ReaderSettingsTabs(tabs, selected) { selected = it }
        key(selected) {
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                when (selected) {
                    ReaderSettingsTab.TEXT -> TextSettingsPage(bridge)
                    ReaderSettingsTab.COLOR -> if (bridge.kind == "pdf") PdfColorPage(bridge) else ColorSettingsPage(bridge)
                    ReaderSettingsTab.LAYOUT -> if (bridge.kind == "pdf") PdfLayoutPage(bridge) else LayoutSettingsPage(bridge, onOrientationChange)
                    ReaderSettingsTab.SCENE -> SceneSettingsPage(bridge)
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun ReaderSettingsTabs(
    tabs: List<ReaderSettingsTab>,
    selected: ReaderSettingsTab,
    onSelect: (ReaderSettingsTab) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            tabs.forEach { tab ->
                val active = tab == selected
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .selectable(selected = active, role = Role.Tab, onClick = { onSelect(tab) })
                        .padding(top = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        tab.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier
                            .fillMaxWidth(0.42f)
                            .height(2.dp)
                            .background(
                                if (active) MaterialTheme.colorScheme.primary else Color.Transparent,
                                RoundedCornerShape(1.dp),
                            ),
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun TextSettingsPage(bridge: ReaderBridge) {
    val look = bridge.look
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var fontDialog by remember { mutableStateOf(false) }
    var lineDialog by remember { mutableStateOf(false) }
    var zhDialog by remember { mutableStateOf(false) }
    val fonts = remember { Fonts.options(ctx) }
    val fontKey = look.effectiveFont(bridge.systemDark)
    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val name = (uri.lastPathSegment ?: "font").substringAfterLast('/').substringAfterLast(':')
                    val ext = if (name.lowercase().endsWith(".otf")) "otf" else "ttf"
                    val dir = File(ctx.filesDir, "fonts").apply { mkdirs() }
                    val out = File(dir, name.substringBeforeLast('.').take(24) + "." + ext)
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        out.outputStream().use { output -> input.copyTo(output) }
                    }
                    android.graphics.Typeface.createFromFile(out)
                    out
                }.getOrNull()
            }
            if (file != null) bridge.updateLook { it.copy(font = "file:" + file.absolutePath) }
            else Toast.makeText(ctx, "这个文件不是可用的字体（支持 ttf / otf）", Toast.LENGTH_LONG).show()
        }
    }

    PreviewCard("阅读让我们在文字之间，发现新的理解。留一点安静的时间，按自己的节奏读下去。")

    Section("文字样式") {
        SettingValueRow(
            title = "字体",
            value = fonts.firstOrNull { it.key == fontKey }?.label ?: "自定义字体",
            onClick = { fontDialog = true },
        )
        SettingValueRow(
            title = "行距",
            value = lineSpacingLabel(look.effectiveLineSpacing(bridge.systemDark)),
            onClick = { lineDialog = true },
        )
        SettingValueRow(
            title = "繁简",
            value = bridge.zhMode.label,
            onClick = { zhDialog = true },
            showDivider = false,
        )
        if (bridge.zhMode == ZhMode.TO_TW || bridge.zhMode == ZhMode.TO_HK) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SwitchLine("连用词一起转换", "如 软件 → 軟體、内存 → 記憶體", bridge.bookLook.zhPhrases) { enabled ->
                bridge.updateBook { it.copy(zhPhrases = enabled) }
            }
        }
        bridge.zhProgress?.let {
            LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        }
    }

    Section("字号") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(
                onClick = { bridge.updateLook { it.copy(fontSize = (it.fontSize - 1).coerceAtLeast(12)) } },
                modifier = Modifier.size(46.dp),
            ) { Text("A−", fontSize = 13.sp) }
            Slider(
                value = look.fontSize.toFloat(),
                onValueChange = { value -> bridge.updateLook { it.copy(fontSize = value.toInt()) } },
                valueRange = 12f..40f,
                modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
            )
            Text("${look.fontSize}", style = MaterialTheme.typography.titleMedium.tnum(), modifier = Modifier.width(34.dp))
            FilledTonalIconButton(
                onClick = { bridge.updateLook { it.copy(fontSize = (it.fontSize + 1).coerceAtMost(40)) } },
                modifier = Modifier.size(46.dp),
            ) { Text("A＋", fontSize = 16.sp) }
        }
    }

    Section("字距") {
        Slider(
            value = look.letterSpacing,
            onValueChange = { value -> bridge.updateLook { it.copy(letterSpacing = value) } },
            valueRange = 0f..0.2f,
        )
    }
    Section("段距 ${"%.1f".format(look.paraSpacing)} 行") {
        Slider(
            value = look.paraSpacing,
            onValueChange = { value -> bridge.updateLook { it.copy(paraSpacing = value) } },
            valueRange = 0f..1.5f,
        )
    }
    SwitchLine("两端对齐", null, look.justify) { enabled -> bridge.updateLook { it.copy(justify = enabled) } }
    SwitchLine("首行缩进 2 字", null, look.indent) { enabled -> bridge.updateLook { it.copy(indent = enabled) } }

    if (fontDialog) {
        ChoiceRadioDialog(
            title = "字体",
            options = fonts.map { it.key to it.label },
            selected = fontKey,
            onDismiss = { fontDialog = false },
            onSelect = { key ->
                bridge.updateLook { it.copy(font = key) }
                fontDialog = false
            },
            extraAction = "导入字体…" to {
                fontDialog = false
                fontPicker.launch("*/*")
            },
        )
    }
    if (lineDialog) {
        val lineOptions = listOf(1.4f to "紧凑", 1.6f to "较紧", 1.8f to "标准", 2.0f to "宽松", 2.3f to "很宽")
        ChoiceRadioDialog(
            title = "行距",
            options = lineOptions,
            selected = look.effectiveLineSpacing(bridge.systemDark),
            onDismiss = { lineDialog = false },
            onSelect = { value ->
                bridge.updateLook { it.copy(lineSpacing = value) }
                lineDialog = false
            },
        )
    }
    if (zhDialog) {
        ChoiceRadioDialog(
            title = "繁简",
            options = ZhMode.entries.map { it to it.label },
            selected = bridge.zhMode,
            onDismiss = { zhDialog = false },
            onSelect = { mode ->
                bridge.updateBook { it.copy(zh = mode.key) }
                zhDialog = false
            },
        )
    }
}

@Composable
private fun SettingValueRow(
    title: String,
    value: String,
    onClick: () -> Unit,
    showDivider: Boolean = true,
) {
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(
                value,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (showDivider) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun <T> ChoiceRadioDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onDismiss: () -> Unit,
    onSelect: (T) -> Unit,
    extraAction: Pair<String, () -> Unit>? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 430.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                options.forEach { (value, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = value == selected, role = Role.RadioButton) { onSelect(value) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = value == selected, onClick = null)
                        Spacer(Modifier.width(10.dp))
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                extraAction?.let { (label, action) ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    TextButton(onClick = action, modifier = Modifier.fillMaxWidth()) {
                        Text(label)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun lineSpacingLabel(value: Float): String = when {
    value <= 1.45f -> "紧凑"
    value <= 1.65f -> "较紧"
    value <= 1.85f -> "标准"
    value <= 2.1f -> "宽松"
    else -> "很宽"
}

@Composable
private fun ColorSettingsPage(bridge: ReaderBridge) {
    val look = bridge.look
    PreviewCard("阅读让我们在文字之间，发现新的理解。留一点安静的时间，按自己的节奏读下去。")
    Section("正文主题") {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            (ReadThemes.ALL.map { it.id to it } + (ReadThemes.FOLLOW to ReadThemes.resolve(ReadThemes.FOLLOW, bridge.systemDark))).forEach { (id, theme) ->
                val selected = look.theme == id && !look.isCustomColor
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            bridge.updateLook {
                                it.copy(theme = id, customBg = null, customFg = null, lineSpacing = 0f, font = "")
                            }
                        }
                        .padding(2.dp)
                        .semantics {
                            contentDescription = "正文主题 " + if (id == ReadThemes.FOLLOW) "跟随外观" else theme.name
                        },
                ) {
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color(theme.bg))
                            .border(
                                if (selected) 3.dp else 1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("文", color = Color(theme.fg), fontWeight = FontWeight.Bold)
                    }
                    Text(if (id == ReadThemes.FOLLOW) "跟随" else theme.name, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (look.isCustomColor) {
            TextButton(onClick = { bridge.updateLook { it.copy(customBg = null, customFg = null) } }) {
                Text("恢复主题默认")
            }
        }
    }
    Section("文字浓淡") {
        val theme = look.readTheme(bridge.systemDark)
        var strength by remember(look.theme) { mutableFloatStateOf(1f) }
        Slider(
            value = strength,
            onValueChange = { value ->
                strength = value
                bridge.updateLook { it.copy(customFg = if (value >= 0.99f) null else mixColor(theme.fg, theme.bg, 1f - value)) }
            },
            valueRange = 0.6f..1f,
        )
        Hint("越浅越柔和，深色主题会自动保持可读对比度。")
    }
    Section("屏幕亮度") {
        Text("调暗 ${(look.dim * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
        Slider(value = look.dim, onValueChange = { value -> bridge.updateLook { it.copy(dim = value) } }, valueRange = 0f..0.6f)
    }
}

@Composable
private fun LayoutSettingsPage(bridge: ReaderBridge, onOrientationChange: (String) -> Unit) {
    val look = bridge.look
    if (bridge.kind == "epub") {
        Section("阅读方向") {
            ChoiceChips(listOf(false to "横排", true to "竖排"), bridge.vertical) { value ->
                bridge.updateBook { it.copy(vertical = value) }
            }
        }
    }
    Section("翻页方式") {
        ChoiceChips(
            listOf(true to "翻页", false to "上下滚动"),
            if (bridge.vertical) true else look.paged,
            enabled = !bridge.vertical,
        ) { value -> bridge.updateLook { it.copy(paged = value) } }
        if (bridge.vertical) Hint("竖排只支持翻页（从右往左翻）。")
    }
    Section("页边距") {
        ChoiceChips(listOf(3 to "窄", 6 to "标准", 9 to "宽", 12 to "很宽"), look.margin) { value ->
            bridge.updateLook { it.copy(margin = value) }
        }
    }
    OrientationChoices(onOrientationChange)
    SwitchLine("正文边缘信息", "章节、时间、电量、进度", look.edgeInfo) { enabled ->
        bridge.updateLook { it.copy(edgeInfo = enabled) }
    }
    Section("翻页交互") {
        SwitchLine("自动翻页", if (look.autoPage) "每页 ${look.autoSeconds} 秒" else null, look.autoPage) { value ->
            bridge.updateLook { it.copy(autoPage = value) }
        }
        if (look.autoPage) {
            Slider(
                value = look.autoSeconds.toFloat(),
                onValueChange = { value -> bridge.updateLook { it.copy(autoSeconds = value.toInt()) } },
                valueRange = 5f..90f,
            )
        }
        SwitchLine("单手翻页", "点任意处下一页，双击呼出菜单，下滑回上一页", look.oneHand) { value ->
            bridge.updateLook { it.copy(oneHand = value) }
        }
        SwitchLine("音量键翻页", null, look.volumeKeys) { value -> bridge.updateLook { it.copy(volumeKeys = value) } }
        Text("翻页动画", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(listOf("slide" to "滑动", "cover" to "覆盖", "none" to "无"), look.pageAnim) { value ->
            bridge.updateLook { it.copy(pageAnim = value) }
        }
    }
}

@Composable
private fun OrientationChoices(onOrientationChange: (String) -> Unit) {
    var orientation by remember { mutableStateOf("auto") }
    Section("屏幕方向") {
        ChoiceChips(
            listOf("auto" to "自动", "portrait" to "竖屏", "landscape" to "横屏"),
            orientation,
        ) { value ->
            orientation = value
            onOrientationChange(value)
        }
    }
}

@Composable
private fun SceneSettingsPage(bridge: ReaderBridge) {
    val look = bridge.look
    PreviewCard("点击场景立即生效，再点关闭；关闭后会恢复开启前的设置。")
    Section("一键场景") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SceneButton(Icons.Default.Bedtime, "夜读", Scenes.NIGHT in look.scenes, Modifier.weight(1f)) {
                bridge.toggleScene(Scenes.NIGHT, Scenes.NIGHT !in look.scenes)
            }
            SceneButton(Icons.Default.Spa, "护眼", Scenes.EYE in look.scenes, Modifier.weight(1f)) {
                bridge.toggleScene(Scenes.EYE, Scenes.EYE !in look.scenes)
            }
            SceneButton(Icons.Default.Contrast, "墨水屏", Scenes.EINK in look.scenes, Modifier.weight(1f)) {
                bridge.toggleScene(Scenes.EINK, Scenes.EINK !in look.scenes)
            }
            SceneButton(Icons.Default.FormatSize, "大字", Scenes.BIG in look.scenes, Modifier.weight(1f)) {
                bridge.toggleScene(Scenes.BIG, Scenes.BIG !in look.scenes)
            }
            SceneButton(Icons.Default.Fullscreen, "沉浸", Scenes.IMMERSIVE in look.scenes, Modifier.weight(1f)) {
                bridge.toggleScene(Scenes.IMMERSIVE, Scenes.IMMERSIVE !in look.scenes)
            }
        }
        Hint("夜读、护眼和墨水屏只改变阅读外观；关闭后立即恢复原设置。")
    }

    if (Scenes.NIGHT in look.scenes) {
        Section("夜读") {
            SwitchLine(
                "定时自动开关",
                "%02d:%02d – %02d:%02d".format(look.nightFrom / 60, look.nightFrom % 60, look.nightTo / 60, look.nightTo % 60),
                look.nightAuto,
            ) { value -> bridge.updateLook { it.copy(nightAuto = value) } }
            if (look.nightAuto) {
                ChoiceChips(
                    listOf(
                        (22 * 60 to 7 * 60) to "22:00–07:00",
                        (21 * 60 to 6 * 60) to "21:00–06:00",
                        (23 * 60 to 7 * 60) to "23:00–07:00",
                    ),
                    look.nightFrom to look.nightTo,
                ) { (from, to) -> bridge.updateLook { it.copy(nightFrom = from, nightTo = to) } }
            }
        }
    } else if (look.nightAuto) {
        Section("夜读定时") {
            SwitchLine(
                "到点自动打开夜读",
                "%02d:%02d 开启".format(look.nightFrom / 60, look.nightFrom % 60),
                true,
            ) { value -> bridge.updateLook { it.copy(nightAuto = value) } }
        }
    }

    if (Scenes.EYE in look.scenes) {
        Section("护眼") {
            ChoiceChips(listOf(20 to "20 分钟", 30 to "30 分钟", 45 to "45 分钟"), look.eyeMinutes) { value ->
                bridge.updateLook { it.copy(eyeMinutes = value) }
            }
        }
    }

    if (Scenes.BIG in look.scenes) {
        Section("大字") {
            ChoiceChips(listOf(1 to "大 · 24", 2 to "特大 · 30"), look.bigLevel) { value ->
                bridge.updateLook { it.copy(bigLevel = value) }
                bridge.toggleScene(Scenes.BIG, false)
                bridge.toggleScene(Scenes.BIG, true)
            }
            Hint("同时加大行距、字距并切换黑体；关闭后恢复之前字号。")
        }
    }

    if (com.booknext.app.BuildConfig.DEBUG && bridge.kind != "pdf") {
        BilingualProbeSection()
    }
}

@Composable
private fun PdfColorPage(bridge: ReaderBridge) {
    val look = bridge.look
    Section("配色") {
        SwitchLine(
            "夜间柔和反色",
            "黑底浅字，图片也会反色",
            bridge.bookLook.pdfInvert ?: look.isNight(bridge.systemDark),
        ) { value -> bridge.updateBook { it.copy(pdfInvert = value) } }
        Text("调暗 ${(look.dim * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
        Slider(value = look.dim, onValueChange = { value -> bridge.updateLook { it.copy(dim = value) } }, valueRange = 0f..0.6f)
    }
}

@Composable
private fun PdfLayoutPage(bridge: ReaderBridge) {
    val bookLook = bridge.bookLook
    Section("视图") {
        ChoiceChips(listOf(false to "连续滚动", true to "逐页翻页"), bookLook.pdfPaged) { value ->
            bridge.updateBook { it.copy(pdfPaged = value) }
        }
        ChoiceChips(listOf("width" to "适合宽度", "height" to "适合高度"), bookLook.pdfFit) { value ->
            bridge.updateBook { it.copy(pdfFit = value, pdfZoom = 1f) }
        }
        bridge.pdfSwitch?.takeIf { !it.enabled }?.let {
            Hint(it.reason ?: "")
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChoiceChips(
    options: List<Pair<T, String>>,
    selected: T?,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) ->
            val active = value == selected
            Surface(
                shape = RoundedCornerShape(11.dp),
                color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                contentColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .selectable(
                        selected = active,
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { onSelect(value) },
                    ),
            ) {
                Box(Modifier.padding(horizontal = 13.dp).heightIn(min = 40.dp), contentAlignment = Alignment.Center) {
                    Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun SwitchLine(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun PreviewCard(text: String) {
    Surface(
        shape = RoundedCornerShape(15.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 15.dp, vertical = 13.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun ExpandRow(title: String, expanded: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(if (expanded) "收起" else "展开", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun SceneButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(13.dp),
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.heightIn(min = 76.dp).selectedSemantics(active).clickable(onClick = onClick),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 3.dp, vertical = 8.dp),
        ) {
            Icon(icon, null, Modifier.size(21.dp))
            Spacer(Modifier.height(5.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            Text(if (active) "已开" else "关", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun Modifier.selectedSemantics(selected: Boolean): Modifier =
    semantics { this.selected = selected }

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 7.dp),
    )
}

private fun mixColor(a: Int, b: Int, t: Float): Int {
    fun channel(value: Int, shift: Int) =
        (((value shr shift) and 0xFF) * (1 - t) + ((b shr shift) and 0xFF) * t).toInt().coerceIn(0, 255)
    return (0xFF shl 24) or (channel(a, 16) shl 16) or (channel(a, 8) shl 8) or channel(a, 0)
}

@Composable
private fun BilingualProbeSection() {
    val state by BilingualProbe.state.collectAsState()
    Section("双语小样（开发中）") {
        Hint("只在测试版出现：用不联网的假译文比较两种显示方式，只对 EPUB / TXT 生效。")
        ChoiceChips(BilingualProbe.Mode.entries.map { it to it.label }, state.mode) { mode ->
            BilingualProbe.state.value = BilingualProbe.state.value.copy(mode = mode)
        }
        SwitchLine(
            "仅译文",
            "隐藏原文、只显示译文",
            state.onlyTranslation,
            enabled = state.mode != BilingualProbe.Mode.OFF,
        ) { enabled ->
            BilingualProbe.state.value = BilingualProbe.state.value.copy(onlyTranslation = enabled)
        }
    }
}
