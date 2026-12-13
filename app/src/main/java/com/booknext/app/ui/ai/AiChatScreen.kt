package com.booknext.app.ui.ai

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import com.booknext.app.ai.AiSurface
import com.booknext.app.assistant.proactive.AssistantInsight
import com.booknext.app.ui.common.AppUi

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiChatScreen(
    onOpenSettings: () -> Unit,
    vm: AiChatViewModel = hiltViewModel(),
) {
    val selection by vm.selection.collectAsState()
    val saved by vm.saved.collectAsState()
    val insights by vm.assistantInsights.collectAsState()
    val quickPrompts by vm.quickPrompts.collectAsState()
    val remindersEnabled by vm.remindersEnabled.collectAsState()
    val context = LocalContext.current
    var historyOpen by remember { mutableStateOf(false) }
    var insightsHidden by remember { mutableStateOf(false) }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            vm.setRemindersEnabled(true)
        } else {
            Toast.makeText(context, "没有通知权限，阅读提醒未开启", Toast.LENGTH_SHORT).show()
        }
    }
    val changeReminders: (Boolean) -> Unit = { enabled ->
        if (!enabled) {
            vm.setRemindersEnabled(false)
        } else if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            Toast.makeText(context, "请先在系统设置中允许 BookNext 通知", Toast.LENGTH_LONG).show()
        } else {
            vm.setRemindersEnabled(true)
        }
    }
    LaunchedEffect(Unit) { vm.bindSurface(AiSurface.HOME_CHAT) }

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
            Text(
                "通用聊天模型",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, bottom = 4.dp),
            )
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                AiModelSelector(
                    selection = selection,
                    onlineOptions = vm.onlineOptions(),
                    localOptions = vm.localOptions(),
                    onSelect = vm::setSelection,
                )
            }
            if (insights.isNotEmpty() && !insightsHidden) {
                AssistantInsightsCard(
                    insights = insights,
                    remindersEnabled = remindersEnabled,
                    onOpen = vm::openInsight,
                    onAsk = vm::askInsight,
                    onDismiss = { insightsHidden = true },
                    onRemindersChange = changeReminders,
                )
            }
            AiChatConversation(
                vm,
                suggestedQuestions = quickPrompts,
                compactEmptyState = insights.isNotEmpty(),
            )
        }
    }

    if (historyOpen) {
        ChatHistoryDialog(
            chats = saved.filter { it.kind.key == "general" },
            onDismiss = { historyOpen = false },
            onLoad = { historyOpen = false; vm.loadChat(it.id) },
            onDelete = { vm.deleteChat(it.id) },
            onRename = { chat, name -> vm.renameChat(chat.id, name) },
            onTogglePinned = { vm.toggleChatPinned(it.id) },
        )
    }
}

@Composable
private fun AssistantInsightsCard(
    insights: List<AssistantInsight>,
    remindersEnabled: Boolean,
    onOpen: (AssistantInsight) -> Unit,
    onAsk: (AssistantInsight) -> Unit,
    onDismiss: () -> Unit,
    onRemindersChange: (Boolean) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("今日阅读助手", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "根据本机阅读记录生成",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                TextButton(onClick = onDismiss) { Text("收起") }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("每日阅读提醒", style = MaterialTheme.typography.labelLarge)
                    Text(
                        if (remindersEnabled) {
                            "每天 20:00，仅在阅读停滞或知识库状态变化时提醒"
                        } else {
                            "默认关闭；需要时再开启通知"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Switch(checked = remindersEnabled, onCheckedChange = onRemindersChange)
            }
            insights.forEach { insight ->
                Column(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(insight.title, style = MaterialTheme.typography.labelLarge)
                    Text(
                        insight.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        if (insight.followUpQuestion != null) {
                            TextButton(onClick = { onAsk(insight) }) {
                                Text("问问助手")
                            }
                        }
                        TextButton(onClick = { onOpen(insight) }) {
                            Text(insight.actionLabel)
                        }
                    }
                }
            }
        }
    }
}
