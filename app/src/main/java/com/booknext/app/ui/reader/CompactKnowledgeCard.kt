package com.booknext.app.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.KnowledgeBuildPhase
import com.booknext.app.data.local.db.KnowledgeBuildStatus

@Composable
internal fun CompactKnowledgeCard(
    vm: AiBookSessionViewModel,
    chapters: List<BookChapter>,
    onOpenKnowledge: (String) -> Unit,
) {
    val state by vm.knowledgeState.collectAsState()
    val covered by vm.v2CoveredChapterIndices.collectAsState()
    val progress by vm.knowledgeProgress.collectAsState()
    val bookId = vm.currentBookKey()
    val memory = progress[bookId]
    val total = state?.totalChapters?.takeIf { it > 0 } ?: chapters.size
    val done = covered.size
    val fraction = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)
    val running = state?.status == KnowledgeBuildStatus.RUNNING ||
        memory?.phase == KnowledgeBuildPhase.CHAPTERS ||
        memory?.phase == KnowledgeBuildPhase.LAYERS

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().clickable { onOpenKnowledge(bookId) },
    ) {
        Column(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("知识库", style = MaterialTheme.typography.titleSmall)
                    Text(
                        buildString {
                            append(if (running) "建立中" else if (total > 0 && done >= total) "已完成" else "查看详情")
                            if (total > 0) append(" · $done/$total 章")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text("${(fraction * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "打开知识库")
            }
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().height(5.dp),
            )
        }
    }
}
