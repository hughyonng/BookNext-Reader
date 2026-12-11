package com.booknext.app.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.BuildConfig
import com.booknext.app.Overlay
import com.booknext.app.data.backup.BackupService
import com.booknext.app.data.backup.DiagnosticsExportService
import com.booknext.app.data.local.prefs.UiPrefs
import com.booknext.app.ui.common.AppSectionCard
import com.booknext.app.ui.common.AppSectionTitle
import com.booknext.app.ui.common.AppSegmented
import com.booknext.app.ui.common.AppSwitchRow
import com.booknext.app.ui.common.AppUi
import com.booknext.app.ui.home.MeRow
import com.booknext.app.ui.reader.look.Look
import com.booknext.app.ui.reader.look.LookStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

@HiltViewModel
class AppSettingsViewModel @Inject constructor(
    private val lookStore: LookStore,
    private val uiPrefs: UiPrefs,
    private val backup: BackupService,
    private val diagnostics: DiagnosticsExportService,
    @ApplicationContext private val ctx: Context,
) : ViewModel() {
    val look: StateFlow<Look> = lookStore.look
    val uiFontScale: StateFlow<Float> = uiPrefs.uiFontScale.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 1f)
    private val _cache = MutableStateFlow("")
    val cache: StateFlow<String> = _cache

    fun update(f: (Look) -> Look) = lookStore.update(block = f)
    fun setUiFontScale(v: Float) { viewModelScope.launch { uiPrefs.saveUiFontScale(v) } }

    private val cacheDirs get() = listOf(File(ctx.filesDir, "books"), File(ctx.filesDir, "reflow"), File(ctx.filesDir, "zh"), File(ctx.cacheDir, "pdf_thumbs"))

    fun refreshCache() {
        viewModelScope.launch(Dispatchers.IO) {
            val size = cacheDirs.filter { it.exists() }.sumOf { d -> d.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
            _cache.value = when {
                size < 1024 * 1024 -> "${size / 1024} KB"
                else -> "${size / (1024 * 1024)} MB"
            }
        }
    }

    fun clearCache() {
        viewModelScope.launch(Dispatchers.IO) {
            cacheDirs.forEach { d -> d.listFiles()?.forEach { it.deleteRecursively() } }
            refreshCache()
        }
    }

    fun export(uri: Uri, withBooks: Boolean, done: (String) -> Unit) = viewModelScope.launch {
        val r = runCatching { backup.export(uri, withBooks) }
        done(r.fold({ "已导出：${it.books} 本书、${it.notes} 条笔记" + if (withBooks) "（含 ${it.files} 个文件）" else "" }, { "导出失败：${it.message}" }))
    }

    fun import(uri: Uri, overwrite: Boolean, done: (String) -> Unit) = viewModelScope.launch {
        val r = runCatching { backup.import(uri, overwrite) }
        done(r.fold({ "已恢复：${it.books} 本书、${it.notes} 条笔记" }, { "恢复失败：${it.message}" }))
    }

    fun exportNotes(uri: Uri, done: (String) -> Unit) = viewModelScope.launch {
        val r = runCatching { backup.exportNotesMarkdown(uri) }
        done(r.fold({ "已导出 $it 条笔记" }, { "导出失败：${it.message}" }))
    }

    /** 2026-12-05 B10验收用新增：一键导出诊断信息（知识库覆盖状态 + 最近AI请求记录），
     * 存成纯文本文件，不用再手动导数据库查表，见 [DiagnosticsExportService]。 */
    fun exportDiagnostics(uri: Uri, done: (String) -> Unit) = viewModelScope.launch {
        val r = runCatching { diagnostics.export(uri) }
        done(r.fold(
            { "已导出诊断信息：${it.books} 本书、${it.chapters} 条章节知识库记录、${it.requests} 条最近请求记录" },
            { "导出失败：${it.message}" },
        ))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Page(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(topBar = {
        TopAppBar(title = { Text(title, style = MaterialTheme.typography.headlineLarge) }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
        })
    }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
                .padding(horizontal = AppUi.PagePadding, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(AppUi.CardGap),
            content = content,
        )
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        AppSectionTitle(title)
        AppSectionCard(content = content)
    }
}

@Composable
private fun SwitchRow(
    title: String,
    sub: String?,
    checked: Boolean,
    enabled: Boolean = true,
    showDivider: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    AppSwitchRow(
        title = title,
        subtitle = sub,
        checked = checked,
        enabled = enabled,
        showDivider = showDivider,
        onCheckedChange = onChange,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Segmented(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    AppSegmented(options, selected, onSelect = onSelect)
}

@Composable
fun SettingsScreen(onBack: () -> Unit, onOpen: (Overlay) -> Unit = {}, vm: AppSettingsViewModel = hiltViewModel()) {
    val look by vm.look.collectAsState()
    val scale by vm.uiFontScale.collectAsState()
    val cache by vm.cache.collectAsState()
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { vm.refreshCache() }
    Page("设置", onBack) {
        Group("外观") {
            Segmented(listOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色"), look.appearance) { v -> vm.update { it.copy(appearance = v) } }
            SwitchRow("跟随手机壁纸取色", if (Build.VERSION.SDK_INT >= 31) "只影响书架等界面，不影响正文" else "需要 Android 12 及以上",
                look.dynamicColor, enabled = Build.VERSION.SDK_INT >= 31) { v -> vm.update { it.copy(dynamicColor = v) } }
            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                Text("界面字号 ${(scale * 100).toInt()}%", style = MaterialTheme.typography.bodyLarge)
                Slider(value = scale, onValueChange = { vm.setUiFontScale((it * 20).toInt() / 20f) }, valueRange = 0.85f..1.3f, steps = 8)
            }
        }
        Group("阅读") {
            Text("翻页动画", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 16.dp, top = 8.dp))
            Segmented(listOf("slide" to "滑动", "cover" to "覆盖", "none" to "无"), look.pageAnim) { v -> vm.update { it.copy(pageAnim = v) } }
            SwitchRow("音量键翻页", "只在阅读页里有效", look.volumeKeys) { v -> vm.update { it.copy(volumeKeys = v) } }
            SwitchRow("正文边缘信息", "上下边距里淡色显示章节、时间、电量、进度", look.edgeInfo) { v -> vm.update { it.copy(edgeInfo = v) } }
            MeRow(Icons.Default.TouchApp, "点击区域", if (look.tapMode == "tb") "上 / 中 / 下" else "左 / 中 / 右") { onOpen(Overlay.TapZones) }
            MeRow(Icons.Default.Menu, "长按菜单", "调整功能顺序、隐藏不用的", showDivider = false) { onOpen(Overlay.SelectionMenu) }
        }
        Group("AI 与翻译") {
            MeRow(
                com.booknext.app.ui.common.BookNextIcons.AiAssistant,
                "AI 助手",
                "在线 AI、通用翻译、解读指令与本机模型",
                showDivider = false,
            ) { onOpen(Overlay.AiAssistant) }
        }
        Group("系统") {
            MeRow(Icons.Default.RecordVoiceOver, "系统朗读引擎", "使用手机自带的文字转语音") {
                try { ctx.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                catch (_: Exception) { Toast.makeText(ctx, "打不开系统朗读设置", Toast.LENGTH_SHORT).show() }
            }
            MeRow(Icons.Default.CleaningServices, "清除转换缓存", "PDF 重排、繁简转换、格式转换的结果：$cache（需要时会重新生成）") { vm.clearCache() }
            MeRow(Icons.Default.Backup, "备份与恢复", "书目、进度、笔记和设置", showDivider = false) { onOpen(Overlay.Backup) }
        }
        Group("关于") {
            MeRow(
                Icons.Default.Info,
                "关于与开源许可",
                "BookNext Reader ${BuildConfig.VERSION_NAME}",
                showDivider = false,
            ) { onOpen(Overlay.Licenses) }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun BackupScreen(onBack: () -> Unit, vm: AppSettingsViewModel = hiltViewModel()) {
    val ctx = LocalContext.current
    var withBooks by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<Uri?>(null) }
    var confirmOverwrite by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val toast: (String) -> Unit = { busy = false; Toast.makeText(ctx, it, Toast.LENGTH_LONG).show() }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) { busy = true; vm.export(uri, withBooks, toast) }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) pendingImport = uri }
    val notes = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) vm.exportNotes(uri, toast)
    }
    val diag = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) { busy = true; vm.exportDiagnostics(uri, toast) }
    }
    Page("备份与恢复", onBack) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Group("导出") {
            SwitchRow("包含书文件", "书多的话备份会很大；不包含时恢复只能找回手机上还在的书", withBooks) { withBooks = it }
            MeRow(Icons.Default.Upload, "导出备份", "书目、进度、书签、划线、想法、分类、统计、设置和导入的字体") {
                exporter.launch("BookNext 备份 ${java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA).format(java.util.Date())}.zip")
            }
            MeRow(Icons.Default.Description, "笔记导出为 Markdown", "按书整理，含时间和划线类型", showDivider = false) { notes.launch("BookNext 笔记.md") }
        }
        Group("恢复") {
            MeRow(Icons.Default.Download, "从备份恢复", "可以选择合并或覆盖", showDivider = false) {
                importer.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
            }
        }
        Group("诊断") {
            MeRow(Icons.Default.BugReport, "导出诊断信息", "每本书知识库整理到哪一章、最近的AI请求耗时——测试或排查问题时用", showDivider = false) {
                diag.launch("BookNext 诊断 ${java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.CHINA).format(java.util.Date())}.txt")
            }
        }
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Text(
                "系统的「自动备份」（Google 账号）会备份书目、进度、笔记和设置，但不备份书文件。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(14.dp),
            )
        }
    }
    val u = pendingImport
    if (u != null && !confirmOverwrite) {
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text("恢复方式") },
            text = { Text("合并：保留手机上现有的书和笔记，同一本书用读得更新的那份。\n覆盖：先清空现有书目和笔记，再恢复备份里的。") },
            confirmButton = { TextButton(onClick = { busy = true; vm.import(u, false, toast); pendingImport = null }) { Text("合并") } },
            dismissButton = { TextButton(onClick = { confirmOverwrite = true }) { Text("覆盖", color = MaterialTheme.colorScheme.error) } },
        )
    }
    if (u != null && confirmOverwrite) {
        AlertDialog(
            onDismissRequest = { confirmOverwrite = false; pendingImport = null },
            title = { Text("确定覆盖？") },
            text = { Text("手机上现有的书目、进度和笔记会被清空，换成备份里的内容。这一步不能撤销。") },
            confirmButton = { TextButton(onClick = { busy = true; vm.import(u, true, toast); confirmOverwrite = false; pendingImport = null }) { Text("覆盖", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmOverwrite = false; pendingImport = null }) { Text("取消") } },
        )
    }
}

