package com.booknext.app.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.booknext.app.offline.DownloadMath
import com.booknext.app.offline.FileMatch
import com.booknext.app.offline.FoundFile
import com.booknext.app.offline.ModelFolder
import com.booknext.app.offline.ModelFormat
import com.booknext.app.offline.ModelImport
import com.booknext.app.offline.ModelSizes
import com.booknext.app.offline.ModelSpec
import com.booknext.app.offline.ModelState
import com.booknext.app.offline.ModelStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** 「自己下载模型」导入面板的状态 */
data class ImportUi(
    /** 已授权的文件夹（显示用）；null = 还没授权 */
    val folder: String? = null,
    val scanning: Boolean = false,
    val scanned: Boolean = false,
    val rows: List<Pair<FoundFile, FileMatch>> = emptyList(),
    val message: String? = null,
)

/**
 * 「自己下载模型、放进文件夹」导入（离线翻译和本机 AI 各一个，共用这套逻辑）：
 * 授权文件夹 → 扫描认得的文件 → 选一个导入（复制到 App 私有目录 + sha256 校验，见 [ModelStore.import]）。
 */
class ModelImporter<M : ModelSpec>(
    private val ctx: Context,
    private val store: ModelStore<M>,
    val format: ModelFormat,
    private val scope: CoroutineScope,
    extraFormats: Set<ModelFormat> = emptySet(),
) {
    val formats: Set<ModelFormat> = extraFormats + format
    private val _ui = MutableStateFlow(ImportUi(folder = ModelFolder.saved(ctx)?.let { ModelFolder.displayName(it) }))
    val ui: StateFlow<ImportUi> = _ui

    val models: List<M> get() = store.models

    /** 系统文件夹选择器选好了（取消时为 null） */
    fun onFolderPicked(uri: Uri?) {
        if (uri == null) return
        if (ModelFolder.save(ctx, uri)) {
            _ui.value = _ui.value.copy(folder = ModelFolder.displayName(uri), message = null)
            rescan()
        } else {
            _ui.value = _ui.value.copy(message = "授权没成功，请再试一次，或用「选择文件导入」")
        }
    }

    /** 重新扫描已授权的文件夹 */
    fun rescan() {
        val tree = ModelFolder.saved(ctx)
        if (tree == null) {
            _ui.value = _ui.value.copy(folder = null, scanned = true, rows = emptyList(),
                message = "还没有授权模型文件夹：点「授权文件夹」，选 ${ModelImport.FOLDER}")
            return
        }
        _ui.value = _ui.value.copy(scanning = true, message = null)
        scope.launch(Dispatchers.IO) {
            val r = runCatching { ModelImport.scan(ModelFolder.list(ctx, tree), store.models, formats) }
            r.onFailure { Log.w("BookNext", "扫描模型文件夹失败", it) }
            _ui.value = _ui.value.copy(
                scanning = false, scanned = true, rows = r.getOrDefault(emptyList()),
                message = r.exceptionOrNull()?.let { "读不了这个文件夹（${it.message ?: "没有权限"}）：请重新授权" },
            )
        }
    }

    /** 「选择文件导入」选好了一个文件 */
    fun onFilePicked(uri: Uri?) {
        if (uri == null) return
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val f = ModelFolder.describe(ctx, uri)
        if (f == null) { _ui.value = _ui.value.copy(message = "读不了这个文件"); return }
        when (val m = ModelImport.match(f.name, f.size, store.models, formats)) {
            is FileMatch.Exact -> importAs(f, m.model)
            is FileMatch.Renamed -> importAs(f, m.model)
            is FileMatch.WrongFormat -> _ui.value = _ui.value.copy(message = "「${f.name}」：" + ModelImport.wrongFormatText(m.expected))
            is FileMatch.Unknown -> _ui.value = _ui.value.copy(message = "「${f.name}」：" + m.reason)
        }
    }

    /** 导入扫描到的一行 */
    fun import(row: Pair<FoundFile, FileMatch>) {
        val spec = when (val m = row.second) {
            is FileMatch.Exact -> m.model
            is FileMatch.Renamed -> m.model
            else -> return
        }
        importAs(row.first, spec)
    }

    private fun importAs(file: FoundFile, spec: ModelSpec) {
        val model = store.models.firstOrNull { it.id == spec.id } ?: return
        _ui.value = _ui.value.copy(message = "正在导入「${file.name}」→ ${model.label}：复制并校验，几 GB 的文件要一两分钟")
        store.import(file, model)
    }
}

