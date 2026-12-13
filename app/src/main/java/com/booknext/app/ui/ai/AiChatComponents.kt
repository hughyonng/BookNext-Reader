package com.booknext.app.ui.ai

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import android.speech.RecognizerIntent
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.ChatAttachment
import com.booknext.app.ai.SavedChat
import com.booknext.app.ui.common.BookNextIcons
import com.booknext.app.ui.common.AppUi
import com.booknext.app.ui.reader.MarkdownBlock
import com.booknext.app.voice.LocalVoiceInputState
import com.booknext.app.voice.OfflineAsrModel
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Composable
fun EngineMenu(
    source: AiSource,
    onlineLabel: String,
    localLabel: String,
    onSelect: (AiSource) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    Column(modifier) {
        Box {
            Surface(
                onClick = { open = true },
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Row(
                    Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(BookNextIcons.AiAssistant, null, modifier = Modifier.size(17.dp))
                    Text(
                        if (source == AiSource.LOCAL) localLabel else onlineLabel,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(Icons.Default.ExpandMore, null, modifier = Modifier.size(18.dp))
                }
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(
                    text = { Text("在线 AI · $onlineLabel") },
                    leadingIcon = { if (source == AiSource.CLOUD) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp)) },
                    onClick = { open = false; onSelect(AiSource.CLOUD) },
                )
                DropdownMenuItem(
                    text = { Text("离线 AI · $localLabel") },
                    leadingIcon = { if (source == AiSource.LOCAL) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp)) },
                    onClick = { open = false; onSelect(AiSource.LOCAL) },
                )
            }
        }
        if (source == AiSource.LOCAL && localLabel.contains("Gemma", ignoreCase = true)) {
            Text(
                "单次对话最多支持 10 张图片和 1 个音频片段（最长 30 秒）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 10.dp, top = 6.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiChatConversation(
    vm: AiChatViewModel,
    modifier: Modifier = Modifier,
    emptyTitle: String = "有什么想聊的？",
    emptyBody: String = "可以聊书，也可以让我帮你找书、打开书籍、查看阅读进度或知识库状态。书籍内容仍按防剧透与授权规则处理。",
    suggestedQuestions: List<String> = listOf(
        "我的书架里有哪些书？",
        "我最近读到哪了？",
        "知识库整理到哪了？",
    ),
    compactEmptyState: Boolean = false,
) {
    val turns by vm.turns.collectAsState()
    val pendingApproval by vm.pendingApproval.collectAsState()
    val undoTokens by vm.undoTokens.collectAsState()
    val localVoiceState by vm.localVoiceState.collectAsState()
    val localVoiceModelReady by vm.localVoiceModelReady.collectAsState()
    val selectedAsrModel by vm.selectedAsrModel.collectAsState()
    val listState = rememberLazyListState()
    var input by remember { mutableStateOf("") }
    var attachments by remember { mutableStateOf<List<ChatAttachment>>(emptyList()) }
    var readingFiles by remember { mutableStateOf(false) }
    var autoFollow by remember { mutableStateOf(true) }
    var fullscreen by remember { mutableStateOf(false) }
    val busy = turns.lastOrNull()?.loading == true
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val documentsPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            readingFiles = true
            val loaded = withContext(Dispatchers.IO) {
                buildList { uris.forEach { uri -> attachmentFromUri(ctx, uri)?.let(::add) } }
            }
            attachments = (attachments + loaded).distinctBy { it.name }.take(12)
            readingFiles = false
            if (loaded.isEmpty()) Toast.makeText(ctx, "没有读到可用的文字内容", Toast.LENGTH_SHORT).show()
        }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            readingFiles = true
            val room = (10 - attachments.count { it.mimeType.startsWith("image/") }).coerceAtLeast(0)
            val loaded = withContext(Dispatchers.IO) {
                buildList { uris.take(room).forEach { uri -> imageAttachment(ctx, uri)?.let(::add) } }
            }
            attachments = (attachments + loaded).take(12)
            readingFiles = false
            if (uris.size > room) Toast.makeText(ctx, "单次最多添加 10 张图片", Toast.LENGTH_SHORT).show()
        }
    }
    val voicePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!spoken.isNullOrBlank()) input = listOf(input, spoken).filter { it.isNotBlank() }.joinToString(" ")
    }
    val recordAudioPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            vm.startLocalVoiceInput()
        } else {
            Toast.makeText(ctx, "没有麦克风权限，无法使用离线语音输入", Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(vm) {
        vm.localVoiceResults.collect { spoken ->
            if (spoken.isNotBlank()) {
                input = listOf(input, spoken).filter { it.isNotBlank() }.joinToString(" ")
            }
        }
    }
    DisposableEffect(vm) {
        onDispose { vm.cancelLocalVoiceInput() }
    }
    val submit = {
        if (busy) {
            vm.stop()
        } else if (input.isNotBlank() || attachments.isNotEmpty()) {
            vm.send(input, attachments)
            input = ""
            attachments = emptyList()
        }
    }

    fun atBottom(): Boolean {
        val info = listState.layoutInfo
        val last = info.visibleItemsInfo.lastOrNull() ?: return false
        return last.index >= turns.lastIndex && last.offset + last.size >= info.viewportEndOffset - 24
    }
    LaunchedEffect(turns.size) {
        if (turns.isNotEmpty()) {
            autoFollow = true
            listState.scrollToItem(turns.lastIndex, scrollOffset = 100_000)
        }
    }
    LaunchedEffect(turns.lastOrNull()?.answer) {
        if (autoFollow && turns.isNotEmpty()) {
            listState.scrollToItem(turns.lastIndex, scrollOffset = 100_000)
        }
    }

    Column(modifier.fillMaxSize()) {
        if (turns.isEmpty()) {
            EmptyChat(
                title = emptyTitle,
                body = emptyBody,
                suggestions = suggestedQuestions,
                compact = compactEmptyState,
                onSuggestion = { vm.send(it) },
                modifier = Modifier.weight(1f),
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth()
                    .pointerInput(turns.lastIndex) {
                        detectVerticalDragGestures(
                            onDragStart = { autoFollow = false },
                            onDragEnd = { if (atBottom()) autoFollow = true },
                        ) { _, _ -> }
                    }
                    .pointerInput(turns.lastIndex) {
                        detectTapGestures { if (turns.isNotEmpty()) fullscreen = true }
                    },
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                itemsIndexed(turns) { turnIndex, turn ->
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Surface(
                            shape = RoundedCornerShape(18.dp, 18.dp, 5.dp, 18.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.fillMaxWidth(0.84f).align(Alignment.End),
                        ) {
                            Text(
                                turn.question,
                                modifier = Modifier.padding(horizontal = 15.dp, vertical = 12.dp),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                        when {
                            turn.loading && turn.answer.isBlank() -> Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text("正在思考…", style = MaterialTheme.typography.bodyMedium)
                            }
                            turn.answer.isNotBlank() -> {
                                MarkdownBlock(turn.answer)
                                if (!turn.loading) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(onClick = {
                                            clipboard.setText(AnnotatedString(turn.answer))
                                            Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
                                        }) { Icon(Icons.Default.ContentCopy, "复制回答", modifier = Modifier.size(18.dp)) }
                                        undoTokens[turnIndex]?.let { undo ->
                                            TextButton(onClick = { vm.undo(turnIndex) }) {
                                                Text(undo.label)
                                            }
                                        }
                                        Text(
                                            turn.engine,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                        turn.error?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }

        if (attachments.isNotEmpty()) {
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                attachments.forEach { attachment ->
                    InputChip(
                        selected = false,
                        onClick = { attachments = attachments - attachment },
                        label = { Text(attachment.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingIcon = { Icon(Icons.Default.Close, "移除附件", Modifier.size(15.dp)) },
                    )
                }
            }
        }
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        ) {
            Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 6.dp)) {
                androidx.compose.foundation.text.BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 30.dp, max = 126.dp),
                    maxLines = 6,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { submit() }),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.TopStart) {
                            if (input.isBlank()) {
                                Text(
                                    if (turns.isEmpty()) "输入消息…" else "继续追问…",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            inner()
                        }
                    },
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {
                        documentsPicker.launch(arrayOf("text/*", "application/json"))
                    }) { Icon(Icons.Default.AttachFile, "添加文档") }
                    IconButton(onClick = { imagePicker.launch("image/*") }) {
                        Icon(Icons.Default.Image, "添加图片")
                    }
                    if (readingFiles) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = {
                        if (localVoiceModelReady) {
                            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                                PackageManager.PERMISSION_GRANTED
                            ) {
                                vm.startLocalVoiceInput()
                            } else {
                                recordAudioPermission.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        } else {
                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                                putExtra(RecognizerIntent.EXTRA_PROMPT, "请说出要发送的内容")
                                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                            }
                            runCatching {
                                voicePicker.launch(Intent.createChooser(intent, "选择语音识别应用"))
                            }.onFailure {
                                Toast.makeText(
                                    ctx,
                                    "没有可用的系统语音识别，请先在 AI 设置中下载离线语音模型",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    }) { Icon(Icons.Default.Mic, "语音输入") }
                    FilledIconButton(
                        onClick = submit,
                        enabled = busy || input.isNotBlank() || attachments.isNotEmpty(),
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            if (busy) Icons.Default.Stop else Icons.Default.ArrowUpward,
                            if (busy) "停止生成" else "发送",
                        )
                    }
                }
            }
        }
    }

    val latest = turns.lastOrNull()
    if (fullscreen && latest != null) {
        FullscreenAnswerDialog(
            turn = latest,
            onClose = { fullscreen = false },
        )
    }
    pendingApproval?.let { pending ->
        AlertDialog(
            onDismissRequest = vm::cancelPending,
            title = { Text("需要确认") },
            text = { Text(pending.action.summary) },
            confirmButton = {
                TextButton(onClick = vm::confirmPending) {
                    Text("确认执行")
                }
            },
            dismissButton = {
                TextButton(onClick = vm::cancelPending) {
                    Text("取消")
                }
            },
        )
    }
    if (localVoiceState !is LocalVoiceInputState.Idle) {
        LocalVoiceInputDialog(
            state = localVoiceState,
            selectedModel = selectedAsrModel,
            onSelectModel = vm::selectLocalVoiceModel,
            onFinish = vm::finishLocalVoiceInput,
            onCancel = vm::cancelLocalVoiceInput,
            onDismissError = vm::clearLocalVoiceError,
        )
    }
}

@Composable
private fun LocalVoiceInputDialog(
    state: LocalVoiceInputState,
    selectedModel: OfflineAsrModel,
    onSelectModel: (OfflineAsrModel) -> Unit,
    onFinish: () -> Unit,
    onCancel: () -> Unit,
    onDismissError: () -> Unit,
) {
    val listening = state as? LocalVoiceInputState.Listening
    var modelMenuOpen by remember { mutableStateOf(false) }
    val title = when (state) {
        LocalVoiceInputState.Preparing -> "正在准备离线识别"
        is LocalVoiceInputState.Listening -> if (state.speechDetected) "正在听…" else "请开始说话"
        LocalVoiceInputState.Recognizing -> "正在识别…"
        is LocalVoiceInputState.Error -> "离线语音输入失败"
        LocalVoiceInputState.Idle -> ""
    }
    val body = when (state) {
        LocalVoiceInputState.Preparing -> "首次使用会加载本机模型，请稍候。"
        is LocalVoiceInputState.Listening -> buildString {
            append("已录 ")
            append("%.1f".format(state.elapsedMs / 1000.0))
            append(" 秒")
            append("；停顿约 1 秒会自动结束，也可以手动结束。录音最长 30 秒。")
        }
        LocalVoiceInputState.Recognizing -> "音频已录完，正在本机转成文字。"
        is LocalVoiceInputState.Error -> state.message
        LocalVoiceInputState.Idle -> ""
    }
    AlertDialog(
        onDismissRequest = {
            if (state is LocalVoiceInputState.Error) onDismissError() else onCancel()
        },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box {
                    Surface(
                        onClick = { modelMenuOpen = true },
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "识别模型",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    selectedModel.displayName(),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Icon(Icons.Default.ExpandMore, contentDescription = "选择识别模型")
                        }
                    }
                    DropdownMenu(
                        expanded = modelMenuOpen,
                        onDismissRequest = { modelMenuOpen = false },
                    ) {
                        OfflineAsrModel.entries.forEach { model ->
                            DropdownMenuItem(
                                text = { Text(model.menuLabel()) },
                                onClick = {
                                    onSelectModel(model)
                                    modelMenuOpen = false
                                },
                            )
                        }
                    }
                }
                Text(body)
                if (listening != null) {
                    val meter = listening.level.coerceIn(0f, 0.25f) / 0.25f
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { meter.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            when (state) {
                is LocalVoiceInputState.Listening -> TextButton(onClick = onFinish) { Text("结束并识别") }
                is LocalVoiceInputState.Error -> TextButton(onClick = onDismissError) { Text("知道了") }
                else -> Unit
            }
        },
        dismissButton = {
            if (state !is LocalVoiceInputState.Error) {
                TextButton(onClick = onCancel) { Text("取消") }
            }
        },
    )
}

private fun OfflineAsrModel.displayName(): String = when (this) {
    OfflineAsrModel.SENSEVOICE -> "SenseVoice-Small"
    OfflineAsrModel.ZIPFORMER -> "Streaming Zipformer"
    OfflineAsrModel.FIRERED -> "FireRedASR2 · 高精度中文旗舰"
}

private fun OfflineAsrModel.menuLabel(): String = when (this) {
    OfflineAsrModel.SENSEVOICE -> "SenseVoice-Small · 抗噪、带标点"
    OfflineAsrModel.ZIPFORMER -> "Streaming Zipformer · 实时、轻快"
    OfflineAsrModel.FIRERED -> "FireRedASR2 · 中文/方言高精度"
}

@Composable
private fun FullscreenAnswerDialog(
    turn: GeneralTurn,
    onClose: () -> Unit,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Box(Modifier.fillMaxSize()) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 22.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "全屏阅读",
                                style = MaterialTheme.typography.headlineSmall,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "轻点屏幕中间退出",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                turn.question,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            )
                        }
                    }
                    item {
                        when {
                            turn.loading && turn.answer.isBlank() -> Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text("正在思考…")
                            }
                            turn.answer.isNotBlank() -> MarkdownBlock(turn.answer)
                        }
                    }
                    turn.error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
                    item { Spacer(Modifier.height(80.dp)) }
                }
                Box(
                    Modifier.align(Alignment.Center)
                        .size(width = 180.dp, height = 120.dp)
                        .clickable(onClick = onClose)
                        .background(Color.Transparent),
                )
            }
        }
    }
}

