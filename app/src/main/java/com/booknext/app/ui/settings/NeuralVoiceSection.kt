package com.booknext.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.booknext.app.voice.MeloTtsState

@Composable
fun NeuralVoiceSection(
    state: MeloTtsState,
    useNeural: Boolean,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onUseNeural: (Boolean) -> Unit,
) {
    Text("朗读语音（TTS）", style = MaterialTheme.typography.titleSmall)
    Text(
        "模型不会打进安装包。下载后可在断网时朗读；未启用或未下载时继续使用手机系统朗读。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("MeloTTS 中文 / 英文", fontWeight = FontWeight.SemiBold)
            Text(
                "INT8 模型约 61 MB · MIT 许可 · 单女声 · CPU 离线运行",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "真机性能提示：中英混读生成速度约为播放耗时的 1.2 倍，长篇连续朗读可能停顿；目前建议试听或在性能更强的设备上使用。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            when (state) {
                MeloTtsState.NotDownloaded -> {
                    OutlinedButton(onClick = onDownload, modifier = Modifier.fillMaxWidth()) {
                        Text("下载语音模型")
                    }
                }
                is MeloTtsState.Downloading -> {
                    val fraction = if (state.total <= 0) 0f else {
                        state.downloaded.toFloat() / state.total
                    }
                    LinearProgressIndicator(
                        progress = { fraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "正在下载 ${(fraction * 100).toInt()}%",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                MeloTtsState.Ready -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("使用 MeloTTS 离线朗读")
                            Text(
                                "语速和音量生效；系统音调参数不适用于该模型。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = useNeural, onCheckedChange = onUseNeural)
                    }
                    TextButton(onClick = onDelete) { Text("删除语音模型") }
                }
                is MeloTtsState.Failed -> {
                    Text(
                        state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedButton(onClick = onDownload, modifier = Modifier.fillMaxWidth()) {
                        Text("重新下载")
                    }
                }
            }
        }
    }

    Text("语音输入（ASR）", style = MaterialTheme.typography.titleSmall)
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("优先请求设备端识别", fontWeight = FontWeight.SemiBold)
            Text(
                "语音按钮会请求设备端识别并允许选择其他已安装的识别应用；是否可用取决于系统和识别器。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "内置离线识别候选：sherpa-onnx + SenseVoice-Small + Silero VAD。模型下载会与朗读模型分开管理。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    Text("实验模型（暂不开放下载）", style = MaterialTheme.typography.titleSmall)
    EvaluationModelCard(
        title = "AISHELL-3 轻量中文 TTS",
        detail = "Apache-2.0 · INT8 约 42 MB · 174 个声线 · 8 kHz · 仅中文，英文会跳过",
        status = "真机 RTF 约 0.41；音质低，暂不默认开放",
    )
    EvaluationModelCard(
        title = "Kokoro v1.1 多音色 TTS",
        detail = "Apache-2.0 · 完整包约 215 MB · 103 个音色 · 中英双语",
        status = "等待 Android CPU、INT8 音质和短文本稳定性测试",
    )
    EvaluationModelCard(
        title = "SenseVoice-Small + Silero VAD",
        detail = "FunASR Model License 1.1 · INT8 · 中英日韩粤 · 需署名并保留模型名",
        status = "等待 Android 实时麦克风与两遍识别测试",
    )
    EvaluationModelCard(
        title = "Streaming Zipformer 中英",
        detail = "支持实时中间结果；热词只在 transducer + modified_beam_search 下生效",
        status = "等待许可证、模型大小和热词后处理测试",
    )
}

@Composable
private fun EvaluationModelCard(
    title: String,
    detail: String,
    status: String,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
