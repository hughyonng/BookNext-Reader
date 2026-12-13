package com.booknext.app.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.booknext.app.voice.MeloTtsState
import com.booknext.app.voice.OfflineAsrModel
import com.booknext.app.voice.OfflineTtsVoices
import com.booknext.app.voice.SenseVoiceModelState
import com.booknext.app.voice.VoiceModelDownloadState
import com.booknext.app.voice.VoiceModelId
import com.booknext.app.voice.OfflineTtsModel
import com.booknext.app.voice.displayName
import com.booknext.app.ui.common.TtsVoicePickerDialog

@Composable
fun NeuralVoiceSection(
    state: MeloTtsState,
    useNeural: Boolean,
    selectedTtsModel: OfflineTtsModel,
    selectedAsrModel: OfflineAsrModel,
    ttsSpeakers: Map<OfflineTtsModel, Int>,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onUseNeural: (Boolean) -> Unit,
    onSelectTtsModel: (OfflineTtsModel) -> Unit,
    onSelectTtsSpeaker: (OfflineTtsModel, Int) -> Unit,
    onPreviewTtsVoice: (OfflineTtsModel, Int) -> Unit,
    onSelectAsrModel: (OfflineAsrModel) -> Unit,
    senseVoiceState: SenseVoiceModelState,
    onDownloadSenseVoice: () -> Unit,
    onDeleteSenseVoice: () -> Unit,
    voiceModelStates: Map<VoiceModelId, VoiceModelDownloadState>,
    onDownloadVoiceModel: (VoiceModelId) -> Unit,
    onDeleteVoiceModel: (VoiceModelId) -> Unit,
    onImportKokoroArchive: (Uri) -> Unit,
) {
    var showMore by rememberSaveable { mutableStateOf(false) }
    var tonePickerModel by remember { mutableStateOf<OfflineTtsModel?>(null) }
    var showAsrPicker by remember { mutableStateOf(false) }
    val kokoroArchivePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onImportKokoroArchive(uri)
    }

    Text("语音模型（离线 AI）", style = MaterialTheme.typography.titleSmall)
    Text(
        "模型在本机运行，语音和文字不会上传。首次使用前需要下载。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Text(
        "朗读语音",
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(top = 6.dp),
    )
    VoiceCard(
        title = "MeloTTS",
        size = "61 MB",
        note = "中英数字混读，单女声；长篇连续朗读可能停顿。",
        recommended = true,
        state = state.toCardState(),
        onDownload = onDownload,
        onDelete = onDelete,
        selected = useNeural && selectedTtsModel == OfflineTtsModel.MELO,
        onSelectedChange = {
            if (it) onSelectTtsModel(OfflineTtsModel.MELO) else onUseNeural(false)
        },
        toneLabel = "音色：默认女声",
    )
    VoiceCard(
        title = "AISHELL-3",
        size = "42 MB",
        note = "轻量纯中文，174 个声线，适合低存储设备。",
        experimental = true,
        state = voiceModelStates.cardState(VoiceModelId.AISHELL3_TTS),
        onDownload = { onDownloadVoiceModel(VoiceModelId.AISHELL3_TTS) },
        onDelete = { onDeleteVoiceModel(VoiceModelId.AISHELL3_TTS) },
        selected = useNeural && selectedTtsModel == OfflineTtsModel.AISHELL3,
        onSelectedChange = {
            if (it) onSelectTtsModel(OfflineTtsModel.AISHELL3) else onUseNeural(false)
        },
        toneLabel = "音色：${OfflineTtsVoices.label(
            OfflineTtsModel.AISHELL3,
            ttsSpeakers[OfflineTtsModel.AISHELL3]
                ?: OfflineTtsVoices.defaults.getValue(OfflineTtsModel.AISHELL3),
        )}",
        onToneClick = { tonePickerModel = OfflineTtsModel.AISHELL3 },
    )
    VoiceCard(
        title = "Kokoro v1.1",
        size = "147 MB",
        note = "中英双语，多音色，高质量与叙事感更好。",
        experimental = true,
        state = voiceModelStates.cardState(VoiceModelId.KOKORO_TTS),
        onDownload = { onDownloadVoiceModel(VoiceModelId.KOKORO_TTS) },
        onDelete = { onDeleteVoiceModel(VoiceModelId.KOKORO_TTS) },
        selected = useNeural && selectedTtsModel == OfflineTtsModel.KOKORO,
        onSelectedChange = {
            if (it) onSelectTtsModel(OfflineTtsModel.KOKORO) else onUseNeural(false)
        },
        toneLabel = "音色：${OfflineTtsVoices.label(
            OfflineTtsModel.KOKORO,
            ttsSpeakers[OfflineTtsModel.KOKORO]
                ?: OfflineTtsVoices.defaults.getValue(OfflineTtsModel.KOKORO),
        )}",
        onToneClick = { tonePickerModel = OfflineTtsModel.KOKORO },
    )
    VoiceCard(
        title = "Qwen3-TTS 0.6B Q8",
        size = "1.26 GB",
        note = "9 个高质量音色，中英等多语言；适合段落朗读，长篇连续听书仍较慢。",
        experimental = true,
        state = voiceModelStates.cardState(VoiceModelId.QWEN3_TTS_06B_Q8),
        onDownload = { onDownloadVoiceModel(VoiceModelId.QWEN3_TTS_06B_Q8) },
        onDelete = { onDeleteVoiceModel(VoiceModelId.QWEN3_TTS_06B_Q8) },
        selected = useNeural && selectedTtsModel == OfflineTtsModel.QWEN3_06B_Q8,
        onSelectedChange = {
            if (it) onSelectTtsModel(OfflineTtsModel.QWEN3_06B_Q8) else onUseNeural(false)
        },
        toneLabel = "音色：${OfflineTtsVoices.label(
            OfflineTtsModel.QWEN3_06B_Q8,
            ttsSpeakers[OfflineTtsModel.QWEN3_06B_Q8]
                ?: OfflineTtsVoices.defaults.getValue(OfflineTtsModel.QWEN3_06B_Q8),
        )}",
        onToneClick = { tonePickerModel = OfflineTtsModel.QWEN3_06B_Q8 },
    )
    VoiceCard(
        title = "Qwen3-TTS 1.7B Q4",
        size = "1.47 GB",
        note = "质量优先档，适合短段试听；速度、发热和内存占用较高。",
        experimental = true,
        state = voiceModelStates.cardState(VoiceModelId.QWEN3_TTS_17B_Q4),
        onDownload = { onDownloadVoiceModel(VoiceModelId.QWEN3_TTS_17B_Q4) },
        onDelete = { onDeleteVoiceModel(VoiceModelId.QWEN3_TTS_17B_Q4) },
        selected = useNeural && selectedTtsModel == OfflineTtsModel.QWEN3_17B_Q4,
        onSelectedChange = {
            if (it) onSelectTtsModel(OfflineTtsModel.QWEN3_17B_Q4) else onUseNeural(false)
        },
        toneLabel = "音色：${OfflineTtsVoices.label(
            OfflineTtsModel.QWEN3_17B_Q4,
            ttsSpeakers[OfflineTtsModel.QWEN3_17B_Q4]
                ?: OfflineTtsVoices.defaults.getValue(OfflineTtsModel.QWEN3_17B_Q4),
        )}",
        onToneClick = { tonePickerModel = OfflineTtsModel.QWEN3_17B_Q4 },
    )

    Text(
        "语音识别",
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(top = 6.dp),
    )
    AsrSelectionCard(
        selected = selectedAsrModel,
        state = selectedAsrModel.cardState(
            senseVoiceState,
            voiceModelStates,
        ),
        onChoose = { showAsrPicker = true },
        onDownload = when (selectedAsrModel) {
            OfflineAsrModel.SENSEVOICE -> onDownloadSenseVoice
            OfflineAsrModel.ZIPFORMER -> {
                { onDownloadVoiceModel(VoiceModelId.STREAMING_ZIPFORMER_ASR) }
            }
            OfflineAsrModel.FIRERED -> {
                { onDownloadVoiceModel(VoiceModelId.FIRERED_ASR) }
            }
        },
        onDelete = when (selectedAsrModel) {
            OfflineAsrModel.SENSEVOICE -> onDeleteSenseVoice
            OfflineAsrModel.ZIPFORMER -> {
                { onDeleteVoiceModel(VoiceModelId.STREAMING_ZIPFORMER_ASR) }
            }
            OfflineAsrModel.FIRERED -> {
                { onDeleteVoiceModel(VoiceModelId.FIRERED_ASR) }
            }
        },
    )

    Surface(
        onClick = { showMore = !showMore },
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("模型说明与本地安装", style = MaterialTheme.typography.titleSmall)
                Text(
                    "许可证、来源和 Kokoro 压缩包导入",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(if (showMore) "收起" else "展开")
        }
    }
    if (showMore) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    "MeloTTS：MIT · AISHELL-3：Apache-2.0 · Kokoro：Apache-2.0",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "SenseVoice：FunASR Model License 1.1 · Streaming Zipformer：Apache-2.0",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "FireRedASR2：Apache-2.0",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Kokoro 网络下载不方便时，可先下载官方 .tar.bz2 压缩包，再从这里导入。其他模型只需在卡片上直接下载。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = {
                        kokoroArchivePicker.launch(
                            arrayOf("application/x-bzip2", "application/octet-stream"),
                        )
                    },
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text("导入 Kokoro 压缩包")
                }
            }
        }
    }
    tonePickerModel?.let { model ->
        TtsVoicePickerDialog(
            model = model,
            selectedSpeakerId = ttsSpeakers[model]
                ?: OfflineTtsVoices.defaults.getValue(model),
            onSelect = { onSelectTtsSpeaker(model, it) },
            onPreview = { onPreviewTtsVoice(model, it) },
            onDismiss = { tonePickerModel = null },
        )
    }
    if (showAsrPicker) {
        AsrModelPickerDialog(
            selected = selectedAsrModel,
            senseVoiceState = senseVoiceState,
            voiceModelStates = voiceModelStates,
            onSelect = {
                onSelectAsrModel(it)
                showAsrPicker = false
            },
            onDownload = { model ->
                when (model) {
                    OfflineAsrModel.SENSEVOICE -> onDownloadSenseVoice()
                    OfflineAsrModel.ZIPFORMER ->
                        onDownloadVoiceModel(VoiceModelId.STREAMING_ZIPFORMER_ASR)
                    OfflineAsrModel.FIRERED ->
                        onDownloadVoiceModel(VoiceModelId.FIRERED_ASR)
                }
            },
            onDismiss = { showAsrPicker = false },
        )
    }
}

