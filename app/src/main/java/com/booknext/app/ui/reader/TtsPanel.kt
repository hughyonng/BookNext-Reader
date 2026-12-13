package com.booknext.app.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.booknext.app.voice.MeloTtsState
import com.booknext.app.voice.OfflineTtsModel
import com.booknext.app.voice.OfflineTtsVoices
import com.booknext.app.voice.displayName
import com.booknext.app.ui.common.TtsVoicePickerDialog

/** 朗读参数（只用手机系统自带的朗读引擎，不联网） */
data class TtsState(
    val rate: Float = 1.0f,   // 语速 0.5～2.0
    val pitch: Float = 1.0f,  // 音调 0.5～2.0
    val volume: Float = 1.0f, // 音量 0～1
    val engine: OfflineTtsModel = OfflineTtsModel.MELO,
    val speakers: Map<OfflineTtsModel, Int> = OfflineTtsVoices.defaults,
    val sentencePauseMs: Int = 180,
    val previewVoice: (Int) -> Unit = {},
)

@Composable
fun TtsControlPanel(
    isTtsPlaying: Boolean,
    onStop: () -> Unit,
    onTogglePlay: () -> Unit,
    onSettings: () -> Unit = {},
    isLoading: Boolean = false,
    ttsState: TtsState = TtsState(),
    onTtsStateChange: (TtsState) -> Unit = {},
    /** 进度和预计听完时间（没开始读时为 null） */
    info: String? = null,
    /** 高亮正在读的句子；null 表示这种格式不支持，不显示开关 */
    highlight: Boolean? = null,
    onHighlight: (Boolean) -> Unit = {},
    /** 读到页尾自动翻页、读完一章接着读下一章；null 表示不显示 */
    follow: Boolean? = null,
    onFollow: (Boolean) -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.95f))
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (!info.isNullOrBlank()) {
            Text(
                info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics { contentDescription = "听书进度：$info" },
            )
        }
        TtsParamSliders(ttsState, onTtsStateChange)
        if (highlight != null) SwitchRow("高亮正在读的句子", highlight, onHighlight)
        if (follow != null) SwitchRow("跟着翻页，读完一章接着读下一章", follow, onFollow)
        if (isLoading) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("正在准备朗读…", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onStop) { Icon(Icons.Default.Stop, "停止") }
            IconButton(onClick = onTogglePlay, modifier = Modifier.size(48.dp)) {
                Icon(
                    if (isTtsPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    if (isTtsPlaying) "暂停" else "播放",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp),
                )
            }
            IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "设置") }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** 语速、音调、音量三条滑块（改了马上生效，下一句开始用新的值） */
@Composable
private fun TtsParamSliders(state: TtsState, onChange: (TtsState) -> Unit) {
    ParamRow("语速", state.rate, 0.4f..2.0f, "%.1fx".format(state.rate)) { onChange(state.copy(rate = it)) }
    ParamRow("音调", state.pitch, 0.5f..2.0f, "%.1f".format(state.pitch)) { onChange(state.copy(pitch = it)) }
    ParamRow("音量", state.volume, 0f..1f, "${(state.volume * 100).toInt()}%") { onChange(state.copy(volume = it)) }
}

@Composable
private fun ParamRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    shown: String,
    onValueChange: (Float) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(36.dp))
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = { onValueChange((it * 20).toInt() / 20f) },
            valueRange = range,
            modifier = Modifier.weight(1f),
        )
        Text(shown, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(44.dp))
    }
}