/** 一个模型的卡片：大小、说明、下载 / 导入进度、暂停 / 继续 / 取消 / 删除；[chosen] 不为 null 时显示「正在使用 / 改用这个」 */
@Composable
fun ModelCardView(
    m: ModelSpec,
    st: ModelState,
    descPrefix: String,
    usableHere: Boolean,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    chosen: Boolean? = null,
    onChoose: () -> Unit = {},
) {
    val selected = chosen == true && st is ModelState.Ready
    OutlinedCard(
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            if (selected) 1.5.dp else 1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "$descPrefix ${m.label}" },
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${m.label} · ${m.sizeText}",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                if (m.recommended) {
                    ModelStatusTag("推荐", MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(6.dp))
                }
                when (st) {
                    is ModelState.Ready -> ModelStatusTag("已下载", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.primary)
                    is ModelState.Paused -> ModelStatusTag("已暂停", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                    else -> Unit
                }
            }
            Text(
                compactModelNote(m),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
            if (!usableHere) {
                Text(
                    "暂不提供：${m.unavailableReason}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }
            when (st) {
                is ModelState.Downloading -> {
                    ModelProgress(DownloadMath.fraction(st.done, st.total))
                    Text(
                        "正在从${st.source}下载 · ${DownloadMath.sizeLine(st.done, st.total)}" + (st.eta?.let { " · 还要$it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onPause) { Text("暂停") }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = onCancel) { Text("取消") }
                    }
                }
                is ModelState.Paused -> {
                    ModelProgress(DownloadMath.fraction(st.done, st.total))
                    Text("${DownloadMath.sizeLine(st.done, st.total)}", style = MaterialTheme.typography.bodySmall)
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onCancel) { Text("取消") }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = onStart) { Text("继续") }
                    }
                }
                is ModelState.Importing -> {
                    ModelProgress(DownloadMath.fraction(st.done, st.total))
                    Text("正在导入「${st.fileName}」并校验 · ${DownloadMath.sizeLine(st.done, st.total)}", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onCancel, modifier = Modifier.align(Alignment.End)) { Text("取消导入") }
                }
                ModelState.Verifying -> {
                    ModelProgress(null)
                    Text("正在校验文件…", style = MaterialTheme.typography.bodySmall)
                }
                ModelState.Ready -> Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    when (chosen) {
                        true -> Text("● 已选用", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        false -> Button(onClick = onChoose) { Text("改用这个") }
                        null -> Spacer(Modifier.width(1.dp))
                    }
                    OutlinedButton(onClick = onDelete) { Text("删除模型") }
                }
                is ModelState.Failed -> {
                    Text(st.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(
                        onClick = onStart,
                        modifier = Modifier.align(Alignment.End),
                    ) { Text(if (st.done > 0) "继续下载" else "下载") }
                }
                ModelState.NotDownloaded -> Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "需空出约 ${ModelSizes.gbText(m.needSpaceBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = onStart,
                        modifier = Modifier.semantics { contentDescription = "下载${m.label}" },
                    ) { Text("下载") }
                }
            }
        }
    }
}

private fun compactModelNote(model: ModelSpec): String = when (model.id) {
    "gemma4-e4b" -> "理解和表达更好，用显卡算时占内存约 1 GB"
    "qwen3.5-4b-q4km" -> "通用理解与翻译更均衡，比 Gemma E2B 大"
    "gemma4-e2b" -> "更小更快，回答稍简单"
    "qwen3.5-9b-q4km" -> "高质量选项，加载和推理更慢，需要较多可用内存"
    "hymt3-1.8b-q8" -> "Hy-MT3 1.8B · Q8_0，翻得更准"
    "hymt3-1.8b-q4km" -> "Hy-MT3 1.8B · Q4_K_M，更省空间和内存"
    else -> model.note
}

