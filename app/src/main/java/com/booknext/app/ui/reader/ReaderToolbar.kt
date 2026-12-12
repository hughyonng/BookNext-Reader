package com.booknext.app.ui.reader

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.booknext.app.data.local.db.AnnotationEntity
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.data.local.db.ReadingSessionEntity
import com.booknext.app.ui.common.InkDark
import com.booknext.app.ui.common.InkLight
import com.booknext.app.ui.common.tnum
import com.booknext.app.offline.TrEngine
import com.booknext.app.ui.reader.epub.BilingualMode
import com.booknext.app.ui.reader.epub.BilingualChoice
import com.booknext.app.ui.reader.epub.BilingualPrefetch
import com.booknext.app.ui.reader.epub.BilingualUnitMode
import com.booknext.app.ui.reader.options.VisualOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

data class TocEntry(val title: String, val index: Int)

data class ReaderToolbarState(
    val title: String = "",
    val currentPage: Int = 0,
    val totalPages: Int = 1,
    val darkMode: Boolean = false,
    val fontSize: Int = 17,
    val brightness: Float = -1f,
    val screenOrientation: String = "auto",
    val isTtsPlaying: Boolean = false,
    val isTtsLoading: Boolean = false,
    val tocEntries: List<TocEntry> = emptyList(),
    val bookmarks: List<Int> = emptyList(),
    val showStatusBar: Boolean = false,
    val showNavBar: Boolean = false,
    val showProgressBar: Boolean = true,
    /** 顶栏显示的当前章节名（没有就显示书名） */
    val chapterTitle: String? = null,
    /** 底栏一行进度：「第 3 章 · 本章还剩约 12 分钟 · 全书 37%」 */
    val progressLine: String? = null,
    /** 进度条单位：页 / 章 / 节 */
    val pageLabel: String = "页",
    /** 非空时顶栏显示双语显示方式和引擎（目前 EPUB / TXT 支持） */
    val bilingualMode: BilingualMode? = null,
    val bilingualEngine: TrEngine? = null,
    val bilingualEngineLabel: String = "",
    val bilingualStatus: String? = null,
    val bilingualOnlineProviders: List<BilingualChoice> = emptyList(),
    val bilingualOnlineProviderId: String = "",
    val bilingualOfflineModels: List<BilingualChoice> = emptyList(),
    val bilingualOfflineModelId: String = "",
    val bilingualLocalModels: List<BilingualChoice> = emptyList(),
    val bilingualLocalModelId: String = "",
    val bilingualGeneralServices: List<BilingualChoice> = emptyList(),
    val bilingualGeneralServiceKey: String = "",
    val bilingualPrefetch: BilingualPrefetch = BilingualPrefetch.OFF,
    val bilingualCacheCount: Int = 0,
    val bilingualUnusableCount: Int = 0,
    val bilingualFontScale: Float = 0.90f,
    val bilingualOpacity: Float = 0.72f,
    val bilingualFontFamily: String = "inherit",
    val bilingualLineHeight: Float = 1.5f,
    val bilingualColor: String = "auto",
    /** D6～D7：当前翻译单元（按段/按句）；默认按段，和发布版本行为一致。 */
    val bilingualUnitMode: BilingualUnitMode = BilingualUnitMode.PARAGRAPH,
)

/**
 * 阅读页工具栏（EPUB / TXT / PDF 共用，设计文档 §一 方案 C）：
 * 顶栏：返回、章节名、[PDF 电子书/原版]、书签、搜索
 * 底栏：一行进度、可拖动预览的进度条（松手才跳，跳走后可「回到第 N 页」）、4 个按钮 目录 · 听书 · Aa · 笔记
 * 面板都从底部升到半屏，后面的正文实时可见。
 */
