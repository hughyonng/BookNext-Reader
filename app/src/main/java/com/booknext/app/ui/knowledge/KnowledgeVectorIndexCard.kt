package com.booknext.app.ui.knowledge

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.booknext.app.ai.KnowledgeVectorIndexAvailability
import com.booknext.app.ai.KnowledgeVectorIndexPhase
import com.booknext.app.ai.KnowledgeVectorIndexProgress

@Composable
internal fun KnowledgeVectorIndexCard(
    availability: KnowledgeVectorIndexAvailability,
    progress: KnowledgeVectorIndexProgress?,
    knowledgeRunning: Boolean,
    canBuild: Boolean,
    onBuild: () -> Unit,
    onCancel: () -> Unit,
) {
    val running = progress?.phase == KnowledgeVectorIndexPhase.RUNNING
    val failed = progress?.phase == KnowledgeVectorIndexPhase.FAILED
    val canStart = availability.usable && canBuild && !knowledgeRunning
    val status = when {
        running -> progress.message
        progress?.phase == KnowledgeVectorIndexPhase.DONE -> progress.message
        progress?.phase == KnowledgeVectorIndexPhase.CANCELLED -> progress.message
        failed -> progress.message
        knowledgeRunning -> "知识库建库完成后再补建向量索引。"
        !availability.enabled -> "向量检索当前关闭。请先到“设置 → AI 助手 → 向量”启用。"
        availability.model == null -> "请先在向量设置里选择一个本地模型。"
        !availability.modelReady -> "请先下载 ${availability.model.label}，下载完成后可在这里补建。"
        else -> "为这本已有成品书补齐原文段落和 ${availability.model.label} 向量，不重新调用在线模型。"
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("语义检索索引", style = MaterialTheme.typography.titleMedium)
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = if (failed) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            if (running) {
                if (progress.totalPassages > 0) {
                    LinearProgressIndicator(
                        progress = { progress.fraction },
                        modifier = Modifier.fillMaxWidth().height(6.dp),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(6.dp))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = if (running) onCancel else onBuild,
                    enabled = running || canStart,
                ) {
                    Text(
                        when {
                            running -> "停止"
                            progress?.phase == KnowledgeVectorIndexPhase.DONE -> "重建向量索引"
                            else -> "建立向量索引"
                        },
                    )
                }
            }
        }
    }
}
