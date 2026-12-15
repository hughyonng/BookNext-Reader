package com.booknext.app.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.booknext.app.data.local.db.KnowledgeEntityType
import com.booknext.app.data.repository.KnowledgeReviewEntity
import kotlinx.coroutines.flow.StateFlow

private enum class ReviewTab { ENTITIES, ISSUES, SUSPECTED }

internal interface KnowledgeReviewActions {
    val knowledgeReviewState: StateFlow<KnowledgeReviewUiState>

    fun openKnowledgeReview()
    fun undoKnowledgeEdit() {}
    fun repairKnowledgeHistory() {}
    fun mergeKnowledgeEntities(sourceEntityId: String, targetEntityId: String)
    fun renameKnowledgeEntity(entityId: String, name: String)
    fun splitKnowledgeEntity(entityId: String, aliasText: String, newName: String)
    fun confirmKnowledgeParticipant(link: Long, person: String)
    fun rejectKnowledgeSuspected(linkId: Long)
    fun markKnowledgeIssueWrong(kind: String, id: String)
}

@Composable
internal fun KnowledgeReviewDialog(
    vm: KnowledgeReviewActions,
    onDismiss: () -> Unit,
) {
    val state by vm.knowledgeReviewState.collectAsState()
    var confirmingRepair by remember { mutableStateOf(false) }
    if (confirmingRepair) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirmingRepair = false },
        title = { Text("修复本书历史关联？") },
        text = { Text("核对全书人物与证据。不能确定的关联转入疑似列表，保留原事件，可撤销。") },
        confirmButton = { TextButton(onClick = { confirmingRepair = false; vm.repairKnowledgeHistory() }) { Text("修复") } },
        dismissButton = { TextButton(onClick = { confirmingRepair = false }) { Text("取消") } },
    )
    var tab by remember { mutableStateOf(ReviewTab.ENTITIES) }
    var renaming by remember { mutableStateOf<KnowledgeReviewEntity?>(null) }
    var splitting by remember { mutableStateOf<KnowledgeReviewEntity?>(null) }
    var splitAliasTarget by remember { mutableStateOf<Pair<KnowledgeReviewEntity, String>?>(null) }
    var participant by remember { mutableStateOf<Long?>(null) }
    var merging by remember { mutableStateOf<KnowledgeReviewEntity?>(null) }
    LaunchedEffect(Unit) { vm.openKnowledgeReview() }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.82f),
        ) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("知识与人物纠错", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "人物、别名、事实和事件均保留可追溯的原文证据",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = vm::undoKnowledgeEdit, enabled = !state.loading) { Text("撤销上次修改") }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReviewTab.entries.forEach { item ->
                        AssistChip(
                            onClick = { tab = item },
                            label = {
                                Text(
                                    when (item) {
                                        ReviewTab.ENTITIES -> "人物 ${state.data?.entities?.size ?: 0}"
                                        ReviewTab.ISSUES -> "待复核 ${state.data?.issues?.size ?: 0}"
                                        ReviewTab.SUSPECTED -> "疑似 ${state.data?.suspected?.size ?: 0}"
                                    },
                                )
                            },
                            enabled = tab == item || !state.loading,
                        )
                    }
                }
                TextButton(onClick = { confirmingRepair = true }, enabled = !state.loading) { Text("修复本书历史关联") }
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                if (state.loading) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.width(22.dp).height(22.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("正在读取知识记录…")
                    }
                }
                state.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                val data = state.data
                if (data != null) {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        when (tab) {
                            ReviewTab.ENTITIES -> items(data.entities, key = { it.id }) { entity ->
                                EntityReviewCard(
                                    entity = entity,
                                    onRename = { renaming = entity },
                                    onSplit = { splitting = entity },
                                    onMerge = { merging = entity },
                                )
                            }
                            ReviewTab.ISSUES -> {
                                if (data.issues.isEmpty()) {
                                    item { EmptyReviewText("没有推断、疑点或旧版粗知识需要复核。") }
                                }
                                items(data.issues, key = { it.kind + it.id }) { issue ->
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    ) {
                                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                            Text(issue.title, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                "第 ${issue.chapter + 1} 章 · ${issue.knowledgeType}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            if (issue.evidence.isNotBlank()) QuoteText(issue.evidence)
                                            TextButton(onClick = { vm.markKnowledgeIssueWrong(issue.kind, issue.id) }) {
                                                Text("标为错误并停用")
                                            }
                                        }
                                    }
                                }
                            }
                            ReviewTab.SUSPECTED -> {
                                if (data.suspected.isEmpty()) item { EmptyReviewText("没有待确认的疑似同一人。") }
                                items(data.suspected, key = { it.id }) { link ->
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    ) {
                                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                            Text("「${link.aliasText}」", style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                listOf(link.candidateName, link.suggestedName)
                                                    .filter { it.isNotBlank() }
                                                    .joinToString(" → ")
                                                    .ifBlank { "尚未确定候选实体" },
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                            if (link.evidence.isNotBlank()) QuoteText(link.evidence)
                                            if (link.historical && link.evidence.isNotBlank()) {
                                                TextButton(onClick = { participant = link.id }) { Text("指定本次事件的参与者") }
                                            }
                                            TextButton(onClick = { vm.rejectKnowledgeSuspected(link.id) }) {
                                                Text("不是同一人，拒绝关联")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    renaming?.let { entity ->
        NameDialog(
            title = "修改标准名",
            initial = entity.name,
            confirm = "保存",
            onDismiss = { renaming = null },
            onConfirm = { name ->
                renaming = null
                vm.renameKnowledgeEntity(entity.id, name)
            },
        )
    }
    splitting?.let { entity ->
        ChoiceDialog(
            title = "拆分出另一个实体",
            message = "选择要拆出去的别名或称谓。拆出后可在待复核中检查证据。",
            choices = entity.aliases.distinct(),
            onDismiss = { splitting = null },
            onChoose = { alias ->
                splitting = null
                splitAliasTarget = entity to alias
            },
        )
    }
    splitAliasTarget?.let { (entity, alias) ->
        NameDialog(
            title = "拆分后的标准名",
            initial = alias,
            confirm = "拆分",
            onDismiss = { splitAliasTarget = null },
            onConfirm = { name ->
                splitAliasTarget = null
                vm.splitKnowledgeEntity(entity.id, alias, name)
            },
        )
    }
    fun KnowledgeReviewEntity.choiceLabel() = "$name · 首见第${firstChapter + 1}节 · ${id.takeLast(8)}"
    participant?.let { link ->
        val people = state.data?.entities.orEmpty().filter { it.type == "PERSON" }
        ChoiceDialog("确认事件参与者", "只修改本次事件，不合并人物。", people.map { it.choiceLabel() },
            onDismiss = { participant = null }, onChoose = { selected ->
                participant = null
                people.singleOrNull { it.choiceLabel() == selected }?.let { vm.confirmKnowledgeParticipant(link, it.id) }
            })
    }
    merging?.let { source ->
        val candidates = state.data?.entities.orEmpty().filter { it.id != source.id && it.type == source.type }
        ChoiceDialog(
            title = "合并到",
            message = "把「${source.name}」的别名、章节提及和事件参与者并入另一个实体。",
            choices = candidates.map { it.choiceLabel() },
            onDismiss = { merging = null },
            onChoose = { targetName ->
                val target = candidates.singleOrNull { it.choiceLabel() == targetName }
                merging = null
                if (target != null) vm.mergeKnowledgeEntities(source.id, target.id)
            },
        )
    }
}

@Composable
private fun EntityReviewCard(
    entity: KnowledgeReviewEntity,
    onRename: () -> Unit,
    onSplit: () -> Unit,
    onMerge: () -> Unit,
) {
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(entity.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${entityTypeLabel(entity.type)} · 第 ${entity.firstChapter + 1}–${entity.lastChapter + 1} 章 · ${entity.mentionCount} 次提及",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (entity.lowTrust) {
                    Text("旧版粗记", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }
            if (entity.aliases.isNotEmpty()) {
                Text("称谓：${entity.aliases.joinToString("、")}", style = MaterialTheme.typography.bodySmall)
            }
            if (entity.evidenceQuote.isNotBlank()) QuoteText(entity.evidenceQuote)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onRename) { Text("改名") }
                TextButton(onClick = onSplit, enabled = entity.aliases.isNotEmpty()) { Text("拆分") }
                TextButton(onClick = onMerge) { Text("合并") }
            }
        }
    }
}

@Composable
private fun QuoteText(text: String) {
    Text(
        "原文：$text",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun EmptyReviewText(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun NameDialog(
    title: String,
    initial: String,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = value, onValueChange = { value = it }, singleLine = true) },
        confirmButton = {
            FilledTonalButton(enabled = value.isNotBlank(), onClick = { onConfirm(value.trim()) }) {
                Text(confirm)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun ChoiceDialog(
    title: String,
    message: String,
    choices: List<String>,
    onDismiss: () -> Unit,
    onChoose: (String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(message, style = MaterialTheme.typography.bodySmall)
                if (choices.isEmpty()) Text("没有可选项目", color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(
                    modifier = Modifier.heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(choices) { choice ->
                        OutlinedButton(onClick = { onChoose(choice) }, modifier = Modifier.fillMaxWidth()) {
                            Text(choice)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun entityTypeLabel(type: String): String = when (type) {
    KnowledgeEntityType.PERSON.name -> "人物"
    KnowledgeEntityType.PLACE.name -> "地点"
    KnowledgeEntityType.FACTION.name -> "势力"
    KnowledgeEntityType.ITEM.name -> "物品"
    else -> type
}