@Composable
fun ReaderToolbarOverlay(
    state: ReaderToolbarState,
    visible: Boolean,
    onBack: () -> Unit,
    onDarkModeChange: (Boolean) -> Unit,
    onFontSizeChange: (Int) -> Unit,
    onBrightnessChange: (Float) -> Unit,
    onOrientationChange: (String) -> Unit,
    onPageChange: (Int) -> Unit,
    onTtsStart: () -> Unit,
    onTtsStop: () -> Unit,
    onTocJump: (Int) -> Unit,
    onAddBookmark: () -> Unit,
    onVisibleChange: (Boolean) -> Unit = {},
    onAutoScroll: (mode: String, speed: Float) -> Unit = { _, _ -> },
    onSearch: (query: String, nthMatch: Int) -> Unit = { _, _ -> },
    onSearchRequest: () -> Unit = {},
    onReplaceAll: (from: String, to: String) -> Unit = { _, _ -> },
    book: BookEntity? = null,
    sessions: List<ReadingSessionEntity> = emptyList(),
    coverUrl: String? = null,
    onToggleFavorite: () -> Unit = {},
    onPrevChapter: () -> Unit = {},
    onNextChapter: () -> Unit = {},
    onPageTextCopy: () -> Unit = {},
    onBookmarkManage: () -> Unit = {},
    currentVisualOptions: VisualOptions = VisualOptions(),
    currentControlOptions: com.booknext.app.ui.reader.options.ControlOptions = com.booknext.app.ui.reader.options.ControlOptions(),
    currentOtherOptions: com.booknext.app.ui.reader.options.OtherOptions = com.booknext.app.ui.reader.options.OtherOptions(),
    onSaveVisualOptions: (VisualOptions) -> Unit = {},
    onSaveControlOptions: (com.booknext.app.ui.reader.options.ControlOptions) -> Unit = {},
    onSaveOtherOptions: (com.booknext.app.ui.reader.options.OtherOptions) -> Unit = {},
    nameReplacements: String = "",
    onNameReplaceChange: (String) -> Unit = {},
    onSaveSetting: (key: String, value: Any) -> Unit = { _, _ -> },
    onSetTranslateEngine: (String) -> Unit = {},
    onSetTranslateTargetLang: (String) -> Unit = {},
    onTranslateText: () -> Unit = {},
    onDictionaryLookup: () -> Unit = {},
    onSetReaderBgColor: (String) -> Unit = {},
    readerBgColor: String = "",
    ttsState: TtsState = TtsState(),
    onTtsStateChange: (TtsState) -> Unit = {},
    onOpenTtsSettings: () -> Unit = {},
    ttsNeuralState: com.booknext.app.voice.MeloTtsState = com.booknext.app.voice.MeloTtsState.NotDownloaded,
    ttsUseNeural: Boolean = false,
    onTtsUseNeural: (Boolean) -> Unit = {},
    onDownloadTtsVoice: () -> Unit = {},
    onDeleteTtsVoice: () -> Unit = {},
    onSetCoverFromScreenshot: (bookId: String, filePath: String) -> Unit = { _, _ -> },
    onBilingualModeChange: (BilingualMode) -> Unit = {},
    onBilingualOnlineProviderChange: (String) -> Boolean = { false },
    onBilingualOfflineModelChange: (String) -> Boolean = { false },
    onBilingualLocalModelChange: (String) -> Boolean = { false },
    onBilingualGeneralServiceChange: (String) -> Boolean = { false },
    onBilingualPrefetchChange: (BilingualPrefetch) -> Unit = {},
    onBilingualClearUnusable: () -> Unit = {},
    onBilingualTranslateCurrentPage: () -> Unit = {},
    onBilingualTranslateNextPage: () -> Unit = {},
    onBilingualFontScaleChange: (Float) -> Unit = {},
    onBilingualOpacityChange: (Float) -> Unit = {},
    onBilingualFontFamilyChange: (String) -> Unit = {},
    onBilingualLineHeightChange: (Float) -> Unit = {},
    onBilingualColorChange: (String) -> Unit = {},
    onBilingualClearChapterCache: () -> Unit = {},
    onBilingualExportCurrent: () -> Unit = {},
    onBilingualExportAll: () -> Unit = {},
    onBilingualUnitModeChange: (BilingualUnitMode) -> Unit = {},
    /** PDF 原版：Aa 面板里换成 PDF 视图设置；目录面板里多一个缩略图页 */
    pdfThumbs: (@Composable (onJump: (Int) -> Unit) -> Unit)? = null,
    /** 笔记面板里点一条划线：跳到它在正文里的位置（EPUB 按位置，PDF 原版按页码） */
    onNoteJump: (AnnotationEntity) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val bridge = LocalReaderBridge.current
    val night = bridge?.look?.isNight(bridge.systemDark) ?: state.darkMode
    val accent = bridge?.accent ?: MaterialTheme.colorScheme.primary
    val base = if (night) InkDark else InkLight
    val scheme = base.copy(primary = accent, onPrimary = if (night) Color(0xFF1A1A1A) else Color.White)
    val barBg = bridge?.let { Color(it.look.bg(it.systemDark)) } ?: base.surface
    val barFg = bridge?.let { Color(it.look.fg(it.systemDark)) } ?: base.onSurface

    // 面板状态优先用阅读页外层保存的那一份（繁简转换完成后阅读页重建，面板保持打开）
    val localPanel = remember { mutableStateOf<String?>(null) }
    var panel by (bridge?.panel ?: localPanel)
    var showSearch by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var showTtsSettings by remember { mutableStateOf(false) }
    // 第四轮新增：顶栏「更多工具」里的「跳转到章节」，弹小对话框输入章节号
    var showJumpDialog by remember { mutableStateOf(false) }
    BackHandler(enabled = panel != null || showSearch || showMore || showJumpDialog) {
        panel = null
        showSearch = false
        showJumpDialog = false
        showMore = false
    }
    BackHandler(enabled = panel == null && !showSearch && !showMore && visible) { onVisibleChange(false) }

    val captureScope = rememberCoroutineScope()
    fun setCover() {
        val b = book ?: return
        panel = null
        onVisibleChange(false)
        captureScope.launch(Dispatchers.IO) {
            delay(400)
            try {
                val act = activity ?: return@launch
                val decor = act.window.decorView
                if (decor.width <= 0 || decor.height <= 0) return@launch
                val full = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
                kotlinx.coroutines.withContext(Dispatchers.Main) { decor.draw(android.graphics.Canvas(full)) }
                val targetH = (decor.width / 0.72f).toInt().coerceAtMost(full.height)
                val fin = Bitmap.createBitmap(full, 0, ((full.height - targetH) / 2).coerceAtLeast(0), decor.width, targetH)
                val dir = File(context.filesDir, "covers").apply { mkdirs() }
                val f = File(dir, "${b.bookId}.jpg")
                FileOutputStream(f).use { fin.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                onSetCoverFromScreenshot(b.bookId, f.absolutePath)
                kotlinx.coroutines.withContext(Dispatchers.Main) { android.widget.Toast.makeText(context, "已设为封面", android.widget.Toast.LENGTH_SHORT).show() }
            } catch (e: Exception) {
                android.util.Log.w("ReaderToolbar", "截图设为封面失败: ${e.message}")
            }
        }
    }

    MaterialTheme(colorScheme = scheme) {
        Box(modifier = modifier.fillMaxSize()) {
            // 左边缘上下滑：调亮度
            EdgeBrightness(Modifier.align(Alignment.CenterStart), onBrightnessChange)

            // ── 顶栏 ──
            AnimatedVisibility(
                visible = visible && panel == null,
                enter = slideInVertically { -it } + fadeIn(),
                exit = slideOutVertically { -it } + fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                Surface(color = barBg.copy(alpha = 0.97f), contentColor = barFg) {
                    Column {
                        Row(
                            Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回书架") }
                            Text(
                                state.chapterTitle?.takeIf { it.isNotBlank() } ?: state.title,
                                style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                            )
                            bridge?.pdfSwitch?.let { PdfSwitchChip(it) }
                            val marked = state.currentPage in state.bookmarks
                            Box {
                                IconButton(onClick = { showMore = true }) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "更多工具")
                                }
                                DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                                    DropdownMenuItem(
                                        text = { Text(if (marked) "取消书签" else "加书签") },
                                        leadingIcon = {
                                            Icon(
                                                if (marked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                                                null,
                                                tint = if (marked) accent else barFg,
                                            )
                                        },
                                        onClick = { showMore = false; onAddBookmark() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("搜索") },
                                        leadingIcon = { Icon(Icons.Default.Search, null) },
                                        onClick = {
                                            showMore = false
                                            showSearch = true
                                            onSearchRequest()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (state.isTtsPlaying) "听书中" else "听书") },
                                        leadingIcon = { Icon(Icons.Default.Headphones, null) },
                                        onClick = {
                                            showMore = false
                                            if (!state.isTtsPlaying) onTtsStart()
                                            panel = "tts"
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("笔记") },
                                        leadingIcon = { Icon(Icons.Default.EditNote, null) },
                                        onClick = { showMore = false; panel = "notes" },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("跳转到章节") },
                                        leadingIcon = { Icon(Icons.Filled.FormatListNumbered, null) },
                                        onClick = { showMore = false; showJumpDialog = true },
                                    )
                                }
                            }
                        }
                        state.bilingualStatus?.takeIf { it.isNotBlank() }?.let { msg ->
                            Text(
                                msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (msg.contains("失败") || msg.contains("没") || msg.contains("不可") || msg.contains("限流")) barFg else accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }

            // ── 底栏 ──
            AnimatedVisibility(
                visible = visible && panel == null,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                Surface(color = barBg.copy(alpha = 0.97f), contentColor = barFg) {
                    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(top = 6.dp, bottom = 4.dp)) {
                        ProgressArea(state, accent, barFg, onPageChange)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                            BarButton(Icons.AutoMirrored.Filled.FormatListBulleted, "目录") { panel = "toc" }
                            BarButton(Icons.Default.TextFields, "设置") { panel = "aa" }
                            state.bilingualMode?.let { mode ->
                                BilingualControl(
                                    mode = mode,
                                    engine = state.bilingualEngine ?: TrEngine.GENERAL,
                                    engineLabel = state.bilingualEngineLabel,
                                    status = state.bilingualStatus,
                                    onlineProviders = state.bilingualOnlineProviders,
                                    onlineProviderId = state.bilingualOnlineProviderId,
                                    offlineModels = state.bilingualOfflineModels,
                                    offlineModelId = state.bilingualOfflineModelId,
                                    localModels = state.bilingualLocalModels,
                                    localModelId = state.bilingualLocalModelId,
                                    generalServices = state.bilingualGeneralServices,
                                    generalServiceKey = state.bilingualGeneralServiceKey,
                                    prefetch = state.bilingualPrefetch,
                                    cacheCount = state.bilingualCacheCount,
                                    unusableCount = state.bilingualUnusableCount,
                                    fontScale = state.bilingualFontScale,
                                    opacity = state.bilingualOpacity,
                                    fontFamily = state.bilingualFontFamily,
                                    lineHeight = state.bilingualLineHeight,
                                    color = state.bilingualColor,
                                    accent = accent,
                                    unitMode = state.bilingualUnitMode,
                                    onUnitMode = onBilingualUnitModeChange,
                                    onMode = onBilingualModeChange,
                                    onOnlineProvider = onBilingualOnlineProviderChange,
                                    onOfflineModel = onBilingualOfflineModelChange,
                                    onLocalModel = onBilingualLocalModelChange,
                                    onGeneralService = onBilingualGeneralServiceChange,
                                    onPrefetch = onBilingualPrefetchChange,
                                    onClearUnusable = onBilingualClearUnusable,
                                    onTranslateCurrentPage = onBilingualTranslateCurrentPage,
                                    onTranslateNextPage = onBilingualTranslateNextPage,
                                    onFontScale = onBilingualFontScaleChange,
                                    onOpacity = onBilingualOpacityChange,
                                    onFontFamily = onBilingualFontFamilyChange,
                                    onLineHeight = onBilingualLineHeightChange,
                                    onColor = onBilingualColorChange,
                                    onClearChapterCache = onBilingualClearChapterCache,
                                    onExportCurrent = onBilingualExportCurrent,
                                    onExportAll = onBilingualExportAll,
                                    bottomBar = true,
                                )
                            }
                            bridge?.openAiBook?.let { open -> BarButton(com.booknext.app.ui.common.BookNextIcons.AiAssistant, "AI读书") { open() } }
                        }
                    }
                }
            }

            // ── 半屏面板 ──
            AnimatedVisibility(
                visible = panel != null,
                enter = slideInVertically(spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)) { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                // 点面板外面关闭
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { panel = null } })
                    HalfSheet(Modifier.align(Alignment.BottomCenter), onClose = { panel = null }) {
                        when (panel) {
                            "toc" -> TocSheet(state, accent, pdfThumbs, onJump = { onTocJump(it); panel = null },
                                onBookmarkJump = { onPageChange(it); panel = null }, onSetCover = { setCover() })
                            "tts" -> Column(Modifier.padding(bottom = 8.dp)) {
                                Text("听书", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                                TtsControlPanel(
                                    isTtsPlaying = state.isTtsPlaying,
                                    onStop = { onTtsStop(); panel = null },
                                    onTogglePlay = { if (state.isTtsPlaying) onTtsStop() else onTtsStart() },
                                    onSettings = { showTtsSettings = true },
                                    isLoading = state.isTtsLoading,
                                    ttsState = ttsState,
                                    onTtsStateChange = onTtsStateChange,
                                    info = bridge?.tts?.stats?.let { TtsEstimate.line(it) },
                                    // 高亮当前句、翻页跟随只对 EPUB（含 TXT、PDF 电子书形态）有效
                                    highlight = bridge?.tts?.takeIf { bridge?.kind == "epub" }?.highlight,
                                    onHighlight = { bridge?.tts?.setHighlight?.invoke(it) },
                                    follow = bridge?.tts?.takeIf { bridge?.kind == "epub" }?.follow,
                                    onFollow = { bridge?.tts?.setFollow?.invoke(it) },
                                )
                            }
                            "aa" -> ReaderSettingsPanel(onOrientationChange = { key -> onOrientationChange(key); applyOrientation(activity, key) })
                            "notes" -> NotesSheet(state, bridge, book, onBookmarkJump = { onPageChange(it); panel = null },
                                onNoteJump = { onNoteJump(it); panel = null })
                        }
                    }
                }
            }

            if (showTtsSettings) {
                TtsSettingsDialog(ttsState = ttsState, onTtsStateChange = onTtsStateChange, onOpenTtsSettings = onOpenTtsSettings,
                    neuralState = ttsNeuralState, useNeural = ttsUseNeural,
                    onUseNeural = onTtsUseNeural, onDownloadVoice = onDownloadTtsVoice,
                    onDeleteVoice = onDeleteTtsVoice,
                    onDismiss = { showTtsSettings = false })
            }
            if (showSearch) {
                FindReplaceDialog(
                    onSearch = { q, nth -> onSearch(q, nth); showSearch = false },
                    onReplaceAll = { from, to -> onReplaceAll(from, to) },
                    onDismiss = { showSearch = false },
                )
            }
            if (showJumpDialog) {
                JumpToChapterDialog(
                    tocEntries = state.tocEntries,
                    onJump = { idx -> onTocJump(idx); showJumpDialog = false },
                    onDismiss = { showJumpDialog = false },
                )
            }
        }
    }
}