@Composable
private fun AsrSelectionCard(
    selected: OfflineAsrModel,
    state: CardState,
    onChoose: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    OutlinedCard(
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    selected.displayName(),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                VoiceTag(
                    if (state is CardState.Ready) "当前使用" else "当前选择",
                    MaterialTheme.colorScheme.primaryContainer,
                    MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                selected.note(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (selected == OfflineAsrModel.FIRERED) {
                TextButton(
                    onClick = {
                        uriHandler.openUri(
                            "https://huggingface.co/csukuangfj2/" +
                                "sherpa-onnx-fire-red-asr2-zh_en-int8-2026-02-26",
                        )
                    },
                ) {
                    Text("查看模型与下载来源")
                }
            }
            when (state) {
                CardState.NotDownloaded -> {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onChoose) { Text("切换模型") }
                        OutlinedButton(onClick = onDownload) { Text("下载") }
                    }
                }
                is CardState.Downloading -> {
                    VoiceProgress(state.done, state.total)
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("正在下载 ${fractionPercent(state.done, state.total)}%")
                        TextButton(onClick = onChoose) { Text("切换模型") }
                    }
                }
                CardState.Ready -> {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onChoose) { Text("切换模型") }
                        TextButton(onClick = onDelete) { Text("删除") }
                    }
                }
                is CardState.Failed -> {
                    Text(
                        friendlyFailure(state.message),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        TextButton(onClick = onChoose) { Text("切换模型") }
                        OutlinedButton(onClick = onDownload) { Text("重试") }
                    }
                }
            }
        }
    }
}

