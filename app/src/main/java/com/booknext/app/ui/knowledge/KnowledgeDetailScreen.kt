package com.booknext.app.ui.knowledge

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.KnowledgeBuildMode
import com.booknext.app.ai.KnowledgeBuildPhase
import com.booknext.app.ai.KnowledgeLiveStatus
import com.booknext.app.ai.KnowledgeProgressFormat
import com.booknext.app.ai.KnowledgeVectorIndexAvailability
import com.booknext.app.ai.KnowledgeVectorIndexProgress
import com.booknext.app.data.local.db.KnowledgeBuildStatus
import com.booknext.app.data.local.db.KnowledgePauseReason
import com.booknext.app.data.local.db.KnowledgeRunEventEntity
import com.booknext.app.ui.ai.AiModelSelector
import com.booknext.app.ui.ai.KnowledgeBuildModeSelector
import com.booknext.app.ui.reader.KnowledgeReviewDialog
import java.io.File

private enum class KnowledgeDetailTab(val label: String) {
    OVERVIEW("概览"),
    COVERAGE("覆盖"),
    MODEL("模型"),
    CORRECTION("纠错"),
    HISTORY("记录"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KnowledgeDetailScreen(
    bookId: String,
    onBack: () -> Unit,
    vm: KnowledgeDetailViewModel = hiltViewModel(),
) {
    LaunchedEffect(bookId) { vm.open(bookId) }
    val book by vm.book.collectAsState()
    val chapters by vm.chapters.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val buildState by vm.buildState.collectAsState()
    val progressMap by vm.progress.collectAsState()
    val covered by vm.covered.collectAsState()
    val staleBlocks by vm.staleBlocks.collectAsState()
    val completedBlocks by vm.completedBlocks.collectAsState()
    val quality by vm.quality.collectAsState()
    val selection by vm.selection.collectAsState()
    val mode by vm.mode.collectAsState()
    val vectorAvailability by vm.vectorAvailability.collectAsState()
    val vectorProgress by vm.vectorProgress.collectAsState()
    val events by vm.events.collectAsState()
    val rebuilding by vm.rebuilding.collectAsState()
    val rebuildError by vm.rebuildError.collectAsState()
    val live by KnowledgeLiveStatus.state.collectAsState()
    var tab by rememberSaveable { mutableStateOf(KnowledgeDetailTab.OVERVIEW) }
    var reviewOpen by remember { mutableStateOf(false) }
    var startConfirm by remember { mutableStateOf(false) }
    var rebuildConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(covered.size) { vm.refreshQuality() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("知识库", style = MaterialTheme.typography.headlineLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { tab = KnowledgeDetailTab.MODEL }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "知识库设置")
                    }
                },
            )
        },
    ) { pad ->
        when {
            loading -> Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            book == null -> Box(Modifier.fillMaxSize().padding(pad).padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(error ?: "找不到这本书", color = MaterialTheme.colorScheme.error)
                    Button(onClick = onBack) { Text("返回知识库中心") }
                }
            }
            book != null -> Column(Modifier.fillMaxSize().padding(pad)) {
                BookHeader(book!!.title, book!!.author, book!!.coverPath)
                error?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
                TabRow(selectedTabIndex = tab.ordinal) {
                    KnowledgeDetailTab.entries.forEach { item ->
                        Tab(
                            selected = tab == item,
                            onClick = { tab = item },
                            text = { Text(item.label) },
                        )
                    }
                }
                val memory = progressMap[bookId]
                val total = if (chapters.isEmpty()) knowledgeBodyChapterTotal(buildState?.totalChapters, chapters.size)
                    else remember(chapters) { com.booknext.app.ai.ChapterSourcePolicy.select(chapters).indexableChapters.size }
                val done = covered.size
                val fraction = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)
                val running = buildState?.status == KnowledgeBuildStatus.RUNNING ||
                    memory?.phase == KnowledgeBuildPhase.CHAPTERS ||
                    memory?.phase == KnowledgeBuildPhase.LAYERS
                val currentIndex = buildState?.currentChapterIndex ?: memory?.currentChapterIndex ?: 0
                when (tab) {
                    KnowledgeDetailTab.OVERVIEW -> OverviewTab(
                        done = done,
                        total = total,
                        fraction = fraction,
                        running = running,
                        status = statusText(
                            buildState?.status,
                            done,
                            total,
                            buildState?.failedChapters ?: 0,
                        ),
                        currentIndex = currentIndex,
                        failedChapters = buildState?.failedChapters ?: 0,
                        sourceMissingChapters = buildState?.sourceMissingChapters ?: 0,
                        truncatedAttempts = quality.truncatedAttempts,
                        noParticipantEvents = quality.noParticipantEvents,
                        currentMode = memory?.buildMode ?: mode,
                        activeModel = buildState?.activeModel ?: memory?.activeModel.orEmpty(),
                        pauseReason = buildState?.pauseReason,
                        error = buildState?.lastError,
                        live = live?.stage,
                        completedBlocks = completedBlocks,
                        staleBlocks = staleBlocks,
                        canBuild = chapters.isNotEmpty(),
                        rebuilding = rebuilding,
                        rebuildError = rebuildError,
                        vectorAvailability = vectorAvailability,
                        vectorProgress = vectorProgress[bookId],
                        onBuildVector = vm::buildVectorIndex,
                        onCancelVector = vm::cancelVectorIndex,
                        onRebuild = { rebuildConfirm = true },
                        onToggle = {
                            if (running) {
                                vm.pause()
                            } else if (selection.source == AiSource.CLOUD) {
                                startConfirm = true
                            } else {
                                vm.confirm()
                            }
                        },
                    )
                    KnowledgeDetailTab.COVERAGE -> CoverageTab(
                        chapters = chapters,
                        covered = covered,
                        currentIndex = currentIndex,
                        completedBlocks = completedBlocks,
                        staleBlocks = staleBlocks,
                    )
                    KnowledgeDetailTab.MODEL -> ModelTab(vm, selection, mode)
                    KnowledgeDetailTab.CORRECTION -> CorrectionTab(
                        quality = quality,
                        onOpenReview = { reviewOpen = true },
                    )
                    KnowledgeDetailTab.HISTORY -> HistoryTab(events)
                }
            }
        }
    }

    if (reviewOpen) {
        KnowledgeReviewDialog(vm = vm, onDismiss = { reviewOpen = false; vm.refreshQuality() })
    }
    if (startConfirm) {
        val total = buildState?.totalChapters?.takeIf { it > 0 } ?: chapters.size
        val pending = (total - covered.size).coerceAtLeast(0)
        AlertDialog(
            onDismissRequest = { startConfirm = false },
            title = { Text("在线建立知识库") },
            text = {
                Text(
                    "将把本书未处理的 $pending 章正文发送给当前在线模型服务商。" +
                        "回答和检索仍只使用阅读进度范围内的知识。",
                )
            },
            confirmButton = {
                Button(onClick = {
                    startConfirm = false
                    vm.confirm()
                }) { Text("继续建立") }
            },
            dismissButton = {
                TextButton(onClick = { startConfirm = false }) { Text("取消") }
            },
        )
    }
    if (rebuildConfirm) {
        AlertDialog(
            onDismissRequest = { rebuildConfirm = false },
            title = { Text("重新建立知识库") },
            text = {
                Text(
                    "这会清除本书现有的人物、事件、关系、原文证据、检索索引和人工纠错，" +
                        "并从第 1 章开始重新整理。书籍文件、阅读进度、批注和书签都会保留。" +
                        "\n\n如果当前选择的是在线模型，重新建立时会把整本书正文发送给该服务商。",
                )
            },
            confirmButton = {
                Button(
                    enabled = !rebuilding,
                    onClick = {
                        rebuildConfirm = false
                        vm.rebuild()
                    },
                ) { Text("清除并重新建立") }
            },
            dismissButton = {
                TextButton(onClick = { rebuildConfirm = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun BookHeader(
    title: String,
    author: String,
    coverPath: String?,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = coverPath?.let(::File),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.width(42.dp).height(58.dp).clip(RoundedCornerShape(6.dp)),
        )
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (author.isNotBlank()) {
                Text(author, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun OverviewTab(
    done: Int,
    total: Int,
    fraction: Float,
    running: Boolean,
    status: String,
    currentIndex: Int,
    failedChapters: Int,
    sourceMissingChapters: Int,
    truncatedAttempts: Int,
    noParticipantEvents: Int,
    currentMode: KnowledgeBuildMode,
    activeModel: String,
    pauseReason: String?,
    error: String?,
    live: String?,
    completedBlocks: Int,
    staleBlocks: Int,
    canBuild: Boolean,
    rebuilding: Boolean,
    rebuildError: String?,
    vectorAvailability: KnowledgeVectorIndexAvailability,
    vectorProgress: KnowledgeVectorIndexProgress?,
    onBuildVector: () -> Unit,
    onCancelVector: () -> Unit,
    onRebuild: () -> Unit,
    onToggle: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("成品知识库", style = MaterialTheme.typography.labelLarge)
                        Text("$done / $total 章", style = MaterialTheme.typography.titleMedium)
                    }
                    Text("${(fraction * 100).toInt()}%", style = MaterialTheme.typography.headlineSmall)
                }
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().height(6.dp))
                Text(
                    buildString {
                        append(status)
                        if (failedChapters > 0) append(" · $failedChapters 章未完成")
                        if (sourceMissingChapters > 0) append(" · $sourceMissingChapters 章源缺失")
                        if (truncatedAttempts > 0) append(" · $truncatedAttempts 次截断")
                        if (noParticipantEvents > 0) append(" · $noParticipantEvents 个事件缺参与者")
                        append(" · 知识块 $completedBlocks 完成")
                        append(" · $staleBlocks 待复核")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.primaryContainer) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (running) "正在整理" else "建库任务", style = MaterialTheme.typography.labelLarge)
                        Text(
                            if (running) "第 ${currentIndex + 1} 章" else currentMode.label,
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    Button(
                        onClick = onToggle,
                        enabled = !rebuilding &&
                            (running || (canBuild && !(total > 0 && done >= total && !running))),
                    ) {
                        Text(if (running) "暂停" else if (done > 0) "继续建立" else "现在建立")
                    }
                }
                if (rebuilding) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text("正在清除旧知识库，随后从第 1 章重新建立", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (!rebuilding && total > 0 && done >= total && !running) {
                    OutlinedButton(
                        onClick = onRebuild,
                        enabled = !rebuilding,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (rebuilding) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(if (rebuilding) "正在清除旧知识库" else "重新建立")
                    }
                }
                Text(
                    listOf(currentMode.label, activeModel.ifBlank { "尚未选择模型" })
                        .joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                live?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                pauseReason?.let {
                    Text("暂停原因：${pauseText(it)}", style = MaterialTheme.typography.bodySmall)
                }
                error?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        KnowledgeProgressFormat.friendlyError(it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                rebuildError?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        KnowledgeVectorIndexCard(
            availability = vectorAvailability,
            progress = vectorProgress,
            knowledgeRunning = running,
            canBuild = canBuild,
            onBuild = onBuildVector,
            onCancel = onCancelVector,
        )
    }
}

@Composable
private fun CoverageTab(
    chapters: List<com.booknext.app.ai.BookChapter>,
    covered: Set<Int>,
    currentIndex: Int,
    completedBlocks: Int,
    staleBlocks: Int,
) {
    val blocks = remember(chapters) { chapters.chunked(10) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "覆盖地图 · $completedBlocks 块完成 · $staleBlocks 块待复核",
            style = MaterialTheme.typography.titleMedium,
        )
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                blocks.forEach { block ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                        repeat(10) { slot ->
                            val chapter = block.getOrNull(slot)
                            val color = when {
                                chapter == null -> Color.Transparent
                                chapter.index in covered -> MaterialTheme.colorScheme.primary
                                chapter.index == currentIndex -> MaterialTheme.colorScheme.secondary
                                else -> MaterialTheme.colorScheme.surfaceContainerHighest
                            }
                            Box(
                                Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(3.dp)).background(color),
                            )
                        }
                    }
                }
            }
        }
        Text(
            "每格代表一章；主色为已完成，次要色为当前章节，浅色为未完成。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ModelTab(
    vm: KnowledgeDetailViewModel,
    selection: com.booknext.app.ai.AiModelSelection,
    mode: KnowledgeBuildMode,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("建库方式", style = MaterialTheme.typography.titleMedium)
        KnowledgeBuildModeSelector(selection = mode, onSelect = vm::setMode)
        Text("建库模型", style = MaterialTheme.typography.titleMedium)
        AiModelSelector(
            selection = selection,
            onlineOptions = vm.onlineOptions(),
            localOptions = vm.localOptions(),
            onSelect = vm::setSelection,
        )
        Text(
            if (selection.source == AiSource.LOCAL) {
                "本机模型固定使用速度模式，逐章分步抽取后再合并。"
            } else if (mode == KnowledgeBuildMode.SPEED) {
                "速度模式适合在线小模型：每章分步调用，再合并去重。"
            } else {
                "效率模式适合 DeepSeek 等高能力模型，一次整批完成。"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CorrectionTab(
    quality: KnowledgeQualityCounts,
    onOpenReview: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(when (val issues = quality.integrityIssues) {
            null -> "关联和证据检查中"
            0 -> "未发现悬空关联或空引文"
            else -> "发现 $issues 项关联或证据异常，可在人物纠错中修复历史关联"
        }, style = MaterialTheme.typography.bodyMedium)
        Text("隔离歧义别名 ${quality.ambiguousAliases} 组 · 检索质量需另行验收",
            style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QualityStat("人物", quality.people, Modifier.weight(1f))
            QualityStat("地点", quality.places, Modifier.weight(1f))
            QualityStat("势力", quality.factions, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QualityStat("保留物品", quality.items, Modifier.weight(1f))
            QualityStat("过滤候选", quality.filteredItems, Modifier.weight(1f))
            QualityStat("事件", quality.events, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QualityStat("别名", quality.aliases, Modifier.weight(1f))
            QualityStat("疑似", quality.suspected, Modifier.weight(2f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QualityStat("未完成章节", quality.failedChapters, Modifier.weight(1f))
            QualityStat("源缺失", quality.sourceMissingChapters, Modifier.weight(1f))
            QualityStat("非正文", quality.nonBodyChapters, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QualityStat("无参与者事件", quality.noParticipantEvents, Modifier.weight(1f))
            QualityStat("待确认零事件", quality.zeroEventChapters, Modifier.weight(1f))
            QualityStat("截断调用", quality.truncatedAttempts, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QualityStat("部分结果", quality.partialAttempts, Modifier.weight(1f))
            QualityStat("无效尝试", quality.invalidAttempts, Modifier.weight(1f))
            Spacer(Modifier.weight(1f))
        }
        Text(
            "过滤候选只保留分类、原因和原文依据供审计，不进入书籍问答或默认知识列表。"
                + "源缺失、截断、部分结果和无参与者事件需要结合章节与 evidence 继续核对，"
                + "不能只看“已完成章节数”判断质量。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onOpenReview, modifier = Modifier.fillMaxWidth()) {
            Text("打开人物与知识纠错")
        }
    }
}

@Composable
private fun QualityStat(label: String, value: Int, modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(12.dp)) {
            Text("$value", style = MaterialTheme.typography.headlineSmall)
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun HistoryTab(events: List<KnowledgeRunEventEntity>) {
    if (events.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text("还没有运行记录", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(events, key = { it.id }) { event ->
            Surface(shape = RoundedCornerShape(13.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(eventTitle(event.eventType), style = MaterialTheme.typography.titleSmall)
                    Text(
                        KnowledgeProgressFormat.friendlyError(event.message.ifBlank { event.pauseReason.orEmpty() }),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun statusText(status: String?, done: Int, total: Int, failedChapters: Int): String = when {
    status == KnowledgeBuildStatus.RUNNING -> "建立中"
    status == KnowledgeBuildStatus.PAUSED -> "已暂停"
    status == KnowledgeBuildStatus.FAILED -> "整理失败"
    failedChapters > 0 -> "已整理，仍有章节未完成"
    total > 0 && done >= total -> "章节抽取完成"
    status == null -> "未建立"
    else -> "待继续"
}

private fun pauseText(reason: String): String = when (reason) {
    KnowledgePauseReason.USER -> "用户暂停"
    KnowledgePauseReason.BOOK_SWITCH -> "切换到另一本书"
    KnowledgePauseReason.MODEL_SWITCH -> "切换模型或模式"
    KnowledgePauseReason.INTERACTIVE -> "让路给即时问答"
    KnowledgePauseReason.APP_RESTART -> "应用上次被中断"
    else -> reason
}

private fun eventTitle(type: String): String = when (type) {
    "started" -> "开始建立"
    "resumed" -> "继续建立"
    "paused" -> "任务暂停"
    "failed" -> "任务失败"
    "completed" -> "建立完成"
    else -> type
}
