package com.booknext.app.ui.reader

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.booknext.app.ai.AiInstruction
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.AiSurface
import com.booknext.app.ai.BookAiPolicy
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.ChatKind
import com.booknext.app.ai.CiteRef
import com.booknext.app.ai.ReadPrompts
import com.booknext.app.ai.SavedChat
import com.booknext.app.ui.ai.AiChatConversation
import com.booknext.app.ui.ai.AiChatViewModel
import com.booknext.app.ui.ai.AiModelSelector
import com.booknext.app.ui.ai.ChatHistoryDialog
import com.booknext.app.ui.common.BookNextIcons

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AiBookSheet(
    vm: AiBookSessionViewModel,
    onDismiss: () -> Unit,
    onOpenAiSettings: () -> Unit,
    onOpenKnowledge: (String) -> Unit,
    generalVm: AiChatViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    val toast by vm.toast.collectAsState()
    val mode by vm.mode.collectAsState()
    val selection by vm.selection.collectAsState()
    val bookSaved by vm.saved.collectAsState()
    val generalSaved by generalVm.saved.collectAsState()
    var historyOpen by remember { mutableStateOf(false) }
    val allChats = remember(bookSaved, generalSaved) {
        (bookSaved + generalSaved).sortedByDescending { it.updatedAt }
    }
    LaunchedEffect(Unit) { generalVm.bindSurface(AiSurface.BOOK_SHEET) }

    LaunchedEffect(toast) {
        toast?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            vm.consumeToast()
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        val imeShown = WindowInsets.isImeVisible
        ExpandWhen(sheet, imeShown)
        Column(
            Modifier.fillMaxWidth().fillMaxHeight().imePadding()
                .padding(horizontal = 16.dp).padding(bottom = 12.dp)
                .semantics { contentDescription = "AI 读书" },
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 54.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("AI 读书", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = {
                    if (mode == AiBookMode.BOOK) vm.newChat() else generalVm.newChat()
                    },
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("新对话", style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.width(8.dp))
                FilledTonalIconButton(onClick = { historyOpen = true }) {
                    Icon(Icons.Default.History, contentDescription = "历史对话")
                }
            }
            BookModeTabs(mode, vm::setMode)
            Spacer(Modifier.height(8.dp))
            Text(
                "问答与聊天模型",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            Spacer(Modifier.height(4.dp))
            AiModelSelector(
                selection = selection,
                onlineOptions = vm.onlineOptions(),
                localOptions = vm.localOptions(),
                onSelect = {
                    vm.setSelection(it)
                    generalVm.setSelection(it)
                },
            )
            Spacer(Modifier.height(8.dp))

            if (mode == AiBookMode.GENERAL) {
                AiChatConversation(generalVm, Modifier.weight(1f))
            } else {
                BookBody(vm, onOpenAiSettings, onOpenKnowledge)
            }
        }
    }

    if (historyOpen) {
        ChatHistoryDialog(
            chats = allChats,
            onDismiss = { historyOpen = false },
            onLoad = { chat ->
                historyOpen = false
                if (chat.kind == ChatKind.GENERAL) {
                    vm.setMode(AiBookMode.GENERAL)
                    generalVm.loadChat(chat.id)
                } else {
                    vm.setMode(AiBookMode.BOOK)
                    vm.loadChat(chat.id)
                }
            },
            onDelete = { chat ->
                if (chat.kind == ChatKind.GENERAL) generalVm.deleteChat(chat.id) else vm.deleteChat(chat.id)
            },
            onRename = { chat, name ->
                if (chat.kind == ChatKind.GENERAL) generalVm.renameChat(chat.id, name)
                else vm.renameChat(chat.id, name)
            },
            onTogglePinned = { chat ->
                if (chat.kind == ChatKind.GENERAL) generalVm.toggleChatPinned(chat.id)
                else vm.toggleChatPinned(chat.id)
            },
        )
    }
}
@Composable
private fun BookModeTabs(selected: AiBookMode, onSelect: (AiBookMode) -> Unit) {
    val tabs = listOf(AiBookMode.BOOK to "书籍问答", AiBookMode.GENERAL to "通用聊天")
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.fillMaxWidth().padding(4.dp)) {
            tabs.forEach { (mode, label) ->
                val active = mode == selected
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 42.dp)
                        .clickable { onSelect(mode) },
                    shape = RoundedCornerShape(999.dp),
                    color = if (active) MaterialTheme.colorScheme.surfaceContainerLowest else Color.Transparent,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.BookBody(
    vm: AiBookSessionViewModel,
    onOpenAiSettings: () -> Unit,
    onOpenKnowledge: (String) -> Unit,
) {
    val context = LocalContext.current
    val snap by vm.corpus.collectAsState()
    val source by vm.source.collectAsState()
    val config by vm.config.collectAsState()
    val guard by vm.guard.collectAsState()
    val turns by vm.turns.collectAsState()
    val instructions by vm.instructions.collectAsState()
    val people by vm.people.collectAsState()
    val usable = config.usable(source)

    when {
        !usable && source == AiSource.CLOUD -> {
            EngineNotReadyCard(
                "在线 AI 还没连接",
                "请在设置里配置所选在线服务，或在上方选择其他模型。",
                "去设置 AI", onOpenAiSettings,
            )
            return
        }
        !usable -> {
            EngineNotReadyCard(
                "离线 AI 还没准备好",
                "所选本机模型还没下载或导入。",
                "去下载本机模型", onOpenAiSettings,
            )
            return
        }
        snap == null -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("正在准备全文…")
            }
            return
        }
    }

    val imeVisible = WindowInsets.isImeVisible
    LazyColumn(
        Modifier.weight(1f).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!imeVisible) {
            item { BookGuardCard(guard, vm::setGuard) }
            item {
                CompactKnowledgeCard(
                    vm = vm,
                    chapters = snap?.chapters.orEmpty(),
                    onOpenKnowledge = onOpenKnowledge,
                )
            }
            item {
                BookQuickQuestions(
                    onTool = vm::runTool,
                    onCurrentPlot = { vm.ask("到目前为止讲了什么？") },
                )
            }
            if (instructions.isNotEmpty()) {
                item {
                    Text(
                        "换个角度",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    InstructionChips(
                        instructions = instructions,
                        onSelect = vm::askInstruction,
                        onAdd = onOpenAiSettings,
                    )
                }
            }
            if (turns.isEmpty()) item {
                EmptyBookChat(Modifier.fillMaxWidth().padding(vertical = 48.dp))
            }
        }
        itemsIndexed(turns) { _, turn -> BookTurnView(vm, turn, context) }
        if (people.isNotEmpty() && turns.any { it.question == ReadPrompts.Tool.PEOPLE.label && !it.loading }) {
            item { PeopleListBlock(vm, context) }
        }
    }

    var question by remember { mutableStateOf("") }
    val busy = turns.lastOrNull()?.loading == true
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.foundation.text.BasicTextField(
                value = question,
                onValueChange = { question = it },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (question.isBlank()) {
                            Text(
                                "问这本书…",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        inner()
                    }
                },
            )
            FilledIconButton(
                onClick = { val ask = question; question = ""; vm.ask(ask) },
                enabled = question.isNotBlank() && !busy,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, "发送问题")
            }
        }
    }
}

