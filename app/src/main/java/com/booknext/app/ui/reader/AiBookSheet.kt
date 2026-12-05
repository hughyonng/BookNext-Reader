package com.booknext.app.ui.reader

import android.widget.Toast
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.BookAiPolicy
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.ChatKind
import com.booknext.app.ai.KnowledgeBuildPhase
import com.booknext.app.ai.KnowledgeBuildProgressText
import com.booknext.app.ai.ReadPrompts
import com.booknext.app.ai.SavedChat
import com.booknext.app.ui.ai.AiChatConversation
import com.booknext.app.ui.ai.AiChatViewModel
import com.booknext.app.ui.ai.ChatHistoryDialog
import com.booknext.app.ui.ai.EngineMenu

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AiBookSheet(
    vm: AiBookSessionViewModel,
    onDismiss: () -> Unit,
    onOpenAiSettings: () -> Unit,
    generalVm: AiChatViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    val toast by vm.toast.collectAsState()
    val mode by vm.mode.collectAsState()
    val bookSaved by vm.saved.collectAsState()
    val generalSaved by generalVm.saved.collectAsState()
    var historyOpen by remember { mutableStateOf(false) }
    val allChats = remember(bookSaved, generalSaved) {
        (bookSaved + generalSaved).sortedByDescending { it.updatedAt }
    }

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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("AI 读书", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = {
                    if (mode == AiBookMode.BOOK) vm.newChat() else generalVm.newChat()
                }) {
                    Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("新对话")
                }
                TextButton(onClick = { historyOpen = true }) {
                    Icon(Icons.Default.History, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("历史")
                }
            }
            BookModeTabs(mode, vm::setMode)
            Spacer(Modifier.height(4.dp))

            if (mode == AiBookMode.GENERAL) {
                val source by generalVm.source.collectAsState()
                val config by generalVm.config.collectAsState()
                EngineMenu(
                    source = source,
                    onlineLabel = if (config.cloudUsable) "${config.provider.name} · ${config.model}" else "尚未配置",
                    localLabel = config.localLabel.ifBlank { "本机模型" },
                    onSelect = generalVm::setSource,
                )
                AiChatConversation(generalVm, Modifier.weight(1f))
            } else {
                BookBody(vm, onOpenAiSettings)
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
        )
    }
}

@Composable
private fun BookModeTabs(selected: AiBookMode, onSelect: (AiBookMode) -> Unit) {
    val tabs = listOf(AiBookMode.BOOK to "书籍问答", AiBookMode.GENERAL to "通用聊天")
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            tabs.forEach { (mode, label) ->
                val active = mode == selected
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onSelect(mode) }
                        .padding(top = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier
                            .fillMaxWidth(0.42f)
                            .height(2.dp)
                            .background(
                                if (active) MaterialTheme.colorScheme.primary
                                else Color.Transparent,
                                RoundedCornerShape(1.dp),
                            ),
                    )
                }
            }
        }
        androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.BookBody(vm: AiBookSessionViewModel, onOpenAiSettings: () -> Unit) {
    val context = LocalContext.current
    val snap by vm.corpus.collectAsState()
    val source by vm.source.collectAsState()
    val config by vm.config.collectAsState()
    val policy by vm.bookPolicy.collectAsState()
    val guard by vm.guard.collectAsState()
    val turns by vm.turns.collectAsState()
    val people by vm.people.collectAsState()
    val usable = config.usable(source)

    AiSourceRow(source, config, "AI 读书用的 AI 引擎") { vm.setSource(it) }
    BookAiPolicyRow(policy) { vm.setBookPolicy(it) }

    when {
        policy.blocks(source) -> {
            val title = if (policy == BookAiPolicy.OFF) "这本书已关闭 AI" else "这本书已设置为「仅本机」"
            EngineNotReadyCard(title, "请在下面把本书 AI 策略改回可用状态。")
            return
        }
        !usable && source == AiSource.CLOUD -> {
            EngineNotReadyCard(
                "在线 AI 还没连接",
                "连接在线 AI 后可以使用书籍问答、本章要点、前情提要和人物关系。",
                "去设置 AI", onOpenAiSettings,
            )
            return
        }
        !usable -> {
            EngineNotReadyCard(
                "离线 AI 还没准备好",
                "设置里选的模型「${config.localLabel}」还没下载或导入。",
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

    KnowledgeOfferRow(vm, snap?.chapters.orEmpty())
    KnowledgeProgressRow(vm)
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("只用我读过的部分", style = MaterialTheme.typography.labelLarge)
            Text(
                if (guard) "防剧透：不会用到后面还没读的内容" else "会用到全书内容，可能剧透",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = guard,
            onCheckedChange = vm::setGuard,
            modifier = Modifier.semantics { contentDescription = "只用读过的部分" },
        )
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ReadPrompts.Tool.entries.forEach { tool ->
            AssistChip(onClick = { vm.runTool(tool) }, label = { Text(tool.label) })
        }
    }

    if (turns.isEmpty()) {
        Column {
            Text(
                "在输入框里问这本书，或点上面的快捷问题。回答会留在同一时间线，可以继续追问。",
                modifier = Modifier.padding(top = 10.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AssistChip(onClick = { vm.ask("到目前为止讲了什么？") }, label = { Text("到目前为止讲了什么？") })
        }
    }

    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        itemsIndexed(turns) { _, turn -> BookTurnView(vm, turn, context) }
        if (people.isNotEmpty() && turns.any { it.question == ReadPrompts.Tool.PEOPLE.label && !it.loading }) {
            item { PeopleListBlock(vm, context) }
        }
    }

    var question by remember { mutableStateOf("") }
    val busy = turns.lastOrNull()?.loading == true
    OutlinedTextField(
        value = question,
        onValueChange = { question = it },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        placeholder = { Text("问这本书…") },
        singleLine = true,
        trailingIcon = {
            IconButton(
                onClick = { val ask = question; question = ""; vm.ask(ask) },
                enabled = question.isNotBlank() && !busy,
            ) { Icon(Icons.Default.Send, "发送问题") }
        },
    )
}

@Composable
private fun BookTurnView(vm: AiBookSessionViewModel, turn: BookTurn, context: android.content.Context) {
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
        turn.answer.isNotEmpty() -> MarkdownBlock(turn.answer)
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
            TextButton(onClick = { copyText(context, turn.answer) }) {
                Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("复制")
            }
            TextButton(onClick = {
                vm.saveNote("问：${turn.question}\n答：${turn.answer}", turn.cites.firstOrNull(), turn.cites.firstOrNull()?.snippet ?: turn.question)
            }) {
                Icon(Icons.Default.EditNote, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("存入笔记")
            }
        }
    }
}

@Composable
private fun KnowledgeOfferRow(vm: AiBookSessionViewModel, chapters: List<BookChapter>) {
    val pending by vm.knowledgeOffer.collectAsState()
    val count = pending ?: return
    androidx.compose.material3.Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "知识库还需整理 $count 章，在线引擎会产生费用。",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = vm::dismissKnowledgeOffer) { Text("不用") }
            TextButton(onClick = { vm.confirmKnowledgeBuild(chapters) }) { Text("现在建") }
        }
    }
}

@Composable
private fun KnowledgeProgressRow(vm: AiBookSessionViewModel) {
    val progressMap by vm.knowledgeProgress.collectAsState()
    val progress = progressMap[vm.currentBookKey()] ?: return
    if (progress.phase == KnowledgeBuildPhase.IDLE || progress.phase == KnowledgeBuildPhase.DONE) return
    Text(
        KnowledgeBuildProgressText.describe(progress),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
