package com.booknext.app.ui.ai

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.booknext.app.ai.AiSource
import com.booknext.app.ui.common.AppUi

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiChatScreen(
    onOpenSettings: () -> Unit,
    vm: AiChatViewModel = hiltViewModel(),
) {
    val source by vm.source.collectAsState()
    val config by vm.config.collectAsState()
    val saved by vm.saved.collectAsState()
    var historyOpen by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("AI 助手", style = MaterialTheme.typography.headlineLarge) },
                actions = {
                    IconButton(onClick = vm::newChat) { Icon(Icons.Default.Add, "新对话") }
                    IconButton(onClick = { historyOpen = true }) { Icon(Icons.Default.History, "历史对话") }
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, "AI 设置") }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad).imePadding()
                .padding(horizontal = AppUi.PagePadding),
        ) {
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                EngineMenu(
                    source = source,
                    onlineLabel = if (config.cloudUsable) "${config.provider.name} · ${config.model}" else "尚未配置",
                    localLabel = config.localLabel.ifBlank { "本机模型" },
                    onSelect = vm::setSource,
                )
            }
            AiChatConversation(vm)
        }
    }

    if (historyOpen) {
        ChatHistoryDialog(
            chats = saved.filter { it.kind.key == "general" },
            onDismiss = { historyOpen = false },
            onLoad = { historyOpen = false; vm.loadChat(it.id) },
            onDelete = { vm.deleteChat(it.id) },
        )
    }
}