@Composable
fun TtsSettingsDialog(
    ttsState: TtsState,
    onTtsStateChange: (TtsState) -> Unit,
    onOpenTtsSettings: () -> Unit,
    neuralState: MeloTtsState,
    useNeural: Boolean,
    onUseNeural: (Boolean) -> Unit,
    onDownloadVoice: () -> Unit,
    onDeleteVoice: () -> Unit,
    onDismiss: () -> Unit,
) {
    var engineMenuOpen by remember { mutableStateOf(false) }
    var showTonePicker by remember { mutableStateOf(false) }
    val selectedModel = ttsState.engine
    val speakerId = ttsState.speakers[selectedModel]
        ?: OfflineTtsVoices.defaults.getValue(selectedModel)
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            tonalElevation = 6.dp,
            modifier = Modifier.widthIn(max = 380.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("朗读设置", style = MaterialTheme.typography.titleMedium)
                Text(
                    "默认使用手机系统朗读；启用离线模型后，会优先使用所选模型。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onClick = onOpenTtsSettings, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.PhoneAndroid, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("打开朗读设置")
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Text("离线神经语音", style = MaterialTheme.typography.titleSmall)
                Box {
                    OutlinedButton(
                        onClick = { engineMenuOpen = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (useNeural) selectedModel.displayName() else "系统语音",
                            modifier = Modifier.weight(1f),
                        )
                        Icon(Icons.Default.ArrowDropDown, contentDescription = "选择朗读模型")
                    }
                    DropdownMenu(
                        expanded = engineMenuOpen,
                        onDismissRequest = { engineMenuOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("系统语音") },
                            onClick = {
                                engineMenuOpen = false
                                onUseNeural(false)
                            },
                        )
                        OfflineTtsModel.entries.forEach { model ->
                            DropdownMenuItem(
                                text = { Text("${model.displayName()} · ${model.kind()}") },
                                onClick = {
                                    engineMenuOpen = false
                                    onTtsStateChange(ttsState.copy(engine = model))
                                    onUseNeural(true)
                                },
                            )
                        }
                    }
                }
                Text(
                    selectedModel.note(),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "音色：${OfflineTtsVoices.label(selectedModel, speakerId)}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    if (OfflineTtsVoices.options(selectedModel).size > 1) {
                        TextButton(onClick = { showTonePicker = true }) { Text("选择音色") }
                    }
                }
                SwitchRow("启用 ${selectedModel.displayName()} 离线朗读", useNeural, onUseNeural)
                ParamRow(
                    "句间停顿",
                    ttsState.sentencePauseMs / 1000f,
                    0f..1.2f,
                    "%.2f 秒".format(ttsState.sentencePauseMs / 1000f),
                ) {
                    onTtsStateChange(ttsState.copy(sentencePauseMs = (it * 1000).toInt()))
                }
                Spacer(Modifier.height(6.dp))
                TtsParamSliders(ttsState, onTtsStateChange)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { onTtsStateChange(TtsState()) }) { Text("恢复默认") }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
            }
        }
    }
    if (showTonePicker) {
        TtsVoicePickerDialog(
            model = selectedModel,
            selectedSpeakerId = speakerId,
            onSelect = {
                onTtsStateChange(
                    ttsState.copy(speakers = ttsState.speakers + (selectedModel to it)),
                )
            },
            onPreview = ttsState.previewVoice,
            onDismiss = { showTonePicker = false },
        )
    }
}

private fun OfflineTtsModel.note(): String = when (this) {
    OfflineTtsModel.MELO -> "中英数字混读；长篇连续朗读可能停顿。"
    OfflineTtsModel.AISHELL3 -> "8 kHz 轻量纯中文，英文会跳过。"
    OfflineTtsModel.KOKORO -> "24 kHz 多音色，中英双语，叙事感更好。"
    OfflineTtsModel.QWEN3_06B_Q8 -> "24 kHz 高质量多音色；适合段落朗读，长篇连续听书仍较慢。"
    OfflineTtsModel.QWEN3_17B_Q4 -> "24 kHz 质量优先档；适合短段试听，速度、发热和内存占用较高。"
}

private fun OfflineTtsModel.kind(): String = when (this) {
    OfflineTtsModel.MELO -> "单女声"
    OfflineTtsModel.AISHELL3 -> "174 个声线"
    OfflineTtsModel.KOKORO -> "多音色"
    OfflineTtsModel.QWEN3_06B_Q8 -> "0.6B 高质量"
    OfflineTtsModel.QWEN3_17B_Q4 -> "1.7B 质量优先"
}
