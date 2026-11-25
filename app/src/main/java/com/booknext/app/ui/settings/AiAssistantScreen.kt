package com.booknext.app.ui.settings

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.ai.AiCache
import com.booknext.app.ai.AiClient
import com.booknext.app.ai.AiConfig
import com.booknext.app.ai.AiProvider
import com.booknext.app.ai.AiProviders
import com.booknext.app.ai.AiSettings
import com.booknext.app.ui.reader.openUrl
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
) : ViewModel() {
    val config: StateFlow<AiConfig> = settings.config
    private val _status = MutableStateFlow<Pair<Boolean, String>?>(null)
    /** 测试结果：成功 / 失败 + 中文说明 */
    val status: StateFlow<Pair<Boolean, String>?> = _status
    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing
    private val _models = MutableStateFlow<List<String>>(emptyList())
    val models: StateFlow<List<String>> = _models
    private val _cacheCount = MutableStateFlow(0)
    val cacheCount: StateFlow<Int> = _cacheCount

    fun keyOf(p: AiProvider): String = settings.key(p.id)

    fun select(p: AiProvider) { settings.selectProvider(p); _status.value = null; _models.value = emptyList() }
    fun saveFields(base: String, model: String, tmodel: String) = settings.save(base, model, tmodel)
    fun saveKey(k: String) = settings.saveKey(k)
    fun setDetail(v: String) = settings.setDetail(v)
    fun setCustom(v: String) = settings.setCustomPrompt(v)

    fun test(base: String, key: String, model: String, tmodel: String) {
        settings.save(base, model, tmodel)
        if (key != settings.key()) settings.saveKey(key)
        val cfg = settings.config.value
        if (cfg.provider.needsKey && key.isBlank()) { _status.value = false to "还没有填 API Key：点「去哪里获取」申请一个，复制后粘贴到这里"; return }
        _testing.value = true
        viewModelScope.launch {
            val r = client.test(AiClient.Target(cfg.baseUrl, key, cfg.model))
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

/** 我的 → 设置 → AI 助手：一页搞定，点卡片选服务 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AiAssistantScreen(onBack: () -> Unit, vm: AiAssistantViewModel = hiltViewModel()) {
    val cfg by vm.config.collectAsState()
    val status by vm.status.collectAsState()
    val testing by vm.testing.collectAsState()
    val models by vm.models.collectAsState()
    val cacheCount by vm.cacheCount.collectAsState()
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
    var custom by remember { mutableStateOf(cfg.customPrompt) }
    val p = cfg.provider

    Scaffold(topBar = {
        TopAppBar(title = { Text("AI 助手") }, navigationIcon = {
            IconButton(onClick = { vm.saveFields(base, model, tmodel); onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
        })
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("连接你自己的 AI 服务，用于翻译、查词和 AI 解读。", style = MaterialTheme.typography.bodyLarge)
            Text("选中的文字只在你点按钮时才发给你选的服务；API Key 只加密保存在这台手机上，不会上传，也不进备份。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("选择服务（点一张卡片）", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AiProviders.ALL.forEach { pr ->
                    val sel = pr.id == p.id
                    OutlinedCard(
                        onClick = { vm.saveFields(base, model, tmodel); vm.select(pr) },
                        border = BorderStroke(if (sel) 2.dp else 1.dp, if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.semantics { contentDescription = pr.name + if (sel) "（已选）" else "" },
                    ) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(pr.name, style = MaterialTheme.typography.bodyMedium)
                            if (sel) { Spacer(Modifier.width(6.dp)); Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary) }
                        }
                    }
                }
            }
            if (p.hint.isNotBlank()) Text(p.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (p.needsKey) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("API Key", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                    if (p.keyUrl.isNotBlank()) TextButton(onClick = { openUrl(ctx, p.keyUrl) }) { Text("去哪里获取 ↗") }
                }
                OutlinedTextField(
                    value = key, onValueChange = { key = it.trim(); vm.saveKey(key) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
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
                    value = model, onValueChange = { model = it.trim(); vm.saveFields(base, model, tmodel) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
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

            HorizontalDivider()
            Row(Modifier.fillMaxWidth().clickable { advanced = !advanced }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("高级", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Icon(if (advanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = if (advanced) "收起高级选项" else "展开高级选项")
            }
            if (advanced) {
                OutlinedTextField(value = base, onValueChange = { base = it.trim(); vm.saveFields(base, model, tmodel) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("接口地址") }, supportingText = { Text("选服务时自动填入，可修改；到 /v1 为止。只有局域网地址可以用 http://") })
                OutlinedTextField(value = tmodel, onValueChange = { tmodel = it.trim(); vm.saveFields(base, model, tmodel) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("翻译用的模型") }, supportingText = { Text("留空 = 跟随上面的模型；可以单独选一个更快更便宜的") })
                Text("解读的详细程度", style = MaterialTheme.typography.labelLarge)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    val opts = listOf("concise" to "简洁", "medium" to "适中", "detailed" to "详细")
                    opts.forEachIndexed { i, (k, label) ->
                        SegmentedButton(selected = cfg.detail == k, onClick = { vm.setDetail(k) }, shape = SegmentedButtonDefaults.itemShape(i, opts.size)) { Text(label) }
                    }
                }
                OutlinedTextField(value = custom, onValueChange = { custom = it; vm.setCustom(it) }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("自定义解读要求") }, placeholder = { Text("例如：多讲讲历史背景") }, minLines = 2)
                OutlinedButton(onClick = { vm.clearCache { Toast.makeText(ctx, "已清除", Toast.LENGTH_SHORT).show() } }) {
                    Text("清除本机缓存的 AI 结果（$cacheCount 条）")
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
