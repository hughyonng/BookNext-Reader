package com.booknext.app.ui.settings

import android.net.Uri
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.ai.AiCache
import com.booknext.app.ai.AiClient
import com.booknext.app.ai.AiConfig
import com.booknext.app.ai.AiInstruction
import com.booknext.app.ai.AiInstructionStore
import com.booknext.app.ai.AiInstructions
import com.booknext.app.ai.AiModelSelection
import com.booknext.app.ai.ExplainDepth
import com.booknext.app.ai.KnowledgeBuildMode
import com.booknext.app.ai.KnowledgeTuning
import com.booknext.app.ai.AiProvider
import com.booknext.app.ai.AiProviders
import com.booknext.app.ai.AiSettings
import com.booknext.app.ai.AiSurface
import com.booknext.app.ai.AiThinkingMode
import com.booknext.app.ai.BookKnowledgeScheduler
import com.booknext.app.ai.VectorModelOption
import com.booknext.app.ai.VectorModelState
import com.booknext.app.ai.VectorModelStore
import com.booknext.app.ai.VectorModels
import com.booknext.app.ai.VectorSettings
import com.booknext.app.ui.ai.AiModelSelector
import com.booknext.app.ui.ai.KnowledgeBuildModeSelector
import com.booknext.app.ui.common.AppUi
import com.booknext.app.ui.reader.openUrl
import com.booknext.app.voice.MeloTtsModelManager
import com.booknext.app.voice.MeloTtsPreferences
import com.booknext.app.voice.MeloTtsState
import com.booknext.app.voice.OfflineAsrModel
import com.booknext.app.voice.OfflineAsrPreferences
import com.booknext.app.voice.OfflineTtsModel
import com.booknext.app.voice.SenseVoiceModelManager
import com.booknext.app.voice.SenseVoiceModelState
import com.booknext.app.voice.SenseVoiceRecognizer
import com.booknext.app.voice.FireRedAsrRecognizer
import com.booknext.app.voice.TtsVoicePreviewPlayer
import com.booknext.app.voice.VoiceModelDownloadManager
import com.booknext.app.voice.VoiceModelDownloadState
import com.booknext.app.voice.VoiceModelId
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AiAssistantViewModel @Inject constructor(
    private val settings: AiSettings,
    private val client: AiClient,
    private val cache: AiCache,
    private val instructionStore: AiInstructionStore,
    private val knowledge: BookKnowledgeScheduler,
    private val vectorSettings: VectorSettings,
    private val vectorStore: VectorModelStore,
    private val neuralTtsModels: MeloTtsModelManager,
    private val neuralTtsPrefs: MeloTtsPreferences,
    private val asrPrefs: OfflineAsrPreferences,
    private val senseVoiceModels: SenseVoiceModelManager,
    private val senseVoiceRecognizer: SenseVoiceRecognizer,
    private val fireRedAsrRecognizer: FireRedAsrRecognizer,
    private val voiceModelDownloads: VoiceModelDownloadManager,
    private val ttsVoicePreview: TtsVoicePreviewPlayer,
) : ViewModel() {
    val config: StateFlow<AiConfig> = settings.config
    /** 解读面板里的指令（内置 + 自建） */
    val instructions: StateFlow<List<AiInstruction>> = instructionStore.list
    private val _depth = MutableStateFlow(ExplainDepth.of(settings.explainDepth))
    val depth: StateFlow<ExplainDepth> = _depth
    fun setDepth(d: ExplainDepth) { settings.explainDepth = d.key; _depth.value = d }

    /** 保存一条指令（id 为 null 是新建）；有问题返回中文说明，成功返回 null */
    fun saveInstruction(id: String?, name: String, prompt: String): String? {
        val list = instructionStore.list.value
        AiInstructions.validate(name, prompt, list, id)?.let { return it }
        instructionStore.save(AiInstructions.upsert(list, id, name, prompt))
        return null
    }
    fun deleteInstruction(id: String) = instructionStore.save(AiInstructions.remove(instructionStore.list.value, id))
    fun moveInstruction(from: Int, to: Int) = instructionStore.save(AiInstructions.move(instructionStore.list.value, from, to))
    fun restoreBuiltins() = instructionStore.save(AiInstructions.restoreBuiltins(instructionStore.list.value))
    private val _status = MutableStateFlow<Pair<Boolean, String>?>(null)
    /** 测试结果：成功 / 失败 + 中文说明 */
    val status: StateFlow<Pair<Boolean, String>?> = _status
    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing
    private val _models = MutableStateFlow<List<String>>(emptyList())
    val models: StateFlow<List<String>> = _models
    private val _cacheCount = MutableStateFlow(0)
    val cacheCount: StateFlow<Int> = _cacheCount
    private val _knowledgeSelection = MutableStateFlow(settings.modelSelection(AiSurface.KNOWLEDGE))
    val knowledgeSelection: StateFlow<AiModelSelection> = _knowledgeSelection
    private val _knowledgeBuildMode = MutableStateFlow(settings.knowledgeBuildMode())
    val knowledgeBuildMode: StateFlow<KnowledgeBuildMode> = _knowledgeBuildMode
    val vectorEnabled: StateFlow<Boolean> = vectorSettings.enabled
    val vectorAutoIndex: StateFlow<Boolean> = vectorSettings.autoIndex
    val vectorModelId: StateFlow<String> = vectorSettings.modelId
    val vectorContextTokens: StateFlow<Map<String, Int>> = vectorSettings.contextTokens
    val vectorStates: StateFlow<Map<String, VectorModelState>> = vectorStore.state
    val vectorModels: List<VectorModelOption> = VectorModels.ALL
    val neuralTtsState: StateFlow<MeloTtsState> = neuralTtsModels.state
    val ttsUseNeural: StateFlow<Boolean> = neuralTtsPrefs.enabled
    val selectedTtsModel: StateFlow<OfflineTtsModel> = neuralTtsPrefs.selected
    val ttsSpeakers: StateFlow<Map<OfflineTtsModel, Int>> = neuralTtsPrefs.speakers
    val selectedAsrModel: StateFlow<OfflineAsrModel> = asrPrefs.selected
    val senseVoiceState: StateFlow<SenseVoiceModelState> = senseVoiceModels.state
    val voiceModelStates: StateFlow<Map<VoiceModelId, VoiceModelDownloadState>> =
        voiceModelDownloads.states

    fun downloadNeuralTts() = neuralTtsModels.download()
    fun deleteNeuralTts() {
        neuralTtsPrefs.setEnabled(false)
        neuralTtsModels.delete()
    }
    fun setTtsUseNeural(value: Boolean) {
        val enabled = value && when (neuralTtsPrefs.selected.value) {
            OfflineTtsModel.MELO -> neuralTtsModels.isReady()
            OfflineTtsModel.AISHELL3 ->
                voiceModelDownloads.isReady(VoiceModelId.AISHELL3_TTS)
            OfflineTtsModel.KOKORO ->
                voiceModelDownloads.isReady(VoiceModelId.KOKORO_TTS)
            OfflineTtsModel.QWEN3_06B_Q8 ->
                voiceModelDownloads.isReady(VoiceModelId.QWEN3_TTS_06B_Q8)
            OfflineTtsModel.QWEN3_17B_Q4 ->
                voiceModelDownloads.isReady(VoiceModelId.QWEN3_TTS_17B_Q4)
        }
        neuralTtsPrefs.setEnabled(enabled)
    }
    fun selectTtsModel(model: OfflineTtsModel) {
        val ready = when (model) {
            OfflineTtsModel.MELO -> neuralTtsModels.isReady()
            OfflineTtsModel.AISHELL3 ->
                voiceModelDownloads.isReady(VoiceModelId.AISHELL3_TTS)
            OfflineTtsModel.KOKORO ->
                voiceModelDownloads.isReady(VoiceModelId.KOKORO_TTS)
            OfflineTtsModel.QWEN3_06B_Q8 ->
                voiceModelDownloads.isReady(VoiceModelId.QWEN3_TTS_06B_Q8)
            OfflineTtsModel.QWEN3_17B_Q4 ->
                voiceModelDownloads.isReady(VoiceModelId.QWEN3_TTS_17B_Q4)
        }
        if (ready) neuralTtsPrefs.select(model)
    }
    fun selectTtsSpeaker(model: OfflineTtsModel, speakerId: Int) =
        neuralTtsPrefs.setSpeaker(model, speakerId)
    fun previewTtsVoice(model: OfflineTtsModel, speakerId: Int) =
        ttsVoicePreview.preview(model, speakerId)
    fun downloadSenseVoice() = senseVoiceModels.download()
    fun deleteSenseVoice() {
        senseVoiceRecognizer.close()
        senseVoiceModels.delete()
    }
    fun downloadVoiceModel(id: VoiceModelId) = voiceModelDownloads.download(id)
    fun selectAsrModel(model: OfflineAsrModel) {
        asrPrefs.select(model)
    }
    fun deleteVoiceModel(id: VoiceModelId) {
        if (id == VoiceModelId.FIRERED_ASR) {
            fireRedAsrRecognizer.close()
        }
        val selected = neuralTtsPrefs.selected.value
        if (
            (id == VoiceModelId.AISHELL3_TTS && selected == OfflineTtsModel.AISHELL3) ||
            (id == VoiceModelId.KOKORO_TTS && selected == OfflineTtsModel.KOKORO) ||
            (id == VoiceModelId.QWEN3_TTS_06B_Q8 &&
                selected == OfflineTtsModel.QWEN3_06B_Q8) ||
            (id == VoiceModelId.QWEN3_TTS_17B_Q4 &&
                selected == OfflineTtsModel.QWEN3_17B_Q4)
        ) {
            neuralTtsPrefs.setEnabled(false)
        }
        voiceModelDownloads.delete(id)
    }
    fun importKokoroArchive(uri: Uri) =
        voiceModelDownloads.importArchive(VoiceModelId.KOKORO_TTS, uri)

    fun keyOf(p: AiProvider): String = settings.key(p.id)

    /** 新增的自定义服务卡片（原来「自定义」只有一个槛位，现在能一直加） */
    val customProviders: StateFlow<List<AiProvider>> = settings.customProviders

    /** 新增一个自定义服务：填好的数据先存起来并自动选中它，Key 单独存一次 */
    fun addCustom(name: String, base: String, model: String, key: String): AiProvider {
        val p = settings.addCustomProvider(name, base, model)
        if (key.isNotBlank()) settings.saveKey(key)
        return p
    }
    fun removeCustom(id: String) = settings.removeCustomProvider(id)

    fun select(p: AiProvider) { settings.selectProvider(p); _status.value = null; _models.value = emptyList() }
    fun saveFields(base: String, model: String, tmodel: String) = settings.save(base, model, tmodel)
    fun saveKey(k: String) = settings.saveKey(k)
    fun setDetail(v: String) = settings.setDetail(v)
    fun setCustom(v: String) = settings.setCustomPrompt(v)
    fun setKnowledgeTuning(value: KnowledgeTuning) = settings.setKnowledgeTuning(value)
    fun resetKnowledgeTuning() = settings.resetKnowledgeTuning()
    fun setThinkingMode(value: AiThinkingMode) = settings.setThinkingMode(value)
    fun setThinkingBody(mode: AiThinkingMode, body: String) = settings.setThinkingBody(mode, body)
    fun resetThinkingSettings() = settings.resetThinkingSettings()
    fun setKnowledgeSelection(value: AiModelSelection) {
        if (_knowledgeSelection.value == value) return
        knowledge.pauseForModelSwitch()
        settings.setModelSelection(AiSurface.KNOWLEDGE, value)
        _knowledgeSelection.value = value
    }
    fun setKnowledgeBuildMode(value: KnowledgeBuildMode) {
        if (_knowledgeBuildMode.value == value) return
        knowledge.pauseForModelSwitch()
        settings.setKnowledgeBuildMode(value)
        _knowledgeBuildMode.value = value
    }
    fun setVectorEnabled(value: Boolean) = vectorSettings.setEnabled(value)
    fun setVectorAutoIndex(value: Boolean) = vectorSettings.setAutoIndex(value)
    fun selectVectorModel(value: VectorModelOption) = vectorSettings.selectModel(value)
    fun setVectorContextTokens(model: VectorModelOption, value: Int) =
        vectorSettings.setContextTokens(model, value)
    fun startVectorDownload(value: VectorModelOption) = vectorStore.start(value)
    fun pauseVectorDownload(value: VectorModelOption) = vectorStore.pause(value)
    fun deleteVectorModel(value: VectorModelOption) = vectorStore.delete(value)
    fun onlineOptions() = settings.onlineModelOptions()
    fun localOptions() = settings.localModelOptions()

    fun test(base: String, key: String, model: String, tmodel: String) {
        settings.save(base, model, tmodel)
        if (key != settings.key()) settings.saveKey(key)
        val cfg = settings.config.value
        if (cfg.provider.needsKey && key.isBlank()) { _status.value = false to "还没有填 API Key：点「去哪里获取」申请一个，复制后粘贴到这里"; return }
        _testing.value = true
        viewModelScope.launch {
            val r = client.test(
                AiClient.Target(
                    cfg.baseUrl,
                    key,
                    cfg.model,
                    cfg.effectiveThinkingBody,
                ),
            )
            settings.setConnected(r.ok)
            _status.value = r.ok to r.message
            if (r.models.isNotEmpty()) _models.value = r.models
            _testing.value = false
        }
    }

    fun loadModels(base: String, key: String) {
        viewModelScope.launch {
            val r = runCatching { client.models(AiClient.Target(base, key, "")) }
            r.onSuccess { list -> _models.value = list; if (list.isEmpty()) _status.value = false to "这个服务不支持列出模型，请手动输入模型名" }
            r.onFailure { _status.value = false to com.booknext.app.ai.AiErrors.fromException(it) }
        }
    }

    fun refreshCache() { viewModelScope.launch { _cacheCount.value = cache.count() } }
    fun clearCache(done: () -> Unit) { viewModelScope.launch { cache.clear(); _cacheCount.value = 0; done() } }
}

