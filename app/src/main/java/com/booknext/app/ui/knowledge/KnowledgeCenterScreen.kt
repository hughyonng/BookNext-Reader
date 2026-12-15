package com.booknext.app.ui.knowledge

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.booknext.app.ai.BookKnowledgeScheduler
import com.booknext.app.data.local.db.BookDao
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeBuildStateEntity
import com.booknext.app.data.local.db.KnowledgeBuildStatus
import com.booknext.app.data.repository.ChapterRepository
import com.booknext.app.data.repository.KnowledgeP0Reconciler
import com.booknext.app.ui.common.AppUi
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class KnowledgeCenterBook(
    val book: BookEntity,
    val state: KnowledgeBuildStateEntity?,
    val chapterCount: Int,
) {
    val total: Int get() = knowledgeBodyChapterTotal(state?.totalChapters, chapterCount)
    val done: Int get() = state?.doneChapters ?: 0
    val fraction: Float get() = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)
    val hasIssue: Boolean get() =
        state?.status == KnowledgeBuildStatus.FAILED ||
            state?.lastError?.isNotBlank() == true ||
            (state?.failedChapters ?: 0) > 0
    val isActive: Boolean get() = state?.status == KnowledgeBuildStatus.RUNNING || state?.status == KnowledgeBuildStatus.RETRY_WAIT
    val isComplete: Boolean get() = state?.status == KnowledgeBuildStatus.COMPLETED && done == total && total > 0 && !hasIssue && state.sourceMissingChapters == 0
}

data class KnowledgeCenterUi(
    val books: List<KnowledgeCenterBook> = emptyList(),
) {
    val active = books.count { it.isActive }
    val completed = books.count { it.isComplete }
    val issues = books.count { it.hasIssue }
    val doneChapters = books.sumOf { it.done }
    val totalChapters = books.sumOf { it.total }
    val fraction: Float = if (totalChapters <= 0) 0f else (doneChapters.toFloat() / totalChapters).coerceIn(0f, 1f)
}

@HiltViewModel
class KnowledgeCenterViewModel @Inject constructor(
    bookDao: BookDao,
    stateDao: KnowledgeBuildStateDao,
    chapterRepository: ChapterRepository,
    private val scheduler: BookKnowledgeScheduler,
    private val p0Reconciler: KnowledgeP0Reconciler,
) : ViewModel() {
    init {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { p0Reconciler.reconcileAllPersisted() }
                .onFailure { android.util.Log.w("BookNext", "知识库 P0 批量对账失败", it) }
        }
    }

    val state: StateFlow<KnowledgeCenterUi> = combine(
        bookDao.observeAll(),
        stateDao.observeAllStates(),
        chapterRepository.observeCounts(),
    ) { books, states, counts ->
        val byBook = states.associateBy { it.bookId }
        val chapterCounts = counts.associate { it.bookId to it.count }
        KnowledgeCenterUi(
            books = books.map { book ->
                KnowledgeCenterBook(book, byBook[book.bookId], chapterCounts[book.bookId] ?: 0)
            }.sortedWith(
                compareByDescending<KnowledgeCenterBook> { it.isActive }
                    .thenByDescending { it.state?.updatedAt ?: it.book.lastReadAt },
            ),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), KnowledgeCenterUi())

    fun pauseAll() = scheduler.pauseAllByUser()
}

private enum class KnowledgeFilter(val label: String) {
    ALL("全部"),
    ACTIVE("进行中"),
    COMPLETE("已完成"),
    ISSUE("有问题"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KnowledgeCenterScreen(
    onBack: () -> Unit,
    onOpenBookKnowledge: (String) -> Unit,
    vm: KnowledgeCenterViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsState()
    var filter by rememberSaveable { mutableStateOf(KnowledgeFilter.ALL) }
    var acceptBookClick by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(250)
        acceptBookClick = true
    }
    val visible = state.books.filter {
        when (filter) {
            KnowledgeFilter.ALL -> true
            KnowledgeFilter.ACTIVE -> it.isActive
            KnowledgeFilter.COMPLETE -> it.isComplete
            KnowledgeFilter.ISSUE -> it.hasIssue
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("知识库中心", style = MaterialTheme.typography.headlineLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { pad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(
                start = AppUi.PagePadding,
                end = AppUi.PagePadding,
                top = 4.dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("整体进度", style = MaterialTheme.typography.labelLarge)
                                Text(
                                    "${state.active} 本进行中 · ${state.completed} 本已完成",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                            Text(
                                "${(state.fraction * 100).toInt()}%",
                                style = MaterialTheme.typography.headlineSmall,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { state.fraction },
                            modifier = Modifier.fillMaxWidth().height(6.dp),
                        )
                        Text(
                            "已完成 ${state.doneChapters}/${state.totalChapters} 章",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }

            item {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                ) {
                    KnowledgeFilter.entries.forEach { item ->
                        val count = when (item) {
                            KnowledgeFilter.ALL -> state.books.size
                            KnowledgeFilter.ACTIVE -> state.active
                            KnowledgeFilter.COMPLETE -> state.completed
                            KnowledgeFilter.ISSUE -> state.issues
                        }
                        FilterChip(
                            selected = filter == item,
                            onClick = { filter = item },
                            label = { Text("${item.label} $count") },
                        )
                    }
                }
            }

            if (visible.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Text(
                            "这个分类下还没有书籍。",
                            modifier = Modifier.fillMaxWidth().padding(20.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            items(visible, key = { it.book.bookId }) { item ->
                KnowledgeBookRow(item) {
                    if (acceptBookClick) onOpenBookKnowledge(item.book.bookId)
                }
            }

            if (state.active > 0) {
                item {
                    OutlinedButton(
                        onClick = vm::pauseAll,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    ) {
                        Text("暂停全部后台建库")
                    }
                }
            }
        }
    }
}

@Composable
private fun KnowledgeBookRow(
    item: KnowledgeCenterBook,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(17.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AsyncImage(
                model = item.book.coverPath?.let(::File),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.width(48.dp).height(66.dp).clip(RoundedCornerShape(7.dp)),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    item.book.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    buildString {
                        append(statusText(item))
                        if (item.total > 0) append(" · ${item.done}/${item.total} 章")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (item.hasIssue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (item.state?.activeModel?.isNotBlank() == true) {
                    Text(
                        item.state.activeModel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                LinearProgressIndicator(
                    progress = { item.fraction },
                    modifier = Modifier.fillMaxWidth().height(5.dp),
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "查看")
        }
    }
}

private fun statusText(item: KnowledgeCenterBook): String = when {
    item.state == null -> "未建立"
    item.isActive -> "正在整理"
    item.hasIssue -> "需要处理"
    item.isComplete -> "章节抽取完成"
    item.state.status == KnowledgeBuildStatus.PAUSED -> "已暂停"
    else -> "待继续"
}