@Composable
private fun BookGuardCard(
    guard: Boolean,
    onGuard: (Boolean) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Default.HelpOutline, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text("只用我读过的部分", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "防剧透：不会用到后面还没读的内容",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = guard, onCheckedChange = onGuard)
        }
    }
}

@Composable
private fun BookSetupCard(
    source: AiSource,
    config: com.booknext.app.ai.AiConfig,
    policy: BookAiPolicy,
    guard: Boolean,
    onSource: (AiSource) -> Unit,
    onPolicy: (BookAiPolicy) -> Unit,
    onGuard: (Boolean) -> Unit,
) {
    var policyOpen by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "AI 引擎",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Row(Modifier.padding(3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        EngineChoice(
                            label = "在线 AI",
                            icon = Icons.Default.Language,
                            selected = source == AiSource.CLOUD,
                            onClick = { onSource(AiSource.CLOUD) },
                        )
                        EngineChoice(
                            label = "离线 AI",
                            icon = Icons.Default.Memory,
                            selected = source == AiSource.LOCAL,
                            onClick = { onSource(AiSource.LOCAL) },
                        )
                    }
                }
            }
            val engineLine = when (source) {
                AiSource.CLOUD -> if (config.cloudUsable) {
                    "在线 AI：${config.provider.name} · ${config.model}"
                } else {
                    "在线 AI：还没连接"
                }
                AiSource.LOCAL -> "本机 ${config.localLabel} · 不联网" + if (config.localReady) "" else "（还没下载）"
            }
            Text(
                engineLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )

            androidx.compose.material3.HorizontalDivider(
                modifier = Modifier.padding(vertical = 11.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "这本书的 AI",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                Box {
                    Surface(
                        onClick = { policyOpen = true },
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(policy.label, style = MaterialTheme.typography.labelMedium)
                            Icon(Icons.Default.ArrowDropDown, null, Modifier.size(17.dp))
                        }
                    }
                    DropdownMenu(expanded = policyOpen, onDismissRequest = { policyOpen = false }) {
                        BookAiPolicy.entries.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.label) },
                                onClick = {
                                    policyOpen = false
                                    onPolicy(option)
                                },
                            )
                        }
                    }
                }
            }

            androidx.compose.material3.HorizontalDivider(
                modifier = Modifier.padding(vertical = 11.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.HelpOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("只用我读过的部分", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (guard) "防剧透：不会用到后面还没读的内容" else "会用到全书内容，可能剧透",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = guard,
                    onCheckedChange = onGuard,
                    modifier = Modifier.semantics { contentDescription = "只用读过的部分" },
                )
            }
        }
    }
}