@Composable
private fun ModelStatusTag(text: String, container: androidx.compose.ui.graphics.Color, content: androidx.compose.ui.graphics.Color) {
    Surface(shape = RoundedCornerShape(999.dp), color = container, contentColor = content) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun ModelProgress(fraction: Float?) {
    Box(
        Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        Box(
            Modifier.fillMaxHeight()
                .fillMaxWidth(fraction?.coerceIn(0f, 1f) ?: 0.35f)
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

/** 「自己下载模型」：授权文件夹、重新扫描、选择文件导入、说明页 */
@Composable
fun <M : ModelSpec> ModelImportPanel(importer: ModelImporter<M>, guideTitle: String) {
    val ui by importer.ui.collectAsState()
    var guide by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { importer.onFolderPicked(it) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { importer.onFilePicked(it) }
    val ext = importer.formats.joinToString(" / ") { it.ext }

    Surface(
        onClick = { expanded = !expanded },
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("自己下载模型", style = MaterialTheme.typography.titleSmall)
                Text(
                    "网络不好时，手动导入 $ext 文件",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "收起自己下载模型" else "展开自己下载模型",
            )
        }
    }

    if (expanded) {
        Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(
                "用电脑或浏览器下载 $ext 文件，放进手机的 ${ModelImport.FOLDER} 文件夹，再回来导入。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = { guide = true },
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "$guideTitle 说明" },
            ) { Text("1. 怎么自己下载") }
            if (ui.folder == null) {
                Button(
                    onClick = {
                        ModelFolder.ensureFolder()
                        runCatching { folderPicker.launch(ModelFolder.initialUri()) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("2. 授权文件夹") }
            } else {
                OutlinedButton(
                    onClick = { importer.rescan() },
                    enabled = !ui.scanning,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "重新扫描 $ext" },
                ) { Text(if (ui.scanning) "正在扫描…" else "2. 重新扫描文件夹") }
            }
            OutlinedButton(
                onClick = { runCatching { filePicker.launch(arrayOf("*/*")) } },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("3. 选择文件导入") }
            if (ui.folder != null) {
                TextButton(onClick = { runCatching { folderPicker.launch(ModelFolder.initialUri()) } }) {
                    Text("换文件夹")
                }
            }
            ui.folder?.let {
                Text(
                    "模型文件夹：$it",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (ui.scanned && !ui.scanning && ui.rows.isEmpty() && ui.folder != null) {
                Text(
                    "文件夹里没有找到 $ext 文件。放好以后点「重新扫描」。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ui.rows.forEach { row -> ScanRowView(row) { importer.import(row) } }
            ui.message?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            }
        }
    }

    if (guide) {
        // P22（run 72 / 75 的 123b）：没授权文件夹时，以前点说明页的「重新扫描」会先关掉说明页，提示写在设置页这一节的最下面，
        // 常常在屏幕外看不到（测试脚本也就时有时无地找不到）。现在没授权时说明页不关，提示直接写在「重新扫描」按钮下面；
        // 授权过的照旧关掉说明页、回到设置页看扫描结果。
        ModelGuideSheet(guideTitle, importer.formats, importer.models,
            message = ui.message.takeIf { ui.folder == null },
            onRescan = { importer.rescan(); if (importer.ui.value.folder != null) guide = false },
            onDismiss = { guide = false })
    }
}

@Composable
private fun ScanRowView(row: Pair<FoundFile, FileMatch>, onImport: () -> Unit) {
    val (f, m) = row
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(f.name + if (f.size >= 0) "（${ModelSizes.gbText(f.size)}）" else "", style = MaterialTheme.typography.bodyMedium)
            when (m) {
                is FileMatch.Exact -> {
                    Text("认出来了：${m.model.label}。导入时会复制一份并核对校验码", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    Button(onClick = onImport) { Text("导入") }
                }
                is FileMatch.Renamed -> {
                    Text("文件名改过，但大小和「${m.model.label}」一样：导入时用校验码确认是不是它", style = MaterialTheme.typography.bodySmall)
                    Button(onClick = onImport) { Text("导入并校验") }
                }
                is FileMatch.Unknown -> Text(m.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                is FileMatch.WrongFormat -> Text(ModelImport.wrongFormatText(m.expected), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** 说明页：格式、每个模型的准确文件名 / 大小 / sha256 / 下载页（可复制、可点开）、放哪个文件夹 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelGuideSheet(title: String, formats: Set<ModelFormat>, models: List<ModelSpec>, message: String? = null, onRescan: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp).verticalScroll(rememberScrollState())
            .semantics { contentDescription = "自己下载模型说明" }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text("1. 支持的格式", style = MaterialTheme.typography.titleSmall)
            Text(
                "这里只认 " + formats.joinToString(" / ") { it.ext } + " 文件。" +
                    if (ModelFormat.LITERTLM in formats) "本机 AI 的 Gemma 用通用版 .litertlm，Qwen 用 .gguf；不要下载带 -gpu、-web 或芯片名的 Gemma 版本。"
                    else "离线翻译用下面的 .gguf 文件之一。",
                style = MaterialTheme.typography.bodyMedium,
            )

            Text("2. 下载哪个文件", style = MaterialTheme.typography.titleSmall)
            models.filter { it.available }.forEach { m -> GuideModel(ctx, m) }

            Text("3. 放到哪里", style = MaterialTheme.typography.titleSmall)
            CopyLine(ctx, "文件夹", ModelImport.FOLDER)
            Text("用浏览器或电脑下载好文件后，用手机自带的「文件管理」把它放进 内部存储 → Download → BookNext → models（没有这个文件夹就新建一个）。" +
                "文件名不要改扩展名；改了文件名也能认出来，导入时会用校验码确认。",
                style = MaterialTheme.typography.bodyMedium)
            Text("4. 导入", style = MaterialTheme.typography.titleSmall)
            Text("回到这里，第一次点「授权文件夹」选这个文件夹（只读，系统会记住），以后放好文件点「重新扫描」，认出来后点「导入」。" +
                "导入会复制一份到 App 里并核对校验码（几 GB 要一两分钟），对不上会提示「文件不完整或版本不同」，不会使用。" +
                "导入成功后原文件可以删掉省空间。也可以用「选择文件导入」直接选一个文件。",
                style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onRescan, modifier = Modifier.semantics { contentDescription = "说明页 重新扫描" }) { Text("重新扫描") }
            message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.secondary) }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun GuideModel(ctx: Context, m: ModelSpec) {
    OutlinedCard(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(m.label + if (m.recommended) "（默认推荐）" else "（可选）", style = MaterialTheme.typography.bodyLarge)
            CopyLine(ctx, "文件名", m.fileName)
            Text("大小：${ModelSizes.exactBytes(m.sizeBytes)}（${m.sizeText}）", style = MaterialTheme.typography.bodySmall)
            CopyLine(ctx, "sha256", m.sha256, mono = true)
            m.pages.forEach { pg -> LinkLine(ctx, pg.name, pg.url) }
        }
    }
}

@Composable
private fun CopyLine(ctx: Context, label: String, value: String, mono: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SelectionContainer {
                Text(value, style = MaterialTheme.typography.bodySmall.let { if (mono) it.copy(fontFamily = FontFamily.Monospace) else it })
            }
        }
        IconButton(onClick = { copyText(ctx, value) }) { Icon(Icons.Default.ContentCopy, contentDescription = "复制$label") }
    }
}

@Composable
private fun LinkLine(ctx: Context, name: String, url: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable { openLink(ctx, url) }) {
            Text(name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(url, style = MaterialTheme.typography.bodySmall.copy(textDecoration = TextDecoration.Underline), color = MaterialTheme.colorScheme.primary)
        }
        IconButton(onClick = { copyText(ctx, url) }) { Icon(Icons.Default.ContentCopy, contentDescription = "复制地址") }
        IconButton(onClick = { openLink(ctx, url) }) { Icon(Icons.Default.OpenInNew, contentDescription = "打开网页") }
    }
}

private fun copyText(ctx: Context, text: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("BookNext", text))
    Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
}

private fun openLink(ctx: Context, url: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        copyText(ctx, url)
        Toast.makeText(ctx, "没有能打开网页的应用，地址已复制", Toast.LENGTH_SHORT).show()
    }
}
