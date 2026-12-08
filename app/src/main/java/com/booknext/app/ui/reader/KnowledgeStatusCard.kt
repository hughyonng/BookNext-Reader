package com.booknext.app.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.KnowledgeBuildPhase
import com.booknext.app.ai.KnowledgeLiveStatus
import com.booknext.app.ai.KnowledgeBatchPlanner
import com.booknext.app.ai.KnowledgeBlockPlanner
import com.booknext.app.ai.KnowledgeBuildMode
import com.booknext.app.ai.KnowledgeProgressFormat
import com.booknext.app.data.local.db.KnowledgeRunEventEntity
import com.booknext.app.data.local.db.KnowledgeBuildStatus
import com.booknext.app.data.local.db.KnowledgePauseReason
import com.booknext.app.ui.ai.AiModelSelector
import com.booknext.app.ui.ai.KnowledgeBuildModeSelector
import kotlinx.coroutines.delay

@Composable
internal fun KnowledgeStatusCard(vm: AiBookSessionViewModel, chapters: List<BookChapter>) {
    val pending by vm.knowledgeOffer.collectAsState()
    val persistedState by vm.knowledgeState.collectAsState()
    val currentBookId = vm.currentBookKey()
    val persisted = persistedState?.takeIf { it.bookId == currentBookId }
    val events by vm.knowledgeEvents.collectAsState()
    val legacyCount by vm.legacyKnowledgeCount.collectAsState()
    val staleBlocks by vm.staleKnowledgeBlocks.collectAsState()
    val completedBlocks by vm.completedKnowledgeBlocks.collectAsState()
    val v2Covered by vm.v2CoveredChapters.collectAsState()
    val coveredIndices by vm.v2CoveredChapterIndices.collectAsState()
    val progressMap by vm.knowledgeProgress.collectAsState()
    val config by vm.config.collectAsState()
    val knowledgeSelection by vm.knowledgeSelection.collectAsState()
    val knowledgeBuildMode by vm.knowledgeBuildMode.collectAsState()
    val source = knowledgeSelection.source
    val multiPass = knowledgeBuildMode.usesMultiPass(source == AiSource.LOCAL)
    val liveStage by KnowledgeLiveStatus.state.collectAsState()
    var stageTick by remember(liveStage?.callId) {
        mutableLongStateOf(System.currentTimeMillis())
    }
    LaunchedEffect(liveStage?.callId) {
        while (liveStage != null) {
            stageTick = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val tuning = if (source == AiSource.LOCAL) {
        config.localKnowledgeTuning
    } else {
        config.knowledgeTuning
    }
    val memory = progressMap[vm.currentBookKey()]
    var expanded by remember { mutableStateOf(false) }
    var reviewOpen by remember { mutableStateOf(false) }

    val total = persisted?.totalChapters?.takeIf { it > 0 } ?: memory?.totalChapters ?: 0
    val done = if (v2Covered >= 0) coveredIndices.size else persisted?.doneChapters ?: memory?.doneChapters ?: 0
    val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    val status = persisted?.status
    val running = status == KnowledgeBuildStatus.RUNNING ||
        memory?.phase == KnowledgeBuildPhase.CHAPTERS ||
        memory?.phase == KnowledgeBuildPhase.LAYERS
    val v2Finished = total > 0 && done >= total
    val currentIndex = persisted?.currentChapterIndex ?: memory?.currentChapterIndex ?: 0
    val currentBuildMode = memory?.buildMode ?: knowledgeBuildMode
    val blockSize = if (running) {
        memory?.blockSize?.takeIf { it > 0 } ?: tuning.blockChapters
    } else {
        tuning.blockChapters
    }
    val currentBlockStart = if (running) {
        persisted?.currentBlockStart ?: (currentIndex / blockSize * blockSize)
    } else {
        currentIndex / blockSize * blockSize
    }
    val currentBlockEnd = if (running) {
        persisted?.currentBlockEnd
            ?: (currentBlockStart + blockSize - 1).coerceAtMost((total - 1).coerceAtLeast(0))
    } else {
        (currentBlockStart + blockSize - 1).coerceAtMost((total - 1).coerceAtLeast(0))
    }
    val totalBlocks = persisted?.l1TotalBlocks?.takeIf { it > 0 }
        ?: memory?.l1TotalBlocks?.takeIf { it > 0 }
        ?: if (total > 0) (total + blockSize - 1) / blockSize else 0
    val activeModel = persisted?.activeModel?.takeIf { it.isNotBlank() } ?: memory?.activeModel.orEmpty()
    val batchSize = if (running) {
        memory?.batchSize?.takeIf { it > 0 }
            ?: tuning.effectiveBatchChapters
    } else {
        tuning.effectiveBatchChapters
    }
    val batchInputChars = if (running) {
        memory?.batchInputChars?.takeIf { it > 0 }
            ?: KnowledgeBatchPlanner.inputCharBudget(tuning.inputCharLimit)
    } else {
        KnowledgeBatchPlanner.inputCharBudget(tuning.inputCharLimit)
    }
    val coverageText = KnowledgeProgressFormat.formatRanges(coveredIndices)
    val gaps = KnowledgeProgressFormat.gapsWithinSpan(coveredIndices)
    val gapText = KnowledgeProgressFormat.formatRanges(gaps)
    val currentBlockPlan = remember(chapters, blockSize, currentIndex) {
        KnowledgeBlockPlanner.blocks(chapters, blockSize)
            .firstOrNull { currentIndex in it.startChapterIndex..it.endChapterIndex }
    }
    val plannedBatches = remember(currentBlockPlan, coveredIndices, batchSize, batchInputChars, source) {
        val block = currentBlockPlan ?: return@remember emptyList()
        val pending = block.chapters.filter { it.index !in coveredIndices }
        if (multiPass) {
            pending.map(::listOf)
        } else {
            KnowledgeBatchPlanner.balancedBatches(
                chapters = pending,
                maxChapters = batchSize,
                maxInputChars = batchInputChars,
            )
        }
    }
    val plannedBatchText = if (multiPass) {
        if (plannedBatches.isEmpty()) "" else "逐章执行，每章 3 遍"
    } else {
        plannedBatches.joinToString(" → ") { batch ->
            KnowledgeProgressFormat.formatRanges(batch.map { it.index })
        }
    }
    val label = when {
        pending != null -> "等待确认"
        status == KnowledgeBuildStatus.RUNNING -> "建立中"
        status == KnowledgeBuildStatus.PAUSED -> "已暂停"
        status == KnowledgeBuildStatus.RETRY_WAIT -> "等待重试"
        status == KnowledgeBuildStatus.FAILED -> "整理失败"
        status == KnowledgeBuildStatus.COMPLETED && !v2Finished -> "新版知识未完成"
        status == KnowledgeBuildStatus.COMPLETED -> "已整理完成"
        status == KnowledgeBuildStatus.PENDING -> "待建立"
        memory != null && memory.phase != KnowledgeBuildPhase.IDLE && memory.phase != KnowledgeBuildPhase.DONE -> "建立中"
        legacyCount > 0 -> "旧版粗覆盖 · $legacyCount 章"
        else -> "未建立"
    }
    val primary = when {
        status == KnowledgeBuildStatus.RUNNING -> "暂停"
        pending != null -> "现在建立"
        status in setOf(KnowledgeBuildStatus.PAUSED, KnowledgeBuildStatus.FAILED, KnowledgeBuildStatus.RETRY_WAIT) -> "继续建立"
        status == KnowledgeBuildStatus.COMPLETED && !v2Finished -> "继续建立"
        status == KnowledgeBuildStatus.COMPLETED -> "已整理完成"
        legacyCount > 0 -> "升级知识库"
        chapters.isNotEmpty() &&
            (status == null || status == KnowledgeBuildStatus.PENDING) -> "现在建立"
        else -> null
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("知识库", style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (total > 0 && running) {
                            "建立中 · $done/$total 章 · 知识块 $completedBlocks/$totalBlocks"
                        } else if (total > 0) {
                            "$label · $done/$total 章 · 知识块 $completedBlocks/$totalBlocks"
                        } else {
                            label
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                primary?.let { text ->
                    TextButton(
                        enabled = text != "已整理完成",
                        onClick = {
                            when {
                                status == KnowledgeBuildStatus.RUNNING -> vm.pauseKnowledgeBuild()
                                pending != null || chapters.isNotEmpty() -> vm.confirmKnowledgeBuild(chapters)
                            }
                        },
                    ) { Text(text) }
                }
            }
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().height(5.dp),
            )
            if (running && total > 0) {
                Text(
                    if (multiPass) {
                        "正在处理：第 ${currentIndex + 1} 章 · 逐章三遍"
                    } else {
                        "正在请求：第 ${currentIndex + 1} 章起 · 本批最多 $batchSize 章"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                liveStage?.let { live ->
                    val elapsed = ((stageTick - live.startedAt).coerceAtLeast(0) / 1000)
                    Text(
                        "${live.stage} · 已等待 ${elapsed} 秒",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            if (pending != null && source == AiSource.CLOUD) {
                Text(
                    "在线建库会发送未读章节；回答仍只使用已读范围。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (primary == "现在建立" && source == AiSource.LOCAL) {
                Text(
                    "在本机建立知识库，不会把章节发送到网络。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                val continuous = persisted?.continuousCoverageEnd ?: memory?.continuousCoverageEnd ?: -1
                if (running) {
                    Text(
                        "当前范围：第 ${currentBlockStart + 1}–${currentBlockEnd + 1} 章",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else if (status == KnowledgeBuildStatus.PAUSED && total > 0) {
                    Text(
                        "暂停位置：第 ${currentIndex + 1} 章起的批次",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(
                    "已完成：$coverageText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (gaps.isNotEmpty()) {
                    Text(
                        "覆盖区间内缺口：$gapText",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    "知识块：$completedBlocks/$totalBlocks 完成 · $staleBlocks 待复核",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "块大小：每 $blockSize 章一块；当前块第 ${currentBlockStart + 1}–${currentBlockEnd + 1} 章",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (plannedBatchText.isNotBlank()) {
                    Text(
                        "当前块预计批次：$plannedBatchText",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (continuous >= 0) {
                    Text(
                        "从第 1 章起连续覆盖到第 ${continuous + 1} 章",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (activeModel.isNotBlank()) {
                    Text(
                        "当前任务：${currentBuildMode.label} · $activeModel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "建库方式",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                KnowledgeBuildModeSelector(
                    selection = knowledgeBuildMode,
                    onSelect = vm::setKnowledgeBuildMode,
                )
                Text(
                    "建库模型",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                AiModelSelector(
                    selection = knowledgeSelection,
                    onlineOptions = vm.onlineOptions(),
                    localOptions = vm.localOptions(),
                    onSelect = vm::setKnowledgeSelection,
                )
                Text(
                    "切换模型或模式会先暂停当前任务；点击“继续建立”后从已有进度接着处理。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (multiPass) {
                    Text(
                        if (source == AiSource.LOCAL) {
                            "本机模型按章分三遍：摘要与人物 → 地点、势力、物品与别名 → 原文事件；三遍齐全后才计入完成。"
                        } else {
                            "速度模式按章分三遍：摘要与人物 → 地点、势力、物品与别名 → 原文事件；三遍齐全后才计入完成。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (running) {
                    Text(
                        "本批返回后，覆盖区间才会更新。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                persisted?.pauseReason?.let {
                    Text("暂停原因：${pauseReasonText(it)}", style = MaterialTheme.typography.bodySmall)
                }
                persisted?.lastError?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        "最近异常：${KnowledgeProgressFormat.friendlyError(it)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (pending != null && source == AiSource.CLOUD) {
                    Text(
                        "在线建库会把未读章节发送给当前 AI 服务商；回答仍只使用已读范围。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = vm::dismissKnowledgeOffer) { Text("暂不建立") }
                    }
                }
                if (events.isNotEmpty()) {
                    Text(
                        "最近运行记录",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val latestRunStart = events.indexOfFirst {
                        it.eventType == "started" || it.eventType == "resumed"
                    }
                    val currentRunEvents = if (latestRunStart >= 0) {
                        events.take(latestRunStart + 1)
                    } else {
                        events
                    }
                    currentRunEvents.take(5).forEach { event ->
                        Text(
                            runEventText(event),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                TextButton(onClick = { reviewOpen = true }) {
                    Text("人物与知识纠错")
                }
            }
        }
    }
    if (reviewOpen) {
        KnowledgeReviewDialog(vm = vm, onDismiss = { reviewOpen = false })
    }
}

private fun runEventText(event: KnowledgeRunEventEntity): String {
    val kind = when (event.eventType) {
        "started" -> "开始"
        "resumed" -> "继续"
        "paused" -> "暂停"
        "failed" -> "失败"
        "completed" -> "完成"
        "legacy_backfilled" -> "旧知识回填"
        "correction_merged" -> "人工合并"
        "correction_split" -> "人工拆分"
        "correction_renamed" -> "人工改名"
        "correction_rejected_link" -> "拒绝疑似关联"
        "correction_marked_wrong" -> "标错停用"
        else -> event.eventType
    }
    val detail = KnowledgeProgressFormat.friendlyError(
        event.message.ifBlank { event.pauseReason.orEmpty() },
    )
    return "· $kind" + if (detail.isBlank()) "" else "：${detail.take(180)}"
}

private fun pauseReasonText(reason: String): String = when (reason) {
    KnowledgePauseReason.USER -> "用户暂停"
    KnowledgePauseReason.BOOK_SWITCH -> "切换到另一本书"
    KnowledgePauseReason.THERMAL -> "设备温度过高"
    KnowledgePauseReason.NETWORK -> "网络中断"
    KnowledgePauseReason.RATE_LIMIT -> "服务商限流"
    KnowledgePauseReason.CONTENT_FILTER -> "内容风控"
    KnowledgePauseReason.APP_RESTART -> "应用上次被中断"
    KnowledgePauseReason.MODEL_SWITCH -> "切换本机模型"
    KnowledgePauseReason.INTERACTIVE -> "让路给即时问答"
    else -> reason
}