@Composable
private fun AsrModelPickerDialog(
    selected: OfflineAsrModel,
    senseVoiceState: SenseVoiceModelState,
    voiceModelStates: Map<VoiceModelId, VoiceModelDownloadState>,
    onSelect: (OfflineAsrModel) -> Unit,
    onDownload: (OfflineAsrModel) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择语音识别模型") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OfflineAsrModel.entries.forEach { model ->
                    val state = model.cardState(senseVoiceState, voiceModelStates)
                    Surface(
                        onClick = { onSelect(model) },
                        color = if (model == selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(model.displayName(), style = MaterialTheme.typography.titleSmall)
                            Text(
                                model.note(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    when (state) {
                                        CardState.NotDownloaded -> "未下载"
                                        is CardState.Downloading ->
                                            "下载 ${fractionPercent(state.done, state.total)}%"
                                        CardState.Ready -> "已下载"
                                        is CardState.Failed -> "下载失败"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (state is CardState.NotDownloaded || state is CardState.Failed) {
                                    TextButton(onClick = { onDownload(model) }) { Text("下载") }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

private sealed interface CardState {
    data object NotDownloaded : CardState
    data class Downloading(val done: Long, val total: Long) : CardState
    data object Ready : CardState
    data class Failed(val message: String) : CardState
}

@Composable
private fun VoiceCard(
    title: String,
    size: String,
    note: String,
    state: CardState,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    recommended: Boolean = false,
    experimental: Boolean = false,
    selected: Boolean? = null,
    onSelectedChange: (Boolean) -> Unit = {},
    readyLabel: String = "已下载",
    toneLabel: String? = null,
    onToneClick: (() -> Unit)? = null,
) {
    val active = state is CardState.Ready && selected == true
    OutlinedCard(
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            if (active) 1.5.dp else 1.dp,
            if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "$title · $size",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                if (recommended) {
                    VoiceTag(
                        "推荐",
                        MaterialTheme.colorScheme.surfaceContainerHigh,
                        MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(6.dp))
                } else if (experimental) {
                    VoiceTag(
                        "实验",
                        MaterialTheme.colorScheme.surfaceContainerHigh,
                        MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(6.dp))
                }
                if (state is CardState.Ready) {
                    VoiceTag(
                        "已下载",
                        MaterialTheme.colorScheme.primaryContainer,
                        MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(
                note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
            if (toneLabel != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        toneLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (onToneClick != null) {
                        TextButton(onClick = onToneClick) { Text("选择音色") }
                    }
                }
            }
            when (state) {
                CardState.NotDownloaded -> {
                    OutlinedButton(
                        onClick = onDownload,
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Text("下载")
                    }
                }
                is CardState.Downloading -> {
                    VoiceProgress(state.done, state.total)
                    Text(
                        "正在下载 ${fractionPercent(state.done, state.total)}%",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                CardState.Ready -> {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selected != null) {
                            Text(
                                if (selected) "正在使用" else "使用这个模型",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.weight(1f),
                            )
                            Switch(checked = selected, onCheckedChange = onSelectedChange)
                        } else {
                            Text(
                                readyLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        TextButton(onClick = onDelete) { Text("删除") }
                    }
                }
                is CardState.Failed -> {
                    Text(
                        friendlyFailure(state.message),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedButton(
                        onClick = onDownload,
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Text("重试")
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceTag(text: String, container: Color, content: Color) {
    Surface(shape = RoundedCornerShape(999.dp), color = container, contentColor = content) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun VoiceProgress(done: Long, total: Long) {
    Box(
        Modifier.fillMaxWidth().height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        Box(
            Modifier.fillMaxHeight()
                .fillMaxWidth(if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f))
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

private fun fractionPercent(done: Long, total: Long): Int =
    if (total <= 0) 0 else ((done.toDouble() / total) * 100).toInt().coerceIn(0, 100)

private fun friendlyFailure(message: String): String = when {
    "校验" in message -> "文件校验失败，请重试"
    "存储" in message || "空间" in message -> "存储空间不足"
    else -> "下载失败，请检查网络后重试"
}

private fun MeloTtsState.toCardState(): CardState = when (this) {
    MeloTtsState.NotDownloaded -> CardState.NotDownloaded
    is MeloTtsState.Downloading -> CardState.Downloading(downloaded, total)
    MeloTtsState.Ready -> CardState.Ready
    is MeloTtsState.Failed -> CardState.Failed(message)
}

private fun SenseVoiceModelState.toCardState(): CardState = when (this) {
    SenseVoiceModelState.NotDownloaded -> CardState.NotDownloaded
    is SenseVoiceModelState.Downloading -> CardState.Downloading(downloaded, total)
    SenseVoiceModelState.Ready -> CardState.Ready
    is SenseVoiceModelState.Failed -> CardState.Failed(message)
}

private fun Map<VoiceModelId, VoiceModelDownloadState>.cardState(id: VoiceModelId): CardState =
    when (val state = this[id] ?: VoiceModelDownloadState.NotDownloaded) {
        VoiceModelDownloadState.NotDownloaded -> CardState.NotDownloaded
        is VoiceModelDownloadState.Downloading ->
            CardState.Downloading(state.downloaded, state.total)
        VoiceModelDownloadState.Ready -> CardState.Ready
        is VoiceModelDownloadState.Failed -> CardState.Failed(state.message)
    }

private fun OfflineAsrModel.cardState(
    senseVoiceState: SenseVoiceModelState,
    voiceModelStates: Map<VoiceModelId, VoiceModelDownloadState>,
): CardState = when (this) {
    OfflineAsrModel.SENSEVOICE -> senseVoiceState.toCardState()
    OfflineAsrModel.ZIPFORMER ->
        voiceModelStates.cardState(VoiceModelId.STREAMING_ZIPFORMER_ASR)
    OfflineAsrModel.FIRERED ->
        voiceModelStates.cardState(VoiceModelId.FIRERED_ASR)
}

private fun OfflineAsrModel.displayName(): String = when (this) {
    OfflineAsrModel.SENSEVOICE -> "SenseVoice-Small"
    OfflineAsrModel.ZIPFORMER -> "Streaming Zipformer"
    OfflineAsrModel.FIRERED -> "FireRedASR2 · 高精度中文旗舰"
}

private fun OfflineAsrModel.note(): String = when (this) {
    OfflineAsrModel.SENSEVOICE -> "240 MB · 中英日韩粤，抗噪并自动添加标点。"
    OfflineAsrModel.ZIPFORMER -> "198 MB · 实时中间结果，响应轻快。"
    OfflineAsrModel.FIRERED ->
        "1.24 GB · 高精度中文旗舰，支持方言和中英混读；加载慢，建议高配设备选装。"
}
