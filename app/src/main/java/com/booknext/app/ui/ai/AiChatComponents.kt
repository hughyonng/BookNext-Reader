package com.booknext.app.ui.ai

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandMore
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.SavedChat
import com.booknext.app.ui.reader.MarkdownBlock

@Composable
fun EngineMenu(
    source: AiSource,
    onlineLabel: String,
    localLabel: String,
    onSelect: (AiSource) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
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
                Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(17.dp))
                Text(
                    if (source == AiSource.LOCAL) localLabel else onlineLabel,
                    style = MaterialTheme.typography.labelLarge,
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
}

@Composable
fun AiChatConversation(
    vm: AiChatViewModel,
    modifier: Modifier = Modifier,
    emptyTitle: String = "AI Chat",
    emptyBody: String = "随时开始一段普通对话。这里不会读取当前书籍，也不会触发防剧透或引用检索。",
) {
    val turns by vm.turns.collectAsState()
    val listState = rememberLazyListState()
    var input by remember { mutableStateOf("") }
    val busy = turns.lastOrNull()?.loading == true
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(turns.size, turns.lastOrNull()?.answer) {
        if (turns.isNotEmpty()) listState.animateScrollToItem(turns.lastIndex)
    }

    Column(modifier.fillMaxSize()) {
        if (turns.isEmpty()) {
            EmptyChat(
                title = emptyTitle,
                body = emptyBody,
                onSuggestion = { vm.send(it) },
                modifier = Modifier.weight(1f),
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                itemsIndexed(turns) { _, turn ->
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

        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                minLines = 1,
                maxLines = 5,
                placeholder = { Text(if (turns.isEmpty()) "输入消息…" else "继续追问…") },
                shape = RoundedCornerShape(20.dp),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = {
                    if (input.isNotBlank() && !busy) {
                        vm.send(input)
                        input = ""
                    }
                }),
            )
            FilledIconButton(
                onClick = {
                    if (busy) vm.stop()
                    else if (input.isNotBlank()) {
                        vm.send(input)
                        input = ""
                    }
                },
                modifier = Modifier.size(52.dp),
            ) {
                Icon(if (busy) Icons.Default.Stop else Icons.Default.ArrowUpward, if (busy) "停止生成" else "发送")
            }
        }
    }
}

@Composable
private fun EmptyChat(
    title: String,
    body: String,
    onSuggestion: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(shape = RoundedCornerShape(21.dp), color = MaterialTheme.colorScheme.primaryContainer) {
            Icon(
                Icons.Default.AutoAwesome,
                null,
                modifier = Modifier.padding(18.dp).size(30.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.height(18.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(22.dp))
        listOf(
            "帮我整理一下这段思路",
            "用通俗的话解释一个概念",
            "帮我写一段简洁的邮件",
        ).forEach {
            TextButton(onClick = { onSuggestion(it) }, modifier = Modifier.fillMaxWidth()) {
                Text(it, modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium)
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
    title: String = "历史对话",
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            if (chats.isEmpty()) Text("还没有保存的对话")
            else LazyColumn(Modifier.fillMaxWidth().height(360.dp)) {
                itemsIndexed(chats) { index, chat ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(chat.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (chat.kind.key == "general") "通用聊天" else "书籍问答",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { onLoad(chat) }) { Text("打开") }
                        IconButton(onClick = { onDelete(chat) }) { Icon(Icons.Default.Close, "删除") }
                    }
                    if (index < chats.lastIndex) HorizontalDivider()
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}