/**
 * 跳转到章节（第四轮新增）：输入章节号直接跳，不用在目录里一条条找。
 * [tocEntries] 的顺序就是章节顺序，输入框显示给用户的是「第几章」（从 1 开始），
 * 内部转换成 [TocEntry.index] 交给已有的 [onJump]（就是顶栏的 onTocJump）。
 */
@Composable
private fun JumpToChapterDialog(
    tocEntries: List<TocEntry>,
    onJump: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val total = tocEntries.size
    val n = text.trim().toIntOrNull()
    val valid = total > 0 && n != null && n in 1..total
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("跳转到章节") },
        text = {
            Column {
                Text(if (total > 0) "共 $total 章，输入要跳到第几章" else "这本书还没有章节目录")
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.filter { c -> c.isDigit() } },
                    label = { Text("章节号") },
                    singleLine = true,
                    enabled = total > 0,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { n?.let { idx -> tocEntries.getOrNull(idx - 1)?.let { onJump(it.index) } } }, enabled = valid) {
                Text("跳转")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun PdfSwitchChip(s: PdfSwitch) {
    val label = when {
        s.progress != null -> "转换中 ${(s.progress * 100).toInt()}%"
        s.label != null -> s.label
        s.reflow -> "原版"
        else -> "电子书"
    }
    val ctx = LocalContext.current
    FilledTonalButton(
        onClick = {
            if (s.enabled) s.onToggle()
            else android.widget.Toast.makeText(ctx, s.reason ?: "这本 PDF 不能转成电子书", android.widget.Toast.LENGTH_LONG).show()
        },
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
        modifier = Modifier.height(36.dp),
        colors = if (s.enabled) ButtonDefaults.filledTonalButtonColors() else ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)),
    ) {
        Icon(if (s.reflow) Icons.Default.PictureAsPdf else Icons.Default.AutoStories, null, Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun ProgressArea(state: ReaderToolbarState, accent: Color, fg: Color, onPageChange: (Int) -> Unit) {
    val total = state.totalPages.coerceAtLeast(1)
    var drag by remember { mutableStateOf<Float?>(null) }
    var backTo by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(backTo) { if (backTo != null) { delay(12_000); backTo = null } }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val shown = drag?.toInt()
            val line = if (shown != null) {
                val toc = state.tocEntries.lastOrNull { it.index <= shown }?.title
                "第 ${shown + 1} / $total ${state.pageLabel}" + (toc?.let { " · $it" } ?: "")
            } else state.progressLine ?: "第 ${state.currentPage + 1} / $total ${state.pageLabel}"
            Text(line, style = MaterialTheme.typography.labelMedium.tnum(), color = if (shown != null) accent else fg.copy(alpha = 0.75f),
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            val b = backTo
            if (b != null && drag == null) {
                TextButton(onClick = { onPageChange(b); backTo = null }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("回到第 ${b + 1} ${state.pageLabel}", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        if (total > 1) {
            Slider(
                value = (drag ?: state.currentPage.toFloat()).coerceIn(0f, (total - 1).toFloat()),
                onValueChange = { drag = it },
                onValueChangeFinished = {
                    val target = drag?.toInt()
                    if (target != null && target != state.currentPage) { backTo = state.currentPage; onPageChange(target) }
                    drag = null
                },
                valueRange = 0f..(total - 1).toFloat(),
                colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = accent.copy(alpha = 0.2f)),
                modifier = Modifier.fillMaxWidth().height(36.dp),
            )
        }
    }
}

@Composable
private fun BarButton(icon: ImageVector, label: String, tint: Color = LocalContentColor.current, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).widthIn(min = 64.dp).heightIn(min = 52.dp).padding(4.dp),
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(24.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = tint)
    }
}

/** 半屏面板：最高 60% 屏幕，顶部有拖动条 */
@Composable
fun HalfSheet(modifier: Modifier = Modifier, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val maxH = (LocalConfiguration.current.screenHeightDp * 0.62f).dp
    Surface(
        modifier = modifier.fillMaxWidth().heightIn(max = maxH).pointerInput(Unit) { detectTapGestures { } },
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
        shadowElevation = 12.dp,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Box(Modifier.fillMaxWidth().height(28.dp).pointerInput(Unit) {
                detectVerticalDragGestures { _, dy -> if (dy > 18f) onClose() }
            }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(width = 36.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.outline))
            }
            content()
        }
    }
}