/** 点击区域：用半透明分区直接画出各区域的功能 */
@Composable
fun TapZonesScreen(onBack: () -> Unit, vm: AppSettingsViewModel = hiltViewModel()) {
    val look by vm.look.collectAsState()
    Page("点击区域", onBack) {
        Segmented(listOf("lr" to "左右翻页", "tb" to "上下翻页"), look.tapMode) { v -> vm.update { it.copy(tapMode = v) } }
        Box(Modifier.fillMaxWidth(0.62f).aspectRatio(0.5f).align(Alignment.CenterHorizontally)
            .border(2.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(20.dp)).padding(6.dp)) {
            val prev = Color(0x553F8AE0)
            val menu = Color(0x55B3422E)
            val next = Color(0x5541A35A)
            if (look.tapMode == "tb") {
                Column(Modifier.fillMaxSize()) {
                    Zone(Modifier.weight(0.3f).fillMaxWidth(), prev, "上一页")
                    Zone(Modifier.weight(0.4f).fillMaxWidth(), menu, "呼出菜单")
                    Zone(Modifier.weight(0.3f).fillMaxWidth(), next, "下一页")
                }
            } else {
                Row(Modifier.fillMaxSize()) {
                    Zone(Modifier.weight(0.3f).fillMaxHeight(), prev, "上一页")
                    Zone(Modifier.weight(0.4f).fillMaxHeight(), menu, "呼出\n菜单")
                    Zone(Modifier.weight(0.3f).fillMaxHeight(), next, "下一页")
                }
            }
        }
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Text(
                "竖排书从右往左翻：左右两侧的功能会对调。\n打开「单手翻页」后，点任意位置都是下一页，双击呼出菜单，右滑或下滑回上一页。\n正文顶部往下拉可以加 / 取消书签；左边缘上下滑动调亮度。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(14.dp),
            )
        }
    }
}