private suspend fun attachmentFromUri(context: Context, uri: Uri): ChatAttachment? {
    val mime = context.contentResolver.getType(uri).orEmpty()
    if (mime.startsWith("image/")) return imageAttachment(context, uri)
    val name = displayName(context, uri) ?: "文档"
    val text = runCatching {
        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText().take(30_000) }.orEmpty()
    }.getOrDefault("")
    if (text.isBlank()) return null
    return ChatAttachment(name = name, mimeType = mime, text = text)
}

private suspend fun imageAttachment(context: Context, uri: Uri): ChatAttachment? {
    val name = displayName(context, uri) ?: "图片"
    val mime = context.contentResolver.getType(uri).orEmpty().ifBlank { "image/jpeg" }
    val bytes = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull() ?: return null
    if (bytes.size > 12 * 1024 * 1024) return ChatAttachment(name = "$name（超过 12 MB，未发送原图）", mimeType = mime)
    val dataUrl = "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    val ocr = runCatching { recognizeImageText(context, uri) }.getOrDefault("")
    return ChatAttachment(name = name, mimeType = mime, text = ocr, dataUrl = dataUrl)
}

private suspend fun recognizeImageText(context: Context, uri: Uri): String = suspendCancellableCoroutine { cont ->
    val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    val image = runCatching { InputImage.fromFilePath(context, uri) }.getOrNull()
    if (image == null) {
        recognizer.close()
        if (cont.isActive) cont.resume("")
        return@suspendCancellableCoroutine
    }
    recognizer.process(image)
        .addOnSuccessListener {
            recognizer.close()
            if (cont.isActive) cont.resume(it.text.take(12_000))
        }
        .addOnFailureListener {
            recognizer.close()
            if (cont.isActive) cont.resumeWithException(it)
        }
    cont.invokeOnCancellation { recognizer.close() }
}

