package com.booknext.app.ui.ai

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.LibraryBooks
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
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeBuildStatus
import com.booknext.app.ui.common.AppListRow
import com.booknext.app.ui.common.AppSectionCard
import com.booknext.app.ui.common.AppSectionTitle
import com.booknext.app.ui.common.AppUi
import com.booknext.app.ui.common.BookNextIcons
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class KnowledgeToolsSummary(
    val totalBooks: Int = 0,
    val activeBooks: Int = 0,
    val completedBooks: Int = 0,
    val doneChapters: Int = 0,
    val totalChapters: Int = 0,
) {
    val fraction: Float get() = if (totalChapters <= 0) 0f else (doneChapters.toFloat() / totalChapters).coerceIn(0f, 1f)
}

@HiltViewModel
class ReaderToolsViewModel @Inject constructor(
    settings: AiSettings,
    bookDao: BookDao,
    knowledgeStateDao: KnowledgeBuildStateDao,
) : ViewModel() {
    val config: StateFlow<AiConfig> = settings.config
    val recentBooks: StateFlow<List<BookEntity>> = bookDao.observeRecentlyRead()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val knowledgeSummary: StateFlow<KnowledgeToolsSummary> = combine(
        bookDao.observeAll(),
        knowledgeStateDao.observeAllStates(),
    ) { books, states ->
        KnowledgeToolsSummary(
            totalBooks = books.size,
            activeBooks = states.count { it.status == KnowledgeBuildStatus.RUNNING || it.status == KnowledgeBuildStatus.RETRY_WAIT },
            completedBooks = states.count { it.status == KnowledgeBuildStatus.COMPLETED },
            doneChapters = states.sumOf { it.doneChapters },
            totalChapters = states.sumOf { it.totalChapters },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), KnowledgeToolsSummary())
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderToolsScreen(
    onOpenBook: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenKnowledge: () -> Unit,
    vm: ReaderToolsViewModel = hiltViewModel(),
) {
    val config by vm.config.collectAsState()
    val recent by vm.recentBooks.collectAsState()
    val knowledge by vm.knowledgeSummary.collectAsState()
    val latest = recent.firstOrNull()

    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("阅读工具", style = MaterialTheme.typography.headlineLarge) },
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
                .padding(horizontal = AppUi.PagePadding, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(AppUi.CardGap),
        ) {
            AssistantStatus(config)

            KnowledgeCenterEntry(knowledge, onOpenKnowledge)

            AppSectionTitle("常用工具")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AssistantAction(
                    icon = Icons.Default.Translate,
                    title = "双语阅读",
                    note = if (latest == null) "打开一本书后使用" else "继续 ${latest.title}",
                    modifier = Modifier.weight(1f),
                ) { latest?.let { onOpenBook(it.bookId) } }
                AssistantAction(
                    icon = BookNextIcons.AiAssistant,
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
                AppSectionTitle("最近阅读")
                val visible = recent.take(5)
                AppSectionCard {
                    visible.forEachIndexed { index, book ->
                        RecentBook(book, showDivider = index < visible.lastIndex) { onOpenBook(book.bookId) }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun KnowledgeCenterEntry(
    summary: KnowledgeToolsSummary,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.LibraryBooks,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(9.dp))
                Text("知识库中心", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "进入知识库中心",
                )
            }
            Text(
                when {
                    summary.totalBooks == 0 -> "还没有可整理的书籍"
                    summary.activeBooks > 0 -> "${summary.activeBooks} 本正在整理"
                    else -> "${summary.totalBooks} 本书可管理"
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            androidx.compose.material3.LinearProgressIndicator(
                progress = { summary.fraction },
                modifier = Modifier.fillMaxWidth().height(5.dp),
            )
            Text(
                if (summary.totalChapters > 0) {
                    "已完成 ${summary.doneChapters}/${summary.totalChapters} 章 · 已完成知识库 ${summary.completedBooks} 本"
                } else {
                    "查看进度、失败章节、模型与纠错记录"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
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
        shape = RoundedCornerShape(AppUi.CardRadius),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.clickable(onClick = onClick),
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 122.dp).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(icon, contentDescription = title, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            Spacer(Modifier.height(8.dp))
            Text(title, style = MaterialTheme.typography.titleMedium)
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
private fun RecentBook(book: BookEntity, showDivider: Boolean, onClick: () -> Unit) {
    val meta = listOfNotNull(
        book.author.takeIf { it.isNotBlank() },
        "已读 ${(book.readingPercent * 100).toInt()}%",
    ).joinToString(" · ")
    AppListRow(
        icon = BookNextIcons.ReadingTools,
        title = book.title,
        subtitle = meta,
        onClick = onClick,
        showDivider = showDivider,
    )
}
