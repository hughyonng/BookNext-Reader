package com.booknext.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.booknext.app.ai.VectorModelOption
import com.booknext.app.ai.VectorModelState
import com.booknext.app.ui.common.AppSectionCard
import com.booknext.app.ui.common.AppSectionTitle

@Composable
fun VectorModelSection(vm: AiAssistantViewModel) {
    val enabled by vm.vectorEnabled.collectAsState()
    val autoIndex by vm.vectorAutoIndex.collectAsState()
    val selectedId by vm.vectorModelId.collectAsState()
    val contextTokens by vm.vectorContextTokens.collectAsState()
    val states by vm.vectorStates.collectAsState()
    val selected = vm.vectorModels.firstOrNull { it.id == selectedId } ?: vm.vectorModels.first()
    val selectedContext = contextTokens[selected.id] ?: selected.contextTokens
    val selectedState = states[selected.id] ?: VectorModelState.NotDownloaded
    val selectedReady = selectedState is VectorModelState.Ready

    Text(
        "向量检索",
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
    Text(
        "关键词检索继续负责原文和专名，向量模型负责换说法、语义相近的问题。"
            + "向量检索默认关闭；主动开启时推荐 BGE Small，BGE-M3 仅作实验模型。"
            + "本地 GGUF 和 sqlite-vec 已经接入，建索引可能较慢并消耗电量。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    AppSectionCard {
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("启用向量检索", style = MaterialTheme.typography.bodyLarge)
                Text(
                    if (selectedReady) {
                        "当前模型：${selected.label}（${selected.dimensions} 维）"
                    } else {
                        "先下载并选择一个本地模型"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = enabled && selectedReady,
                onCheckedChange = { vm.setVectorEnabled(it) },
                enabled = selectedReady,
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("导入后自动向量化", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "新导入或同步的书自动建立索引，默认关闭；首次建索引可能较慢并消耗电量。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = autoIndex,
                onCheckedChange = vm::setVectorAutoIndex,
                enabled = enabled && selectedReady,
            )
        }
    }

    AppSectionTitle("向量输入参数")
    Text(
        "输入上下文影响一段正文能被模型看到多少；输出是固定维度向量，不存在输出 token。"
            + "修改上下文后，旧向量会自动失效，需要重新建立这本书的向量索引。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(selected.label, style = MaterialTheme.typography.titleSmall)
            Text(
                "输出固定 ${selected.dimensions} 维",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("输入上下文", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "$selectedContext tokens · 范围 128～${selected.maxContextTokens}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = {
                        vm.setVectorContextTokens(selected, previousStep(selectedContext))
                    },
                    enabled = selectedContext > 128,
                ) { Text("−") }
                TextButton(
                    onClick = {
                        vm.setVectorContextTokens(selected, nextStep(selectedContext, selected.maxContextTokens))
                    },
                    enabled = selectedContext < selected.maxContextTokens,
                ) { Text("+") }
            }
            Text(
                contextNote(selected, selectedContext),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    AppSectionTitle("本地模型")
    Text(
        "GGUF 模型只保存在手机私有目录，不上传书籍，和离线翻译共用 llama.cpp 运行底座。"
            + "中文书籍优先 BGE Small；BGE-M3 效果更强但体积和内存占用明显更大。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    vm.vectorModels.forEach { model ->
        val state = states[model.id] ?: VectorModelState.NotDownloaded
        VectorModelCard(
            model = model,
            state = state,
            selected = model.id == selected.id,
            onUse = {
                vm.selectVectorModel(model)
                if (state !is VectorModelState.Ready) vm.startVectorDownload(model)
            },
            onPause = { vm.pauseVectorDownload(model) },
            onDelete = { vm.deleteVectorModel(model) },
        )
    }

    Text(
        "远程 embedding 服务和配置导入/导出会在混合检索接口稳定后接入。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
}

private fun previousStep(current: Int): Int = when {
    current > 4_096 -> 4_096
    current > 2_048 -> 2_048
    current > 1_024 -> 1_024
    current > 512 -> 512
    current > 256 -> 256
    else -> (current - 128).coerceAtLeast(128)
}

private fun nextStep(current: Int, max: Int): Int = when {
    current < 256 -> 256
    current < 512 -> 512
    current < 1_024 -> 1_024
    current < 2_048 -> 2_048
    current < 4_096 -> 4_096
    current < 8_192 -> 8_192
    else -> max
}.coerceAtMost(max)

private fun contextNote(model: VectorModelOption, context: Int): String = when {
    model.id == "bge-small-zh-v1.5" ->
        "该模型最大 512，无法像聊天模型一样扩到几千 token；正文会按这个模型的真实 tokenizer 生成安全子块。"
    model.id == "all-MiniLM-L6-v2" ->
        "该模型只有 256 token 窗口，适合英文短 passage，不建议用于中文长书检索。"
    context >= 2_048 ->
        "长上下文会增加内存和建索引时间；只有 passage 本身很长时才需要。"
    else ->
        "BGE-M3 支持更长上下文，但手机端默认 1024 足以容纳 V2 的 400～600 字 passage。"
}

@Composable
private fun VectorModelCard(
    model: VectorModelOption,
    state: VectorModelState,
    selected: Boolean,
    onUse: () -> Unit,
    onPause: () -> Unit,
    onDelete: () -> Unit,
) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        model.label + if (selected) " · 已选择" else "",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        "${model.dimensions} 维 · ${model.sizeText} · ${model.language}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (state is VectorModelState.Ready && selected) {
                    Text("使用中", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            Text(
                model.note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when (state) {
                VectorModelState.NotDownloaded -> {
                    Button(onClick = onUse) { Text("下载并使用") }
                }
                is VectorModelState.Downloading -> {
                    Text(state.stage, style = MaterialTheme.typography.bodySmall)
                    if (state.total > 0) {
                        LinearProgressIndicator(
                            progress = { (state.done.toFloat() / state.total).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(5.dp),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(5.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onPause) { Text("暂停") }
                        TextButton(onClick = onDelete) { Text("取消") }
                    }
                }
                is VectorModelState.Paused -> {
                    Text("已暂停，可继续下载", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onUse) { Text("继续下载") }
                        TextButton(onClick = onDelete) { Text("删除") }
                    }
                }
                VectorModelState.Ready -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!selected) {
                            Button(onClick = onUse) { Text("使用") }
                        }
                        TextButton(onClick = onDelete) { Text("删除") }
                    }
                }
                is VectorModelState.Failed -> {
                    Text(state.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onUse) { Text("重试") }
                        TextButton(onClick = onDelete) { Text("删除") }
                    }
                }
            }
        }
    }
}
