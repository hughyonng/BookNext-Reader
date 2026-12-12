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

/** 朗读参数（只用手机系统自带的朗读引擎，不联网） */
data class TtsState(
    val rate: Float = 1.0f,   // 语速 0.5～2.0
    val pitch: Float = 1.0f,  // 音调 0.5～2.0
    val volume: Float = 1.0f, // 音量 0～1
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
    ParamRow("语速", state.rate, 0.5f..2.0f, "%.1fx".format(state.rate)) { onChange(state.copy(rate = it)) }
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
                    "使用手机系统自带的朗读引擎，不联网。想换声音、下载更好的语音包，到系统的「文字转语音」设置里更换引擎。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onClick = onOpenTtsSettings, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.PhoneAndroid, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("打开系统朗读设置")
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Text("离线神经语音", style = MaterialTheme.typography.titleSmall)
                Text(
                    "MeloTTS 中文/英文离线语音，INT8 模型约 61 MB，MIT 许可。下载后不再依赖网络。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "当前真机生成速度约为播放耗时的 1.2 倍，长篇朗读可能停顿；系统朗读仍是默认保底。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error,
                )
                when (neuralState) {
                    MeloTtsState.NotDownloaded -> {
                        OutlinedButton(onClick = onDownloadVoice, modifier = Modifier.fillMaxWidth()) {
                            Text("下载 MeloTTS 离线语音")
                        }
                    }
                    is MeloTtsState.Downloading -> {
                        val fraction = if (neuralState.total <= 0) 0f else {
                            neuralState.downloaded.toFloat() / neuralState.total
                        }
                        LinearProgressIndicator(
                            progress = { fraction.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            "正在下载 ${(fraction * 100).toInt()}%",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    MeloTtsState.Ready -> {
                        SwitchRow("使用 MeloTTS 离线语音", useNeural, onUseNeural)
                        TextButton(onClick = onDeleteVoice) { Text("删除离线语音模型") }
                    }
                    is MeloTtsState.Failed -> {
                        Text(neuralState.message, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                        OutlinedButton(onClick = onDownloadVoice, modifier = Modifier.fillMaxWidth()) {
                            Text("重新下载")
                        }
                    }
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
}