@Composable
private fun EngineChoice(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (selected) MaterialTheme.colorScheme.surfaceContainerLowest else Color.Transparent,
        contentColor = if (selected) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, null, Modifier.size(16.dp))
            Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun EmptyBookChat(modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            BookNextIcons.AiAssistant,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary.copy(alpha = .45f),
            modifier = Modifier.size(28.dp),
        )
        Spacer(Modifier.height(14.dp))
        Text(
            "在下方输入框提问，或点上面的快捷问题",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "回答会留在同一时间线，可以继续追问",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BookQuickQuestions(
    onTool: (ReadPrompts.Tool) -> Unit,
    onCurrentPlot: () -> Unit,
) {
    val items = ReadPrompts.Tool.entries.map {
        QuickQuestionItem(
            label = it.label,
            icon = when (it) {
                ReadPrompts.Tool.POINTS -> Icons.Default.List
                ReadPrompts.Tool.RECAP -> Icons.Default.History
                ReadPrompts.Tool.PEOPLE -> Icons.Default.Person
                ReadPrompts.Tool.TIMELINE -> Icons.Default.DateRange
                ReadPrompts.Tool.MYSTERY -> Icons.Default.HelpOutline
            },
            action = { onTool(it) },
        )
    } + QuickQuestionItem("目前剧情", Icons.Default.PlayArrow, onCurrentPlot)
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text("快捷提问", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        items.chunked(2).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                row.forEach { item ->
                    Surface(
                        onClick = item.action,
                        shape = RoundedCornerShape(15.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.weight(1f).heightIn(min = 50.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(7.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                Icon(
                                    item.icon,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(4.dp).size(14.dp),
                                )
                            }
                            Text(
                                item.label,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

private data class QuickQuestionItem(
    val label: String,
    val icon: ImageVector,
    val action: () -> Unit,
)

@Composable
private fun BookTurnView(vm: AiBookSessionViewModel, turn: BookTurn, context: android.content.Context) {
    val parsed = remember(turn.answer) { ReadPrompts.parseAnswer(turn.answer) }
    val visibleAnswer = remember(turn.answer) { ReadPrompts.visiblePart(turn.answer) }
    if (turn.scope.isNotBlank()) {
        Text("基于：${turn.scope}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    androidx.compose.material3.Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(turn.question, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
    }
    when {
        turn.answer.isEmpty() && turn.loading -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text("正在整理这本书…")
        }
        turn.answer.isNotEmpty() -> MarkdownBlock(visibleAnswer)
    }
    turn.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    if (!turn.loading && turn.unreadMentions.isNotEmpty()) {
        Text(
            "⚠ 可能提到了你还没读到的内容：${turn.unreadMentions.joinToString("、")}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (!turn.loading && turn.uncited) {
        Text(
            "ⓘ 这次回答没有标出引用原文，可能部分依赖了模型自身已有的书籍知识",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (!turn.loading && turn.engine.isNotBlank()) {
        Text("回答来自：${turn.engine}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (!turn.loading && turn.knowledgeCites.isNotEmpty()) {
        Text(
            if (turn.knowledgeCites.any { it.kind.startsWith("legacy") }) "知识库归纳（含旧版概览）" else "知识库归纳",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        turn.knowledgeCites.forEach { cite ->
            val range = if (cite.startChapter == cite.endChapter) {
                "第 ${cite.startChapter + 1} 章"
            } else {
                "第 ${cite.startChapter + 1}–${cite.endChapter + 1} 章"
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "跳到知识库来源 $range" }
                    .clickable {
                        vm.jump(CiteRef(0, cite.startChapter, 0.0, range, cite.quote))
                    }
                    .padding(vertical = 3.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text("·", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (cite.kind.startsWith("legacy")) "旧版概览 · $range" else range,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (cite.kind.startsWith("legacy")) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                    if (cite.quote.isNotBlank()) {
                        Text(
                            cite.quote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(Icons.Default.OpenInNew, null, Modifier.size(14.dp))
            }
        }
    }
    if (!turn.loading && turn.cites.isNotEmpty()) {
        Text(
            if (turn.citesAreRefs) "参考的原文" else "出处",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        turn.cites.forEach { cite ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "跳到出处 ${cite.n}" }
                    .clickable { vm.jump(cite) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text("[${cite.n}]", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text(cite.title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Text(
                        cite.snippet,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(Icons.Default.OpenInNew, null, Modifier.size(14.dp))
            }
        }
    }
    if (!turn.loading && turn.answer.isNotBlank()) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = { copyText(context, visibleAnswer) }) {
                Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("复制")
            }
            TextButton(onClick = {
                vm.saveNote("问：${turn.question}\n答：${visibleAnswer}", turn.cites.firstOrNull(), turn.cites.firstOrNull()?.snippet ?: turn.question)
            }) {
                Icon(Icons.Default.EditNote, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("存入笔记")
            }
        }
    }
    if (!turn.loading && parsed.followUps.isNotEmpty()) {
        Text(
            "接着问",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            parsed.followUps.forEach { question ->
                AssistChip(
                    onClick = { vm.ask(question) },
                    label = { Text(question, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
    }
}

@Composable
private fun InstructionChips(
    instructions: List<AiInstruction>,
    onSelect: (AiInstruction) -> Unit,
    onAdd: () -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        instructions.forEach { instruction ->
            AssistChip(
                onClick = { onSelect(instruction) },
                label = {
                    Text(
                        instruction.name,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
        AssistChip(
            onClick = onAdd,
            label = {
                Text(
                    "＋ 自定义",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        )
    }
}
