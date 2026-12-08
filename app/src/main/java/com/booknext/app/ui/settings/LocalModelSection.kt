package com.booknext.app.ui.settings

import android.content.Context
import android.app.ActivityManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.ai.AiConfig
import com.booknext.app.ai.AiSettings
import com.booknext.app.ai.BookKnowledgeScheduler
import com.booknext.app.ai.KnowledgeTuning
import com.booknext.app.localai.LocalLlm
import com.booknext.app.localai.LocalModel
import com.booknext.app.localai.LocalModelManager
import com.booknext.app.localai.LocalModels
import com.booknext.app.localai.LocalBackend
import com.booknext.app.localai.LocalComputeMode
import com.booknext.app.localai.LocalStatus
import com.booknext.app.localai.QwenContextMode
import com.booknext.app.offline.ModelFormat
import com.booknext.app.offline.ModelState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class LocalModelViewModel @Inject constructor(
    @ApplicationContext ctx: Context,
    private val manager: LocalModelManager,
    private val settings: AiSettings,
    private val llm: LocalLlm,
    private val knowledge: BookKnowledgeScheduler,
) : ViewModel() {
    val config: StateFlow<AiConfig> = settings.config
    val status: StateFlow<LocalStatus> = llm.status
    val importer = ModelImporter(
        ctx, manager, ModelFormat.LITERTLM, viewModelScope,
        extraFormats = setOf(ModelFormat.GGUF),
    )
    private val _chosenId = MutableStateFlow(LocalModels.chosen(settings.localModelId).id)
    val chosenId: StateFlow<String> = _chosenId
    private val _computeMode = MutableStateFlow(settings.localComputeMode)
    val computeMode: StateFlow<LocalComputeMode> = _computeMode
    private val _qwenContextMode = MutableStateFlow(settings.qwenContextMode)
    val qwenContextMode: StateFlow<QwenContextMode> = _qwenContextMode

    fun state(m: LocalModel): StateFlow<ModelState> = manager.state(m)
    fun start(m: LocalModel) = manager.start(m)
    fun pause(m: LocalModel) = manager.pause(m)
    fun cancel(m: LocalModel) = manager.cancel(m)
    fun delete(m: LocalModel) = manager.delete(m)

    /** 改用这个模型（已下载好的）；换模型时先释放之前加载的 */
    fun choose(m: LocalModel) {
        if (m.id == _chosenId.value || !manager.isReady(m)) return
        knowledge.pauseForModelSwitch()
        _chosenId.value = m.id
        settings.localModelId = m.id
        llm.release()
    }

    /** 切换 Gemma 的处理器 / 显卡；切换后会释放旧后端，下一次使用时按新方式加载。 */
    fun setComputeMode(mode: LocalComputeMode) {
        if (mode == _computeMode.value) return
        settings.localComputeMode = mode
        if (mode == LocalComputeMode.FAST) settings.localGpuBroken = false
        _computeMode.value = mode
        llm.release()
    }

    /** 切换 Qwen 的上下文大小（A0 第②步摸底新增）；切换后释放旧的加载，下次用时按新大小重新加载。 */
    fun setQwenContextMode(mode: QwenContextMode) {
        if (mode == _qwenContextMode.value) return
        settings.qwenContextMode = mode
        _qwenContextMode.value = mode
        llm.release()
    }

    val totalMemory: Long by lazy {
        runCatching {
            val mi = ActivityManager.MemoryInfo()
            (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
            mi.totalMem
        }.getOrDefault(Long.MAX_VALUE)
    }

    private val _metered = MutableStateFlow(settings.localAllowMetered)
    val metered: StateFlow<Boolean> = _metered
    fun setMetered(v: Boolean) { settings.localAllowMetered = v; _metered.value = v }
    fun setKnowledgeTuning(value: KnowledgeTuning) = settings.setLocalKnowledgeTuning(value)
    fun resetKnowledgeTuning() = settings.resetLocalKnowledgeTuning()

    val gpuBroken: Boolean get() = settings.localGpuBroken
    fun retryGpu() {
        settings.localComputeMode = LocalComputeMode.FAST
        settings.localGpuBroken = false
        _computeMode.value = LocalComputeMode.FAST
        llm.retryGpu()
    }
}

/**
 * 我的 → 设置 → AI 助手 里的「本机模型（离线 AI）」一节（第 3 轮第 8 项）。
 * 第八批（11-27）去掉了「用本机模型（代替在线服务）」开关：这里只管选哪个模型、下载和删除，
 * 用不用离线 AI 在翻译、解读、AI 读书页面上的「AI 引擎」里选。
 */
@Composable
fun LocalModelSection(vm: LocalModelViewModel = hiltViewModel()) {
    val status by vm.status.collectAsState()
    val metered by vm.metered.collectAsState()
    val chosenId by vm.chosenId.collectAsState()
    val computeMode by vm.computeMode.collectAsState()
    val qwenContextMode by vm.qwenContextMode.collectAsState()
    val config by vm.config.collectAsState()
    val chosenModel = LocalModels.chosen(chosenId)
    val localContextTokens = LocalModels.effectiveContextTokens(chosenModel, qwenContextMode)
    var confirmDelete by remember { mutableStateOf<LocalModel?>(null) }
    var gpuTick by remember { mutableIntStateOf(0) }

    Text("本机模型（离线 AI）", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { contentDescription = "本机模型设置" })
    Text(
        "在手机上直接运行，不联网，文字不离开手机。首次加载需要几秒到十几秒。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

    LocalModels.ALL.forEach { m ->
        val st by vm.state(m).collectAsState()
        val block = LocalModels.deviceBlockReason(m, vm.totalMemory)
        val shown = if (block == null) m else m.copy(available = false, unavailableReason = block)
        ModelCardView(
            m = shown, st = st, descPrefix = "本机模型", usableHere = LocalModels.usable(shown),
            onStart = { vm.start(m) }, onPause = { vm.pause(m) }, onCancel = { vm.cancel(m) }, onDelete = { confirmDelete = m },
            chosen = chosenId == m.id, onChoose = { vm.choose(m) },
        )
        LocalModels.deviceWarning(m, vm.totalMemory)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
        }
    }

    if (chosenModel.backend == LocalBackend.LITERT_LM) {
        Text("Gemma 计算方式", style = MaterialTheme.typography.titleSmall)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            LocalComputeMode.entries.forEachIndexed { index, mode ->
                SegmentedButton(
                    selected = computeMode == mode,
                    onClick = { vm.setComputeMode(mode) },
                    shape = SegmentedButtonDefaults.itemShape(index, LocalComputeMode.entries.size),
                ) { Text(mode.label) }
            }
        }
    }

    if (chosenModel.backend == LocalBackend.LLAMA_CPP) {
        Text("Qwen 上下文大小", style = MaterialTheme.typography.titleSmall)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            QwenContextMode.entries.forEachIndexed { index, mode ->
                SegmentedButton(
                    selected = qwenContextMode == mode,
                    onClick = { vm.setQwenContextMode(mode) },
                    shape = SegmentedButtonDefaults.itemShape(index, QwenContextMode.entries.size),
                ) { Text(mode.label) }
            }
        }
    }

    KnowledgeTuningPanel(
        tuning = config.localKnowledgeTuning,
        onChange = vm::setKnowledgeTuning,
        onReset = vm::resetKnowledgeTuning,
        localContextTokens = localContextTokens,
    )

    // 显卡 / 处理器
    key(gpuTick) {
        val line = when {
            status.releasing -> "正在切换模型…"
            status.loading -> "正在加载本机模型…"
            chosenModel.backend == LocalBackend.LLAMA_CPP && status.loadedId == chosenId ->
                "已加载，使用 llama.cpp · 处理器"
            computeMode == LocalComputeMode.STABLE && status.onGpu == false -> "已加载，正在用处理器算（稳定）"
            computeMode == LocalComputeMode.FAST && vm.gpuBroken -> "上次显卡失败，目前用处理器；可再试显卡"
            computeMode == LocalComputeMode.FAST && status.onGpu == true -> "已加载，正在用显卡算（高速）"
            computeMode == LocalComputeMode.STABLE -> "稳定模式：使用处理器，界面更流畅"
            else -> "高速模式：使用显卡，首次加载可能短暂卡顿"
        }
        Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { contentDescription = "本机模型运行状态" })
        status.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary) }
        if (computeMode == LocalComputeMode.FAST && vm.gpuBroken && chosenModel.backend == LocalBackend.LITERT_LM) {
            TextButton(onClick = { vm.retryGpu(); gpuTick++ }) { Text("再试显卡") }
        }
    }

    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("允许用移动数据下载", style = MaterialTheme.typography.bodyMedium)
                Text("默认只在 Wi-Fi 下载，模型有 2.4～5.7 GB", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = metered, onCheckedChange = { vm.setMetered(it) }, modifier = Modifier.semantics { contentDescription = "本机模型允许用移动数据下载" })
        }
    }

    ModelImportPanel(vm.importer, "本机模型：自己下载模型")

    confirmDelete?.let { m ->
        AlertDialog(onDismissRequest = { confirmDelete = null },
            title = { Text("删除本机模型？") },
            text = { Text("删除后本机模型不能用，要用时再下载或导入（${m.sizeText}）。") },
            confirmButton = { TextButton(onClick = { vm.delete(m); confirmDelete = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } })
    }
}