private enum class AiSettingsTab(val label: String) {
    ONLINE("在线 AI"),
    LOCAL("本机模型"),
    VOICE("语音模型"),
    KNOWLEDGE("知识库"),
    VECTOR("向量"),
    TRANSLATE("翻译"),
    INSTRUCTIONS("解读指令"),
}

/** 我的 → 设置 → AI 助手：在线 AI、本机模型、语音模型、知识库等页签。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AiAssistantScreen(onBack: () -> Unit, vm: AiAssistantViewModel = hiltViewModel()) {
    var tab by rememberSaveable { mutableStateOf(AiSettingsTab.ONLINE) }
    val pageScroll = rememberScrollState()
    LaunchedEffect(tab) { pageScroll.scrollTo(0) }
    val cfg by vm.config.collectAsState()
    val status by vm.status.collectAsState()
    val testing by vm.testing.collectAsState()
    val models by vm.models.collectAsState()
    val cacheCount by vm.cacheCount.collectAsState()
    val instructions by vm.instructions.collectAsState()
    val depth by vm.depth.collectAsState()
    val customProviders by vm.customProviders.collectAsState()
    val knowledgeSelection by vm.knowledgeSelection.collectAsState()
    val knowledgeBuildMode by vm.knowledgeBuildMode.collectAsState()
    val neuralTtsState by vm.neuralTtsState.collectAsState()
    val ttsUseNeural by vm.ttsUseNeural.collectAsState()
    val selectedTtsModel by vm.selectedTtsModel.collectAsState()
    val ttsSpeakers by vm.ttsSpeakers.collectAsState()
    val selectedAsrModel by vm.selectedAsrModel.collectAsState()
    val senseVoiceState by vm.senseVoiceState.collectAsState()
    val voiceModelStates by vm.voiceModelStates.collectAsState()
    // 正在编辑的指令：null = 没在编辑；id 为 null = 新建
    var editing by remember { mutableStateOf<Pair<String?, Pair<String, String>>?>(null) }
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { vm.refreshCache() }

    // 每个服务各记各的：切换卡片时把这个服务记住的值填进来
    var base by remember(cfg.provider.id) { mutableStateOf(cfg.baseUrl) }
    var model by remember(cfg.provider.id) { mutableStateOf(cfg.model) }
    var tmodel by remember(cfg.provider.id) { mutableStateOf(cfg.translateModel) }
    var key by remember(cfg.provider.id) { mutableStateOf(vm.keyOf(cfg.provider)) }
    var showKey by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }
    // 新增自定义服务的对话框（点「自定义服务」卡片打开，和「正在选中哪个服务」完全分开）
    var addingCustom by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf(cfg.customPrompt) }
    val p = cfg.provider

    Scaffold(topBar = {
        TopAppBar(title = { Text("AI 助手", style = MaterialTheme.typography.headlineLarge) }, navigationIcon = {
            IconButton(onClick = { vm.saveFields(base, model, tmodel); onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
        })
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            AiSettingsTabs(tab) { tab = it }
            when (tab) {
                AiSettingsTab.ONLINE -> Column(
                    Modifier.weight(1f).verticalScroll(pageScroll)
                        .padding(horizontal = AppUi.PagePadding, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
            Text(
                "连接你自己的 AI 服务，翻译和解读时使用。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("选择服务", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            val choices: List<AiProvider?> =
                (AiProviders.ALL.filter { it.id != AiProviders.CUSTOM.id || it.id == p.id } + customProviders) + null
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                choices.chunked(3).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        row.forEach { provider ->
                            val selected = provider?.id == p.id
                            val providerName = provider?.name
                                ?.replace("（电脑上的模型）", "（电脑）")
                                ?.replace("自定义服务", "自定义")
                            OutlinedCard(
                                onClick = {
                                    if (provider == null) addingCustom = true
                                    else {
                                        vm.saveFields(base, model, tmodel)
                                        vm.select(provider)
                                    }
                                },
                                border = BorderStroke(
                                    if (selected) 2.dp else 1.dp,
                                    if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outlineVariant,
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 44.dp)
                                    .semantics {
                                        contentDescription = if (provider == null) {
                                            "新增自定义服务"
                                        } else {
                                            providerName + if (selected) "（已选）" else ""
                                        }
                                    },
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 42.dp)
                                        .padding(horizontal = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    if (provider == null) {
                                        Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(3.dp))
                                        Text("自定义服务", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                    } else {
                                        Text(
                                            providerName.orEmpty(),
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 2,
                                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        )
                                        if (selected) {
                                            Spacer(Modifier.width(4.dp))
                                            Icon(
                                                Icons.Default.Check,
                                                null,
                                                Modifier.size(15.dp),
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            if (p.hint.isNotBlank()) Text(p.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (p.needsKey) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("API Key", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                    if (p.keyUrl.isNotBlank()) TextButton(onClick = { openUrl(ctx, p.keyUrl) }) { Text("去哪里获取 ↗") }
                }
                OutlinedTextField(
                    value = key, onValueChange = { key = it.trim(); vm.saveKey(key) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Start),
                    placeholder = { Text("粘贴 API Key") },
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        Row {
                            IconButton(onClick = { showKey = !showKey }) { Icon(if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = "显示或隐藏 Key") }
                            IconButton(onClick = {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim()?.let { key = it; vm.saveKey(it) }
                            }) { Icon(Icons.Default.ContentPaste, contentDescription = "粘贴") }
                        }
                    },
                )
            }
            Text(p.modelLabel, style = MaterialTheme.typography.labelLarge)
            Box {
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it.trim(); vm.saveFields(base, model, tmodel) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Start),
                    placeholder = { Text(if (p.id == "doubao") "ep- 开头的接入点 ID" else "模型名") },
                    supportingText = { Text("连接后自动列出可用的${p.modelLabel}，也可以手动输入") },
                    trailingIcon = {
                        IconButton(onClick = { if (models.isEmpty()) vm.loadModels(base, key) else modelMenu = true }) {
                            Icon(Icons.Default.ArrowDropDown, contentDescription = "选择${p.modelLabel}")
                        }
                    },
                )
                DropdownMenu(expanded = modelMenu && models.isNotEmpty(), onDismissRequest = { modelMenu = false }) {
                    models.take(80).forEach { m -> DropdownMenuItem(text = { Text(m) }, onClick = { model = m; modelMenu = false; vm.saveFields(base, m, tmodel) }) }
                }
            }
            LaunchedEffect(models) { if (models.isNotEmpty() && model.isBlank()) { model = models.first(); vm.saveFields(base, model, tmodel) } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { vm.test(base, key, model, tmodel) }, enabled = !testing) { Text(if (testing) "正在连接…" else "连接并测试") }
                Spacer(Modifier.width(12.dp))
                val s = status
                when {
                    s != null -> Text((if (s.first) "● " else "") + s.second, style = MaterialTheme.typography.bodySmall,
                        color = if (s.first) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    cfg.connected -> Text("● 已连接", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            Text(
                "API Key 仅加密保存在本机，不上传、不进入备份。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (customProviders.any { it.id == p.id }) {
                TextButton(
                    onClick = { vm.removeCustom(p.id) },
                    modifier = Modifier.align(Alignment.End),
                ) { Text("删除这个自定义服务", color = MaterialTheme.colorScheme.error) }
            }
                }
            }

            HorizontalDivider()
            Row(Modifier.fillMaxWidth().clickable { advanced = !advanced }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("高级", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "接口地址、翻译用的模型",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(if (advanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = if (advanced) "收起高级选项" else "展开高级选项")
            }
            if (advanced) {
                OutlinedTextField(value = base, onValueChange = { base = it.trim(); vm.saveFields(base, model, tmodel) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("接口地址") }, supportingText = { Text("选服务时自动填入，可修改；到 /v1 为止。只有局域网地址可以用 http://") })
                ThinkingSettingsPanel(
                    provider = p,
                    mode = cfg.thinkingMode,
                    enabledBody = cfg.thinkingEnabledBody,
                    disabledBody = cfg.thinkingDisabledBody,
                    onModeChange = vm::setThinkingMode,
                    onBodyChange = vm::setThinkingBody,
                    onReset = vm::resetThinkingSettings,
                )
                OutlinedTextField(value = tmodel, onValueChange = { tmodel = it.trim(); vm.saveFields(base, model, tmodel) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("翻译用的模型") }, supportingText = { Text("留空 = 跟随上面的模型；可以单独选一个更快更便宜的") })
                KnowledgeTuningPanel(
                    tuning = cfg.knowledgeTuning,
                    onChange = vm::setKnowledgeTuning,
                    onReset = vm::resetKnowledgeTuning,
                )
            }

            Text("解读偏好", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 10.dp))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                ExplainDepth.entries.forEachIndexed { i, d ->
                    SegmentedButton(selected = depth == d, onClick = { vm.setDepth(d) }, shape = SegmentedButtonDefaults.itemShape(i, ExplainDepth.entries.size)) { Text(d.label) }
                }
            }
            OutlinedTextField(value = custom, onValueChange = { custom = it; vm.setCustom(it) }, modifier = Modifier.fillMaxWidth(),
                label = { Text("自定义解读要求（选填）") }, placeholder = { Text("例如：多讲讲历史背景") }, minLines = 2)
            TextButton(
                onClick = { vm.clearCache { Toast.makeText(ctx, "已清除", Toast.LENGTH_SHORT).show() } },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Text(
                    "清除本机缓存的 AI 结果（$cacheCount 条）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
                }

                AiSettingsTab.INSTRUCTIONS -> Column(
                    Modifier.weight(1f).verticalScroll(pageScroll)
                        .padding(horizontal = AppUi.PagePadding, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
            Text("解读面板里的指令", style = MaterialTheme.typography.titleSmall)
            Text("解读完以后点一下就能换个角度问。可以新建、修改、删除，用箭头调整顺序。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            instructions.forEachIndexed { i, ins ->
                Row(Modifier.fillMaxWidth().semantics { contentDescription = "指令 ${ins.name}" }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable { editing = ins.id to (ins.name to ins.prompt) }.padding(vertical = 6.dp)) {
                        Text(ins.name + if (ins.builtin) "（内置）" else "", style = MaterialTheme.typography.bodyMedium)
                        Text(ins.prompt, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { vm.moveInstruction(i, i - 1) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, contentDescription = "上移") }
                    IconButton(onClick = { vm.moveInstruction(i, i + 1) }, enabled = i < instructions.size - 1) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = "下移") }
                    IconButton(onClick = { vm.deleteInstruction(ins.id) }) { Icon(Icons.Default.DeleteOutline, contentDescription = "删除指令 ${ins.name}") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { editing = null to ("" to "") }) { Icon(Icons.Default.Add, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("新建指令") }
                if (AiInstructions.BUILTIN.any { b -> instructions.none { it.id == b.id } })
                    TextButton(onClick = { vm.restoreBuiltins() }) { Text("恢复内置指令") }
            }
                }

                AiSettingsTab.LOCAL -> Column(
                    Modifier.weight(1f).verticalScroll(pageScroll)
                        .padding(horizontal = AppUi.PagePadding, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    LocalModelSection()
                    Spacer(Modifier.height(24.dp))
                }

                AiSettingsTab.VOICE -> Column(
                    Modifier.weight(1f).verticalScroll(pageScroll)
                        .padding(horizontal = AppUi.PagePadding, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    NeuralVoiceSection(
                        state = neuralTtsState,
                        useNeural = ttsUseNeural,
                        selectedTtsModel = selectedTtsModel,
                        selectedAsrModel = selectedAsrModel,
                        ttsSpeakers = ttsSpeakers,
                        onDownload = vm::downloadNeuralTts,
                        onDelete = vm::deleteNeuralTts,
                        onUseNeural = vm::setTtsUseNeural,
                        onSelectTtsModel = vm::selectTtsModel,
                        onSelectTtsSpeaker = vm::selectTtsSpeaker,
                        onPreviewTtsVoice = vm::previewTtsVoice,
                        onSelectAsrModel = vm::selectAsrModel,
                        senseVoiceState = senseVoiceState,
                        onDownloadSenseVoice = vm::downloadSenseVoice,
                        onDeleteSenseVoice = vm::deleteSenseVoice,
                        voiceModelStates = voiceModelStates,
                        onDownloadVoiceModel = vm::downloadVoiceModel,
                        onDeleteVoiceModel = vm::deleteVoiceModel,
                        onImportKokoroArchive = vm::importKokoroArchive,
                    )
                    Spacer(Modifier.height(24.dp))
                }

                AiSettingsTab.KNOWLEDGE -> Column(
                    Modifier.weight(1f).verticalScroll(pageScroll)
                        .padding(horizontal = AppUi.PagePadding, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("知识库建库模型", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "这里只选择建库使用哪个模型，不会改变书籍问答、通用聊天或首页助手的模型。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    AiModelSelector(
                        selection = knowledgeSelection,
                        onlineOptions = vm.onlineOptions(),
                        localOptions = vm.localOptions(),
                        onSelect = vm::setKnowledgeSelection,
                    )
                    Text("建库模式", style = MaterialTheme.typography.titleSmall)
                    KnowledgeBuildModeSelector(
                        selection = knowledgeBuildMode,
                        onSelect = vm::setKnowledgeBuildMode,
                    )
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Text(
                            if (knowledgeSelection.source == com.booknext.app.ai.AiSource.LOCAL) {
                                "本机模型会固定采用速度模式：逐章分步抽取，三遍完成后才计入成品进度。"
                            } else if (knowledgeBuildMode == KnowledgeBuildMode.SPEED) {
                                "速度模式适合响应快但单次质量有限的小模型；每章会分步调用，再合并去重。"
                            } else {
                                "效率模式用一次整批调用完成；建议选择 DeepSeek 等单次输出稳定的高能力模型。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                        )
                    }
                    Spacer(Modifier.height(24.dp))
                }

                AiSettingsTab.VECTOR -> Column(
                    Modifier.weight(1f).verticalScroll(pageScroll)
                        .padding(horizontal = AppUi.PagePadding, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    VectorModelSection(vm)
                    Spacer(Modifier.height(24.dp))
                }

                AiSettingsTab.TRANSLATE -> Column(
                    Modifier.weight(1f).verticalScroll(pageScroll)
                        .padding(horizontal = AppUi.PagePadding, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    OnlineTranslateSection()
                    HorizontalDivider()
                    OfflineTranslateSection()
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
    editing?.let { (id, init) ->
        InstructionDialog(id == null, init.first, init.second, onDismiss = { editing = null }) { name, prompt ->
            val err = vm.saveInstruction(id, name, prompt)
            if (err == null) editing = null
            err
        }
    }
    if (addingCustom) {
        AddCustomProviderDialog(onDismiss = { addingCustom = false }) { name, base2, model2, key2 ->
            vm.saveFields(base, model, tmodel) // 先把当前这个服务未保存的改动存好，再切去新的
            vm.addCustom(name, base2, model2, key2)
            addingCustom = false
            advanced = false
            null
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KnowledgeTuningPanel(
    tuning: KnowledgeTuning,
    onChange: (KnowledgeTuning) -> Unit,
    onReset: () -> Unit,
    localContextTokens: Int? = null,
) {
    val local = localContextTokens != null
    val inputMin = if (local) KnowledgeTuning.MIN_LOCAL_INPUT_CHARS else KnowledgeTuning.MIN_INPUT_CHARS
    val inputMax = localContextTokens?.let { KnowledgeTuning.localMaxInputChars(it) }
        ?: KnowledgeTuning.MAX_INPUT_CHARS
    val inputRange = inputMin..inputMax
    val outputRange = KnowledgeTuning.MIN_OUTPUT_TOKEN_LIMIT..
        (localContextTokens?.let { KnowledgeTuning.localMaxOutputTokens(it) }
            ?: KnowledgeTuning.MAX_OUTPUT_TOKEN_LIMIT)
    val perChapterRange = KnowledgeTuning.MIN_OUTPUT_PER_CHAPTER..
        minOf(
            KnowledgeTuning.MAX_OUTPUT_PER_CHAPTER,
            (outputRange.last - KnowledgeTuning.BASE_OUTPUT_TOKENS)
                .coerceAtLeast(KnowledgeTuning.MIN_OUTPUT_PER_CHAPTER),
        )
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("知识库建库参数", style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (local) {
                            "按当前本机模型和上下文保存；下一次开始或继续建库时生效"
                        } else {
                            "按当前在线服务保存；下一次开始或继续建库时生效"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onReset) { Text("恢复默认") }
            }
            TuningStepper(
                title = "知识块大小",
                value = tuning.blockChapters,
                range = KnowledgeTuning.MIN_BLOCK_CHAPTERS..KnowledgeTuning.MAX_BLOCK_CHAPTERS,
                step = 1,
                suffix = "章",
                onChange = { onChange(tuning.copy(blockChapters = it)) },
            )
            TuningStepper(
                title = "每批章数",
                value = tuning.batchChapters,
                range = KnowledgeTuning.MIN_BATCH_CHAPTERS..KnowledgeTuning.MAX_BATCH_CHAPTERS,
                step = 1,
                suffix = "章",
                onChange = { onChange(tuning.copy(batchChapters = it)) },
            )
            TuningStepper(
                title = "输入字符上限",
                value = tuning.inputCharLimit,
                range = inputRange,
                step = if (local) 1_000 else 8_000,
                suffix = "字",
                onChange = { onChange(tuning.copy(inputCharLimit = it)) },
            )
            TuningStepper(
                title = "并发请求",
                value = tuning.concurrency,
                range = if (local) {
                    KnowledgeTuning.MIN_CONCURRENCY..KnowledgeTuning.MIN_CONCURRENCY
                } else {
                    KnowledgeTuning.MIN_CONCURRENCY..KnowledgeTuning.MAX_CONCURRENCY
                },
                step = 1,
                suffix = "路",
                onChange = { onChange(tuning.copy(concurrency = it)) },
            )
            TuningStepper(
                title = "每章输出预算",
                value = tuning.outputTokensPerChapter,
                range = perChapterRange,
                step = if (local) 100 else 500,
                suffix = "tokens",
                onChange = { onChange(tuning.copy(outputTokensPerChapter = it)) },
            )
            TuningStepper(
                title = "单次输出上限",
                value = tuning.outputTokenLimit,
                range = outputRange,
                step = if (local) 500 else 4_000,
                suffix = "tokens",
                onChange = { onChange(tuning.copy(outputTokenLimit = it)) },
            )
            Text(
                "当前输出上限最多容纳 ${tuning.outputBoundedChapterLimit} 章/批；实际批次按 ${tuning.effectiveBatchChapters} 章执行。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (local) {
                Text(
                    "本机模型固定单路串行；默认接近 2 章、3600 输出。4K 上下文模型会自动降低预算。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    OutlinedButton(onClick = {
                        onChange(
                            tuning.copy(
                                batchChapters = 2,
                                concurrency = 1,
                                outputTokensPerChapter = 2_200,
                                outputTokenLimit = 5_000,
                            ),
                        )
                    }) { Text("2章·单路·5k") }
                    OutlinedButton(onClick = {
                        onChange(
                            tuning.copy(
                                batchChapters = 4,
                                concurrency = 1,
                                outputTokensPerChapter = 3_000,
                                outputTokenLimit = 14_000,
                            ),
                        )
                    }) { Text("4章·单路·14k") }
                    OutlinedButton(onClick = {
                        onChange(
                            tuning.copy(
                                batchChapters = 4,
                                concurrency = 2,
                                outputTokensPerChapter = 3_000,
                                outputTokenLimit = 14_000,
                            ),
                        )
                    }) { Text("4章·双路·14k") }
                }
            }
        }
    }
}

@Composable
private fun TuningStepper(
    title: String,
    value: Int,
    range: IntRange,
    step: Int,
    suffix: String,
    onChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                "范围 ${range.first}–${range.last}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(
            onClick = { onChange((value - step).coerceAtLeast(range.first)) },
            enabled = value > range.first,
        ) { Icon(Icons.Default.Remove, contentDescription = "$title 减少") }
        Text(
            "$value $suffix",
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.widthIn(min = 92.dp),
        )
        IconButton(
            onClick = { onChange((value + step).coerceAtMost(range.last)) },
            enabled = value < range.last,
        ) { Icon(Icons.Default.Add, contentDescription = "$title 增加") }
    }
}

@Composable
private fun AiSettingsTabs(selected: AiSettingsTab, onSelect: (AiSettingsTab) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
        ) {
            AiSettingsTab.entries.forEach { tab ->
                val active = tab == selected
                Column(
                    modifier = Modifier
                        .widthIn(min = 82.dp)
                        .selectable(selected = active, role = Role.Tab) { onSelect(tab) }
                        .padding(top = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        tab.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (active) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(9.dp))
                    Box(
                        Modifier
                            .fillMaxWidth(0.42f)
                            .height(2.dp)
                            .background(
                                if (active) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent,
                                RoundedCornerShape(1.dp),
                            ),
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** 新建 / 修改一条指令；[onSave] 返回错误说明（成功返回 null） */
@Composable
private fun InstructionDialog(isNew: Boolean, name0: String, prompt0: String, onDismiss: () -> Unit, onSave: (String, String) -> String?) {
    var name by remember { mutableStateOf(name0) }
    var prompt by remember { mutableStateOf(prompt0) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "新建指令" else "修改指令") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it; error = null }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("名称（显示在按钮上）") }, placeholder = { Text("例如：考点梳理") },
                    supportingText = { Text("${name.trim().length}/${AiInstructions.MAX_NAME}") })
                OutlinedTextField(value = prompt, onValueChange = { prompt = it; error = null }, modifier = Modifier.fillMaxWidth(), minLines = 3,
                    label = { Text("要 AI 做什么") }, placeholder = { Text("例如：请把这段内容整理成考试可能考到的知识点") })
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = { error = onSave(name, prompt) }) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/**
 * 新增一个自定义服务（取代原来「自定义」只有一个槛位的问题）：填好名称/地址/模型/Key，
 * 点「添加」就存成一张新卡片并自动选中；对话框关闭后还能再点「自定义服务」接着加下一个。
 */
@Composable
private fun AddCustomProviderDialog(onDismiss: () -> Unit, onAdd: (String, String, String, String) -> String?) {
    var name by remember { mutableStateOf("") }
    var base by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新增自定义服务") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("任何兼容 OpenAI 格式的接口都能加；加完自动选中它，还能再点「自定义服务」接着加下一个。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(value = name, onValueChange = { name = it; error = null }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("名称（显示在卡片上）") }, placeholder = { Text("例如：混元、阶跃星辰") })
                OutlinedTextField(value = base, onValueChange = { base = it.trim(); error = null }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("接口地址") }, placeholder = { Text("到 /v1 为止") })
                OutlinedTextField(value = model, onValueChange = { model = it.trim(); error = null }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("模型名") })
                OutlinedTextField(value = key, onValueChange = { key = it.trim(); error = null }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("API Key") }, visualTransformation = PasswordVisualTransformation())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (base.isBlank() || model.isBlank()) { error = "接口地址和模型名不能留空"; return@TextButton }
                error = onAdd(name, base, model, key)
            }) { Text("添加") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
