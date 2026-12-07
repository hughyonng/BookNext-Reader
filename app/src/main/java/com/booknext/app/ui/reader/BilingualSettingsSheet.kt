package com.booknext.app.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.booknext.app.offline.TrEngine
import com.booknext.app.ui.reader.epub.BilingualChoice
import com.booknext.app.ui.reader.epub.BilingualMode
import com.booknext.app.ui.reader.epub.BilingualPrefetch
import com.booknext.app.ui.reader.epub.BilingualUnitMode

private enum class BilingualSettingsTab(val label: String) {
    MODE("阅读模式"),
    STYLE("译文排版"),
    MODEL("AI 模型"),
    SETTINGS("译文管理"),
}

/**
 * 双语设置的入口和四页签面板。
 *
 * 原来的下拉菜单把显示方式、外观、模型和操作全部纵向堆在一个列表里。这里保持所有回调
 * 和状态来源不变，只把入口换成阅读页底栏的「双语」按钮，把设置整理成四个等宽页签。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BilingualControl(
    mode: BilingualMode,
    engine: TrEngine,
    engineLabel: String,
    status: String?,
    onlineProviders: List<BilingualChoice>,
    onlineProviderId: String,
    offlineModels: List<BilingualChoice>,
    offlineModelId: String,
    localModels: List<BilingualChoice>,
    localModelId: String,
    generalServices: List<BilingualChoice>,
    generalServiceKey: String,
    prefetch: BilingualPrefetch,
    cacheCount: Int,
    unusableCount: Int,
    fontScale: Float,
    opacity: Float,
    fontFamily: String,
    lineHeight: Float,
    color: String,
    accent: Color,
    unitMode: BilingualUnitMode,
    onUnitMode: (BilingualUnitMode) -> Unit,
    onMode: (BilingualMode) -> Unit,
    onOnlineProvider: (String) -> Boolean,
    onOfflineModel: (String) -> Boolean,
    onLocalModel: (String) -> Boolean,
    onGeneralService: (String) -> Boolean,
    onPrefetch: (BilingualPrefetch) -> Unit,
    onClearUnusable: () -> Unit,
    onTranslateCurrentPage: () -> Unit,
    onTranslateNextPage: () -> Unit,
    onFontScale: (Float) -> Unit,
    onOpacity: (Float) -> Unit,
    onFontFamily: (String) -> Unit,
    onLineHeight: (Float) -> Unit,
    onColor: (String) -> Unit,
    onClearChapterCache: () -> Unit,
    onExportCurrent: () -> Unit,
    onExportAll: () -> Unit,
    bottomBar: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf(BilingualSettingsTab.MODE) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmClearChapter by remember { mutableStateOf(false) }

    if (bottomBar) {
        BilingualBarButton(
            tint = if (mode == BilingualMode.ORIGINAL) LocalContentColor.current else accent,
            onClick = { open = true },
        )
    } else {
        TextButton(
            onClick = { open = true },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            modifier = Modifier.height(40.dp),
        ) {
            Icon(
                Icons.Default.Translate,
                "双语显示方式和引擎",
                Modifier.size(17.dp),
                tint = if (mode == BilingualMode.ORIGINAL) LocalContentColor.current else accent,
            )
            Spacer(Modifier.width(3.dp))
            Text(mode.label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }

    if (open) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { open = false },
            sheetState = sheetState,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.9f)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("双语阅读", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        engineLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                BilingualTabRow(selectedTab) { selectedTab = it }
                status?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }

                key(selectedTab) {
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(top = 14.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        when (selectedTab) {
                            BilingualSettingsTab.MODE -> ModePanel(
                                mode = mode,
                                unitMode = unitMode,
                                prefetch = prefetch,
                                accent = accent,
                                onMode = {
                                    onMode(it)
                                    open = false
                                },
                                onUnitMode = {
                                    onUnitMode(it)
                                    open = false
                                },
                                onPrefetch = {
                                    onPrefetch(it)
                                    open = false
                                },
                                onTranslateCurrentPage = {
                                    onTranslateCurrentPage()
                                    open = false
                                },
                                onTranslateNextPage = {
                                    onTranslateNextPage()
                                    open = false
                                },
                            )

                            BilingualSettingsTab.STYLE -> StylePanel(
                                fontScale = fontScale,
                                opacity = opacity,
                                fontFamily = fontFamily,
                                lineHeight = lineHeight,
                                color = color,
                                accent = accent,
                                onFontScale = onFontScale,
                                onOpacity = onOpacity,
                                onFontFamily = onFontFamily,
                                onLineHeight = onLineHeight,
                                onColor = onColor,
                            )

                            BilingualSettingsTab.MODEL -> ModelPanel(
                                engine = engine,
                                engineLabel = engineLabel,
                                onlineProviders = onlineProviders,
                                onlineProviderId = onlineProviderId,
                                offlineModels = offlineModels,
                                offlineModelId = offlineModelId,
                                localModels = localModels,
                                localModelId = localModelId,
                                generalServices = generalServices,
                                generalServiceKey = generalServiceKey,
                                onOnlineProvider = onOnlineProvider,
                                onOfflineModel = onOfflineModel,
                                onLocalModel = onLocalModel,
                                onGeneralService = onGeneralService,
                            )

                            BilingualSettingsTab.SETTINGS -> SettingsPanel(
                                cacheCount = cacheCount,
                                unusableCount = unusableCount,
                                onClearChapterCache = { confirmClearChapter = true },
                                onExportCurrent = {
                                    onExportCurrent()
                                    open = false
                                },
                                onExportAll = {
                                    onExportAll()
                                    open = false
                                },
                                onClearUnusable = { confirmClear = true },
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清理失败或过期译文") },
            text = { Text("会删除本书 $unusableCount 条失败或旧版本译文，已完成的可用译文不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onClearUnusable()
                }) { Text("清理") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
        )
    }
    if (confirmClearChapter) {
        AlertDialog(
            onDismissRequest = { confirmClearChapter = false },
            title = { Text("清理本章缓存") },
            text = { Text("只会删除当前这一章已缓存的译文，书中其他章节和其他书不受影响。清理后重新打开这一章会按当前设置的模型重新翻译。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearChapter = false
                    onClearChapterCache()
                }) { Text("清理本章") }
            },
            dismissButton = { TextButton(onClick = { confirmClearChapter = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun BilingualTabRow(selected: BilingualSettingsTab, onSelect: (BilingualSettingsTab) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            BilingualSettingsTab.entries.forEach { tab ->
                val active = tab == selected
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .selectable(
                            selected = active,
                            role = Role.Tab,
                            onClick = { onSelect(tab) },
                        )
                        .padding(top = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        tab.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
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
private fun ColumnScope.ModePanel(
    mode: BilingualMode,
    unitMode: BilingualUnitMode,
    prefetch: BilingualPrefetch,
    accent: Color,
    onMode: (BilingualMode) -> Unit,
    onUnitMode: (BilingualUnitMode) -> Unit,
    onPrefetch: (BilingualPrefetch) -> Unit,
    onTranslateCurrentPage: () -> Unit,
    onTranslateNextPage: () -> Unit,
) {
    PanelSection("显示方式") {
        OptionGrid {
            BilingualMode.entries.forEach { item ->
                ChoiceCard(
                    selected = item == mode,
                    title = item.label,
                    accent = accent,
                    onClick = { onMode(item) },
                )
            }
        }
        Hint("仅译文会隐藏原文；搜索、划线和朗读仍然只针对原文。")
    }
    PanelDivider()
    PanelSection("翻译单元") {
        OptionGrid {
            BilingualUnitMode.entries.forEach { item ->
                ChoiceCard(
                    selected = item == unitMode,
                    title = item.label,
                    accent = accent,
                    onClick = { onUnitMode(item) },
                )
            }
        }
        Hint("按段更连贯；按句更细，适合逐句精读。")
    }
    PanelDivider()
    PanelSection("自动翻译下一页") {
        ChipGrid {
            BilingualPrefetch.entries.forEach { item ->
                SelectChip(
                    selected = item == prefetch,
                    label = item.label,
                    accent = MaterialTheme.colorScheme.primary,
                ) { onPrefetch(item) }
            }
        }
        Hint("提前翻译下一页，翻页时更快显示；不会改变当前译文。")
    }
    PanelDivider()
    PanelSection("手动翻译") {
        ActionRow(
            icon = Icons.Default.Book,
            title = "翻译本页",
            subtitle = "当前页优先，自动接着翻译下一页",
            onClick = onTranslateCurrentPage,
        )
        ActionRow(
            icon = Icons.Default.SkipNext,
            title = "翻译下一页",
            onClick = onTranslateNextPage,
        )
    }
}

@Composable
private fun ColumnScope.StylePanel(
    fontScale: Float,
    opacity: Float,
    fontFamily: String,
    lineHeight: Float,
    color: String,
    accent: Color,
    onFontScale: (Float) -> Unit,
    onOpacity: (Float) -> Unit,
    onFontFamily: (String) -> Unit,
    onLineHeight: (Float) -> Unit,
    onColor: (String) -> Unit,
) {
    var scaleDraft by remember(fontScale) { mutableStateOf(fontScale) }
    var opacityDraft by remember(opacity) { mutableStateOf(opacity) }
    var lineDraft by remember(lineHeight) { mutableStateOf(lineHeight) }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text("预览", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(7.dp))
            Text(
                "Let the world be still, and keep one heart clear.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                "让世间安静下来，守住一颗清明的心。",
                style = MaterialTheme.typography.bodySmall,
                color = if (color == "auto") MaterialTheme.colorScheme.onSurface else colorFor(color),
            )
        }
    }

    PanelSection("字号与间距") {
        ValueSlider(
            title = "字号相对原文",
            valueLabel = "${(scaleDraft * 100).toInt()}%",
            value = scaleDraft,
            valueRange = 0.80f..1.05f,
            steps = 4,
            accent = accent,
            onChange = { scaleDraft = it },
            onFinished = { onFontScale(scaleDraft) },
        )
        ValueSlider(
            title = "深浅",
            valueLabel = "${(opacityDraft * 100).toInt()}%",
            value = opacityDraft,
            valueRange = 0.60f..1f,
            steps = 3,
            accent = accent,
            onChange = { opacityDraft = it },
            onFinished = { onOpacity(opacityDraft) },
        )
        ValueSlider(
            title = "行距",
            valueLabel = "%.1f".format(lineDraft),
            value = lineDraft,
            valueRange = 1.4f..1.7f,
            steps = 2,
            accent = accent,
            onChange = { lineDraft = it },
            onFinished = { onLineHeight(lineDraft) },
        )
    }
    PanelDivider()
    PanelSection("译文字体") {
        ChipGrid {
            listOf("inherit" to "跟随原文", "serif" to "宋体", "sans-serif" to "黑体").forEach { (key, label) ->
                SelectChip(selected = fontFamily == key, label = label, accent = accent) { onFontFamily(key) }
            }
        }
    }
    PanelDivider()
    PanelSection("译文颜色") {
        val colors = listOf(
            "auto" to ("跟随正文" to LocalContentColor.current),
            "warm" to ("暖灰" to Color(0xFF8A8179)),
            "blue" to ("蓝灰" to Color(0xFF7890A2)),
            "sage" to ("鼠尾草" to Color(0xFF7C8C78)),
            "clay" to ("陶土" to Color(0xFFA07B6F)),
            "plum" to ("灰紫" to Color(0xFF8A7887)),
        )
        colors.chunked(3).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                row.forEach { (key, value) ->
                    val (label, swatch) = value
                    ColorChoice(
                        label = label,
                        swatch = swatch,
                        selected = color == key,
                        accent = accent,
                        modifier = Modifier.weight(1f),
                        onClick = { onColor(key) },
                    )
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun ColumnScope.ModelPanel(
    engine: TrEngine,
    engineLabel: String,
    onlineProviders: List<BilingualChoice>,
    onlineProviderId: String,
    offlineModels: List<BilingualChoice>,
    offlineModelId: String,
    localModels: List<BilingualChoice>,
    localModelId: String,
    generalServices: List<BilingualChoice>,
    generalServiceKey: String,
    onOnlineProvider: (String) -> Boolean,
    onOfflineModel: (String) -> Boolean,
    onLocalModel: (String) -> Boolean,
    onGeneralService: (String) -> Boolean,
) {
    var picker by remember { mutableStateOf<TrEngine?>(null) }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Translate, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(engine.chipLabel, style = MaterialTheme.typography.bodyMedium)
                Text(engineLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
    PanelSection("选择翻译模型") {
        TrEngine.entries.forEach { item ->
            ModelRow(
                engine = item,
                selected = item == engine,
                onClick = { picker = item },
            )
        }
        Hint("点开类别后只选服务商 / 模型名字；具体配置仍在 AI 助手设置里。")
    }

    picker?.let { category ->
        val spec = when (category) {
            TrEngine.CLOUD -> PickerSpec("在线 AI 服务", onlineProviders, onlineProviderId, "未配置", onOnlineProvider)
            TrEngine.HUNYUAN -> PickerSpec("混元翻译模型", offlineModels, offlineModelId, "未下载", onOfflineModel)
            TrEngine.LOCAL -> PickerSpec("离线 AI 模型", localModels, localModelId, "未下载", onLocalModel)
            TrEngine.GENERAL -> PickerSpec("通用翻译服务", generalServices, generalServiceKey, "不可用", onGeneralService)
        }
        ChoicePickerDialog(
            spec = spec,
            onDismiss = { picker = null },
        )
    }
}

private data class PickerSpec(
    val title: String,
    val choices: List<BilingualChoice>,
    val selectedId: String,
    val unavailableLabel: String,
    val onPick: (String) -> Boolean,
)

@Composable
private fun ChoicePickerDialog(spec: PickerSpec, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(spec.title) },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (spec.choices.isEmpty()) {
                    Text("暂时没有可选的服务", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                spec.choices.forEach { c ->
                    val selected = c.id == spec.selectedId
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                spec.onPick(c.id)
                                onDismiss()
                            }
                            .padding(horizontal = 8.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selected) {
                            Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        } else {
                            Spacer(Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(9.dp))
                        Text(c.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        if (!c.available) {
                            Text(
                                spec.unavailableLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
private fun ColumnScope.SettingsPanel(
    cacheCount: Int,
    unusableCount: Int,
    onClearChapterCache: () -> Unit,
    onExportCurrent: () -> Unit,
    onExportAll: () -> Unit,
    onClearUnusable: () -> Unit,
) {
    PanelSection("译文管理") {
        ActionRow(
            icon = Icons.Default.DeleteOutline,
            title = "清理本章缓存（已翻译）",
            subtitle = "只删除当前章节",
            destructive = true,
            onClick = onClearChapterCache,
        )
        ActionRow(
            icon = Icons.Default.FileDownload,
            title = "导出当前章节",
            onClick = onExportCurrent,
        )
        ActionRow(
            icon = Icons.Default.IosShare,
            title = "导出已翻译章节",
            onClick = onExportAll,
        )
        if (unusableCount > 0) {
            ActionRow(
                icon = Icons.Default.DeleteOutline,
                title = "清理失败或过期译文（$unusableCount）",
                destructive = true,
                onClick = onClearUnusable,
            )
        } else if (cacheCount > 0) {
            Hint("本书已缓存 $cacheCount 段译文。")
        }
    }
}

@Composable
private fun PanelSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(9.dp))
        content()
    }
}

@Composable
private fun PanelDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun OptionGrid(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
private fun RowScope.ChoiceCard(
    selected: Boolean,
    title: String,
    accent: Color,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(13.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = if (selected) accent else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .weight(1f)
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(13.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
        }
    }
}

@Composable
private fun ValueSlider(
    title: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    accent: Color,
    onChange: (Float) -> Unit,
    onFinished: () -> Unit,
) {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Text(valueLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            onValueChangeFinished = onFinished,
            valueRange = valueRange,
            steps = steps,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = accent.copy(alpha = 0.2f),
            ),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipGrid(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
private fun SelectChip(
    selected: Boolean,
    label: String,
    accent: Color,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = if (selected) accent else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(999.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    ) {
        Box(Modifier.padding(horizontal = 13.dp), contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
private fun ColorChoice(
    label: String,
    swatch: Color,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(50)).background(swatch))
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ModelRow(engine: TrEngine, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainerLow,
                RoundedCornerShape(13.dp),
            )
            .padding(horizontal = 13.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected) {
            Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        } else {
            Spacer(Modifier.size(18.dp))
        }
        Spacer(Modifier.width(9.dp))
        Text(
            engine.chipLabel,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            when (engine) {
                TrEngine.CLOUD -> "在线"
                TrEngine.HUNYUAN -> "离线"
                TrEngine.LOCAL -> "本机"
                TrEngine.GENERAL -> "免配置"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(13.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(Modifier.padding(horizontal = 13.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(20.dp))
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium)
                subtitle?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