private fun displayName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
}.getOrNull()

@Composable
private fun EmptyChat(
    title: String,
    body: String,
    suggestions: List<String>,
    compact: Boolean,
    onSuggestion: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = if (compact) Arrangement.Top else Arrangement.Center,
    ) {
        if (!compact) {
            Surface(shape = RoundedCornerShape(21.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                Icon(
                    BookNextIcons.AiAssistant,
                    null,
                    modifier = Modifier.padding(18.dp).size(30.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(18.dp))
        }
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        if (!compact) {
            Spacer(Modifier.height(10.dp))
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(22.dp))
        } else {
            Spacer(Modifier.height(12.dp))
        }
        if (compact) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                suggestions.forEach {
                    Surface(
                        onClick = { onSuggestion(it) },
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        } else {
            suggestions.forEach {
                Surface(
                    onClick = { onSuggestion(it) },
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.padding(vertical = 3.dp),
                ) {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun ChatHistoryDialog(
    chats: List<SavedChat>,
    onDismiss: () -> Unit,
    onLoad: (SavedChat) -> Unit,
    onDelete: (SavedChat) -> Unit,
    onRename: (SavedChat, String) -> Unit,
    onTogglePinned: (SavedChat) -> Unit,
    title: String = "历史对话",
) {
    var query by remember { mutableStateOf("") }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<SavedChat?>(null) }
    var renameText by remember { mutableStateOf("") }
    val filtered = chats.filter { chat ->
        query.isBlank() ||
            chat.title.contains(query, ignoreCase = true) ||
            chat.turns.any { it.question.contains(query, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (chats.isNotEmpty()) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("搜索标题或问题") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (chats.isEmpty()) {
                    Text("还没有保存的对话")
                } else if (filtered.isEmpty()) {
                    Text("没有匹配的对话")
                } else {
                    LazyColumn(Modifier.fillMaxWidth().height(360.dp)) {
                        itemsIndexed(filtered) { index, chat ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        if (chat.pinned) "置顶 · ${chat.title}" else chat.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        if (chat.kind.key == "general") "通用聊天" else "书籍问答",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(onClick = { onLoad(chat) }) { Text("打开") }
                                Box {
                                    IconButton(onClick = { menuFor = chat.id }) {
                                        Icon(Icons.Default.MoreVert, "管理对话")
                                    }
                                    DropdownMenu(
                                        expanded = menuFor == chat.id,
                                        onDismissRequest = { menuFor = null },
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("重命名") },
                                            onClick = {
                                                menuFor = null
                                                renameTarget = chat
                                                renameText = chat.title
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text(if (chat.pinned) "取消置顶" else "置顶") },
                                            onClick = {
                                                menuFor = null
                                                onTogglePinned(chat)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("删除") },
                                            onClick = {
                                                menuFor = null
                                                onDelete(chat)
                                            },
                                        )
                                    }
                                }
                            }
                            if (index < filtered.lastIndex) HorizontalDivider()
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )

    renameTarget?.let { chat ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名对话") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it.take(40) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = renameText.isNotBlank(),
                    onClick = {
                        onRename(chat, renameText)
                        renameTarget = null
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("取消") }
            },
        )
    }
}