@Composable
private fun EdgeBrightness(modifier: Modifier, onBrightnessChange: (Float) -> Unit) {
    val activity = LocalContext.current as? Activity
    var level by remember { mutableFloatStateOf(-1f) }
    var showing by remember { mutableStateOf(false) }
    LaunchedEffect(showing, level) { if (showing) { delay(1200); showing = false } }
    Box(modifier.fillMaxHeight(0.7f).width(22.dp).pointerInput(Unit) {
        detectVerticalDragGestures(onDragEnd = { onBrightnessChange(level) }) { change, dy ->
            change.consume()
            val cur = if (level < 0f) (activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0f } ?: 0.5f) else level
            level = (cur - dy / size.height).coerceIn(0.02f, 1f)
            applyBrightness(activity, level)
            showing = true
        }
    })
    if (showing) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Surface(shape = RoundedCornerShape(12.dp), color = Color.Black.copy(alpha = 0.6f), contentColor = Color.White) {
                Text("亮度 ${(level * 100).toInt()}%", modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
            }
        }
    }
}

@Composable
private fun TocSheet(
    state: ReaderToolbarState,
    accent: Color,
    pdfThumbs: (@Composable (onJump: (Int) -> Unit) -> Unit)?,
    onJump: (Int) -> Unit,
    onBookmarkJump: (Int) -> Unit,
    onSetCover: () -> Unit,
) {
    var tab by remember { mutableIntStateOf(0) }
    val tabs = buildList { add("目录"); if (pdfThumbs != null) add("缩略图"); add("书签") }
    Column {
        TabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
            tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
        }
        when (tabs[tab]) {
            "目录" -> {
                if (state.tocEntries.isEmpty()) {
                    Text("这本书没有目录", modifier = Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    val cur = state.tocEntries.indexOfLast { it.index <= state.currentPage }.coerceAtLeast(0)
                    val ls = rememberLazyListState(initialFirstVisibleItemIndex = (cur - 3).coerceAtLeast(0))
                    LazyColumn(state = ls, modifier = Modifier.weight(1f, fill = false)) {
                        itemsIndexed(state.tocEntries) { i, e ->
                            Row(Modifier.fillMaxWidth().clickable { onJump(e.index) }.heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 12.dp)) {
                                Text(e.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    color = if (i == cur) accent else MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                                Text("${e.index + 1}", style = MaterialTheme.typography.labelMedium.tnum(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            "缩略图" -> pdfThumbs?.invoke(onBookmarkJump)
            else -> {
                if (state.bookmarks.isEmpty()) {
                    Text("还没有书签：点顶栏的书签按钮，或在正文顶部往下拉", modifier = Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    LazyColumn(Modifier.weight(1f, fill = false)) {
                        itemsIndexed(state.bookmarks.sorted()) { _, p ->
                            val toc = state.tocEntries.lastOrNull { it.index <= p }?.title
                            Row(Modifier.fillMaxWidth().clickable { onBookmarkJump(p) }.heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.Bookmark, null, tint = accent)
                                Spacer(Modifier.width(12.dp))
                                Text("第 ${p + 1} ${state.pageLabel}" + (toc?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            TextButton(onClick = onSetCover) { Icon(Icons.Default.Image, null); Spacer(Modifier.width(6.dp)); Text("把当前页设为封面") }
        }
    }
}

@Composable
private fun NotesSheet(
    state: ReaderToolbarState,
    bridge: ReaderBridge?,
    book: BookEntity?,
    onBookmarkJump: (Int) -> Unit,
    onNoteJump: (AnnotationEntity) -> Unit,
) {
    val anns = bridge?.annotations ?: emptyList()
    val night = bridge?.look?.isNight(bridge.systemDark) ?: false
    val ctx = LocalContext.current
    // PDF（原版和电子书形态）的笔记按原版页码分组；其他格式按时间倒序
    val isPdf = bridge?.pdfSwitch != null
    val starts = bridge?.pdfStarts ?: emptyList()
    val groups = remember(anns, isPdf, starts) {
        if (isPdf) Excerpts.groupByPage(anns.sortedBy { it.createdAt }) { Excerpts.pageOf(it.locatorJson, starts) }
        else listOf(Excerpts.PageGroup(null, anns.sortedByDescending { it.createdAt }))
    }
    fun copy(a: AnnotationEntity) {
        val text = Excerpts.copyText(
            a.selectedText, a.note, book?.title ?: state.title, book?.author ?: "",
            Excerpts.chapterOf(a.locatorJson), page = if (isPdf) Excerpts.pageOf(a.locatorJson, starts) else null,
        )
        val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("BookNext", text))
        android.widget.Toast.makeText(ctx, "已复制（带出处）", android.widget.Toast.LENGTH_SHORT).show()
    }
    Column {
        Text("笔记", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        if (anns.isEmpty() && state.bookmarks.isEmpty()) {
            Text("长按文字可以划线、写想法；书签在顶栏或正文顶部下拉添加。", modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(Modifier.weight(1f, fill = false)) {
            groups.forEach { g ->
                if (isPdf) item(key = "page_${g.page}") {
                    Text(
                        if (g.page != null) "第 ${g.page} 页" else "页码未知",
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 2.dp),
                    )
                }
                itemsIndexed(g.items, key = { _, a -> a.id }) { _, a ->
                    NoteItem(a, night, unlocated = a.id in (bridge?.unlocated ?: emptySet()), onClick = { onNoteJump(a) }, onCopy = { copy(a) },
                        onDelete = { bridge?.onDeleteAnnotation?.invoke(a.id) })
                }
            }
            if (state.bookmarks.isNotEmpty()) {
                itemsIndexed(state.bookmarks.sorted()) { _, p ->
                    Row(Modifier.fillMaxWidth().clickable { onBookmarkJump(p) }.heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Bookmark, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Text("书签 · 第 ${p + 1} ${state.pageLabel}", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

/** 笔记面板里的一条：点它跳到正文，右边「复制（带出处）」「删除」 */
@Composable
private fun NoteItem(a: AnnotationEntity, night: Boolean, unlocated: Boolean = false, onClick: () -> Unit, onCopy: () -> Unit, onDelete: () -> Unit) {
    val st = HighlightStyles.of(a)
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 20.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)) {
        Box(Modifier.width(4.dp).heightIn(min = 40.dp).clip(RoundedCornerShape(2.dp))
            .background(Color(st.color).copy(alpha = if (st.underline) 1f else HighlightStyles.alpha(night) + 0.4f)))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(a.selectedText, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
            if (a.note.isNotBlank()) Text("${HighlightStyles.noteLabel(a)}：${a.note}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            Text(st.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // PDF 划线在当前形态里找不到原文（例如原版划的线，电子书里那段文字被拆开了）：标出来，不悄悄丢掉
            if (unlocated) Text("未能定位：当前形态里找不到这段原文，切换「原版 / 电子书」可以再看", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error)
        }
        IconButton(onClick = onCopy) { Icon(Icons.Default.ContentCopy, contentDescription = "复制这条笔记（带出处）") }
        IconButton(onClick = onDelete) { Icon(Icons.Default.DeleteOutline, contentDescription = "删除这条笔记") }
    }
}

fun applyOrientation(activity: Activity?, key: String) {
    activity?.requestedOrientation = when (key) {
        "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        "landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        "portrait_reverse" -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
        "landscape_reverse" -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
        else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
}

fun applyBrightness(activity: Activity?, value: Float) {
    val window = activity?.window ?: return
    val attrs = window.attributes
    attrs.screenBrightness = if (value < 0f) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else value
    window.attributes = attrs
}