@Composable
private fun Zone(m: Modifier, c: Color, label: String) {
    Box(m.padding(2.dp).background(c, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}

@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val items = listOf(
        "Readium Kotlin Toolkit" to "EPUB 阅读引擎 · BSD-3-Clause",
        "PDFBox-Android（Apache PDFBox 移植）" to "PDF 文字层、书签、搜索、重排 · Apache 2.0",
        "OpenCC 字典数据" to "繁简转换词库 · Apache 2.0（只用数据，转换程序为 BookNext 自写）",
        "Apache POI" to "Word 文档 · Apache 2.0",
        "Markwon" to "Markdown · Apache 2.0",
        "Coil" to "图片加载 · Apache 2.0",
        "llama.cpp" to "本机 AI、离线翻译与向量 embedding · MIT",
        "sqlite-vec" to "Android 本地向量索引 · MIT / Apache 2.0",
        "AndroidX / Jetpack Compose / Room / Hilt" to "Apache 2.0",
        "LightRead（yzfly/LightRead）" to "PDF 重排与交互设计参考 · AGPL-3.0；BookNext 只借鉴了设计思路和判定规则，没有使用它的代码",
    )
    Page("关于与更新", onBack) {
        Surface(
            shape = RoundedCornerShape(AppUi.CardRadius),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("BookNext Reader", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "版本 ${BuildConfig.VERSION_NAME} · 纯本地阅读器",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val ctx = LocalContext.current
        AppSectionTitle("应用")
        AppSectionCard {
            MeRow(Icons.Default.SystemUpdate, "检查更新", "当前版本 ${BuildConfig.VERSION_NAME}", showDivider = false) {
                com.booknext.app.update.Updater.check(ctx, manual = true)
            }
        }
        Group("开源组件与致谢") {
            items.forEach { (n, d) ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(n, style = MaterialTheme.typography.bodyLarge)
                    Text(d, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Text(
                "书籍和阅读记录默认只保存在本机。翻译、在线 AI 和检查更新会在点击相应功能时联网。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(14.dp),
            )
        }
    }
}
