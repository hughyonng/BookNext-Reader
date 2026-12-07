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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.KnowledgeBuildPhase
import com.booknext.app.ai.KnowledgeBuildProgressText
import com.booknext.app.ai.KnowledgeBatchPolicy
import com.booknext.app.data.local.db.KnowledgeRunEventEntity
import com.booknext.app.data.local.db.KnowledgeBuildStatus
import com.booknext.app.data.local.db.KnowledgePauseReason

@Composable
internal fun KnowledgeStatusCard(vm: AiBookSessionViewModel, chapters: List<BookChapter>) {
    val pending by vm.knowledgeOffer.collectAsState()
    val persisted by vm.knowledgeState.collectAsState()
    val events by vm.knowledgeEvents.collectAsState()
    val legacyCount by vm.legacyKnowledgeCount.collectAsState()
    val staleBlocks by vm.staleKnowledgeBlocks.collectAsState()
    val v2Covered by vm.v2CoveredChapters.collectAsState()
    val progressMap by vm.knowledgeProgress.collectAsState()
    val memory = progressMap[vm.currentBookKey()]
    var expanded by remember { mutableStateOf(false) }
    var reviewOpen by remember { mutableStateOf(false) }

    val total = persisted?.totalChapters?.takeIf { it > 0 } ?: memory?.totalChapters ?: 0
    val done = if (v2Covered >= 0) v2Covered else persisted?.doneChapters ?: memory?.doneChapters ?: 0
    val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    val status = persisted?.status
    val v2Finished = total > 0 && done >= total
    val currentChapter = (persisted?.currentChapterIndex ?: memory?.currentChapterIndex ?: 0) + 1
    val currentBlockStart = persisted?.currentBlockStart ?: ((currentChapter - 1) / 10 * 10)
    val currentBlockEnd = persisted?.currentBlockEnd ?: (currentBlockStart + 9).coerceAtMost((total - 1).coerceAtLeast(0))
    val currentBlockNumber = if (total > 0) currentBlockStart / 10 + 1 else 0
    val totalBlocks = persisted?.l1TotalBlocks?.takeIf { it > 0 }
        ?: memory?.l1TotalBlocks?.takeIf { it > 0 }
        ?: if (total > 0) (total + 9) / 10 else 0
    val doneBlocks = persisted?.l1DoneBlocks ?: memory?.l1DoneBlocks ?: 0
    val activeModel = persisted?.activeModel?.takeIf { it.isNotBlank() } ?: memory?.activeModel.orEmpty()
    val batchSize = memory?.batchSize?.takeIf { it > 0 }
        ?: KnowledgeBatchPolicy.sizeFor(activeModel)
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
                    Text("本书知识库", style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (total > 0 && status == KnowledgeBuildStatus.RUNNING) {
                            "建立中 · 块 $currentBlockNumber/$totalBlocks · 已覆盖 $done/$total 章"
                        } else if (total > 0) {
                            "$label · $done/$total 章"
                        } else {
                            label
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            if (pending != null) {
                Text(
                    "在线建库会发送未读章节；回答仍只使用已读范围。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (expanded) {
                val continuous = persisted?.continuousCoverageEnd ?: memory?.continuousCoverageEnd ?: -1
                if (status == KnowledgeBuildStatus.RUNNING) {
                    Text(
                        "当前处理：第 ${currentBlockStart + 1}–${currentBlockEnd + 1} 章 · 每批最多 $batchSize 章",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "全书记忆覆盖：$done/$total 章 · 知识块：$doneBlocks/$totalBlocks",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (activeModel.isNotBlank()) {
                        Text(
                            "当前模型：$activeModel",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        "当前批次返回前，覆盖章数不会增加；不是任务停住。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    buildString {
                        append("当前：第 ${((persisted?.currentChapterIndex ?: memory?.currentChapterIndex ?: 0) + 1)} 章")
                        if (continuous >= 0) append(" · 连续覆盖到第 ${continuous + 1} 章")
                        if ((persisted?.failedChapters ?: memory?.failedChapters ?: 0) > 0) {
                            append(" · ${persisted?.failedChapters ?: memory?.failedChapters} 章失败待重试")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                persisted?.pauseReason?.let {
                    Text("暂停原因：${pauseReasonText(it)}", style = MaterialTheme.typography.bodySmall)
                }
                persisted?.lastError?.takeIf { it.isNotBlank() }?.let {
                    Text("最近错误：$it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if ((persisted?.l1TotalBlocks ?: 0) > 0) {
                    Text(
                        "L1 地图：${persisted?.l1DoneBlocks ?: 0}/${persisted?.l1TotalBlocks} 块",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (staleBlocks > 0) {
                    Text(
                        "有 $staleBlocks 个知识块因人工纠正待复核",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                memory?.let {
                    if (it.phase != KnowledgeBuildPhase.IDLE) {
                        Text(
                            KnowledgeBuildProgressText.describe(it),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (pending != null) {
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
                    events.take(5).forEach { event ->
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
    val detail = event.message.ifBlank { event.pauseReason.orEmpty() }
    return "· $kind" + if (detail.isBlank()) "" else "：$detail"
}

private fun pauseReasonText(reason: String): String = when (reason) {
    KnowledgePauseReason.USER -> "用户暂停"
    KnowledgePauseReason.THERMAL -> "设备温度过高"
    KnowledgePauseReason.NETWORK -> "网络中断"
    KnowledgePauseReason.RATE_LIMIT -> "服务商限流"
    KnowledgePauseReason.CONTENT_FILTER -> "内容风控"
    KnowledgePauseReason.APP_RESTART -> "应用上次被中断"
    else -> reason
}
