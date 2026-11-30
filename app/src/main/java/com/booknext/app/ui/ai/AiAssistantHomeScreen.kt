package com.booknext.app.ui.ai

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.ai.AiConfig
import com.booknext.app.ai.AiSettings
import com.booknext.app.data.local.db.BookDao
import com.booknext.app.data.local.db.BookEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

@HiltViewModel
class AiAssistantHomeViewModel @Inject constructor(
    settings: AiSettings,
    bookDao: BookDao,
) : ViewModel() {
    val config: StateFlow<AiConfig> = settings.config
    val recentBooks: StateFlow<List<BookEntity>> = bookDao.observeRecentlyRead()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiAssistantHomeScreen(
    onOpenBook: (String) -> Unit,
    onOpenSettings: () -> Unit,
    vm: AiAssistantHomeViewModel = hiltViewModel(),
) {
    val config by vm.config.collectAsState()
    val recent by vm.recentBooks.collectAsState()
    val latest = recent.firstOrNull()

    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("AI 助手", style = MaterialTheme.typography.headlineMedium) },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "AI 设置")
                    }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            AssistantStatus(config)

            Text("阅读工具", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AssistantAction(
                    icon = Icons.Default.Translate,
                    title = "双语阅读",
                    note = if (latest == null) "打开一本书后使用" else "继续 ${latest.title}",
                    modifier = Modifier.weight(1f),
                ) { latest?.let { onOpenBook(it.bookId) } }
                AssistantAction(
                    icon = Icons.Default.AutoAwesome,
                    title = "AI 读书",
                    note = if (latest == null) "理解一本书" else "理解 ${latest.title}",
                    modifier = Modifier.weight(1f),
                ) { latest?.let { onOpenBook(it.bookId) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AssistantAction(
                    icon = Icons.Default.Memory,
                    title = "本机模型",
                    note = if (config.localReady) config.localLabel + " 已就绪" else "未下载",
                    modifier = Modifier.weight(1f),
                    onClick = onOpenSettings,
                )
                AssistantAction(
                    icon = Icons.Default.Tune,
                    title = "解读指令",
                    note = "管理解读角度和顺序",
                    modifier = Modifier.weight(1f),
                    onClick = onOpenSettings,
                )
            }

            if (recent.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("还没有最近阅读", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "从书架打开一本书后，可以在阅读页使用双语和 AI 读书。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                Text("最近阅读", style = MaterialTheme.typography.titleMedium)
                recent.take(5).forEach { book ->
                    RecentBook(book) { onOpenBook(book.bookId) }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun AssistantStatus(config: AiConfig) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("当前 AI", style = MaterialTheme.typography.labelLarge)
            Text(
                if (config.cloudUsable) "${config.provider.name} · ${config.model}" else "在线 AI 尚未配置",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val online = when {
                !config.cloudUsable -> "未配置"
                config.connected -> "已连接"
                else -> "已配置，尚未测试"
            }
            Text(
                "在线 AI：$online",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                "本机 AI：${config.localLabel} · ${if (config.localReady) "已就绪" else "未下载"}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun AssistantAction(
    icon: ImageVector,
    title: String,
    note: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, contentDescription = title, tint = MaterialTheme.colorScheme.primary)
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun RecentBook(book: BookEntity, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(book.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(
                        book.author.takeIf { it.isNotBlank() },
                        "已读 ${(book.readingPercent * 100).toInt()}%",
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
