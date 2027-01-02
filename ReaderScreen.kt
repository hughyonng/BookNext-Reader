package com.booknext.app.ui.reader

import com.booknext.app.pdf.pipeline.*
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.booknext.app.pdf.reflow.ReflowLayout
import com.booknext.app.ui.common.BookAccent
import com.booknext.app.ui.reader.epub.EpubReaderScreen
import com.booknext.app.ui.reader.epub.BilingualViewModel
import com.booknext.app.ui.reader.html.HtmlReaderScreen
import com.booknext.app.ui.reader.look.Fonts
import com.booknext.app.ui.reader.look.ReadThemes
import com.booknext.app.ui.reader.look.Scenes
import com.booknext.app.ui.reader.pdf.PdfReaderScreen
import com.booknext.app.ui.reader.txt.TxtReaderScreen
import com.booknext.app.util.zh.ZhMode
import kotlinx.coroutines.delay

@Composable
fun ReaderScreen(
    bookId: String,
    onBack: () -> Unit,
    onOpenAiSettings: () -> Unit = {},
    onOpenPdfModels: () -> Unit = onOpenAiSettings,
    onOpenKnowledge: (String) -> Unit = {},
    onOpenVocab: (String) -> Unit = {},
    viewModel: ReaderViewModel = hiltViewModel(),
    assistant: AssistantViewModel = hiltViewModel(),
    aiBook: AiBookSessionViewModel = hiltViewModel(),
    bilingual: BilingualViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val book by viewModel.book.collectAsState()
    val progress by viewModel.progress.collectAsState()
    val ttsPlaying by viewModel.ttsPlaying.collectAsState()
    val annotations by viewModel.annotations.collectAsState()
    val vocabHighlightEnabled by viewModel.vocabHighlightEnabled.collectAsState()
    val vocabHighlightTiers by viewModel.vocabHighlightTiers.collectAsState()
    val vocabColors by viewModel.vocabColors.collectAsState()
    val sessions by viewModel.sessions.collectAsState()
    val bookmarks by viewModel.bookmarks.collectAsState()
    val keepScreenOnPref by viewModel.keepScreenOn.collectAsState()
    val nameReplacements by viewModel.nameReplacements.collectAsState()
    val smartIndentPref by viewModel.smartIndent.collectAsState()
    val removeExtraBlankPref by viewModel.removeExtraBlank.collectAsState()
    val readerVisualOptions by viewModel.visualOptions.collectAsState()
    val readerControlOptions by viewModel.controlOptions.collectAsState()
    val readerOtherOptions by viewModel.otherOptions.collectAsState()
    val ttsLoading by viewModel.ttsLoading.collectAsState()
    val ttsRate by viewModel.ttsRate.collectAsState()
    val ttsPitch by viewModel.ttsPitch.collectAsState()
    val ttsVolume by viewModel.ttsVolume.collectAsState()
    val ttsNeuralState by viewModel.ttsNeuralState.collectAsState()
    val ttsUseNeural by viewModel.ttsUseNeural.collectAsState()
    val ttsSelectedModel by viewModel.ttsSelectedModel.collectAsState()
    val ttsSpeakers by viewModel.ttsSpeakers.collectAsState()
    val ttsSentencePauseMs by viewModel.ttsSentencePauseMs.collectAsState()
    val ttsQwenPrepared by viewModel.ttsQwenPrepared.collectAsState()
    val ttsState = remember(
        ttsRate,
        ttsPitch,
        ttsVolume,
        ttsSelectedModel,
        ttsSpeakers,
        ttsSentencePauseMs,
        ttsQwenPrepared,
    ) {
        TtsState(
            ttsRate,
            ttsPitch,
            ttsVolume,
            ttsSelectedModel,
            ttsSpeakers,
            ttsSentencePauseMs,
            previewVoice = { speakerId ->
                viewModel.previewTtsVoice(ttsSelectedModel, speakerId)
            },
            qwenPrepared = ttsQwenPrepared,
        )
    }
    val ttsPaused by viewModel.ttsPaused.collectAsState()
    val ttsFromHere by viewModel.ttsFromHere.collectAsState()
    val ttsCurrent by viewModel.ttsCurrent.collectAsState()
    val ttsFinished by viewModel.ttsFinished.collectAsState()
    val ttsStats by viewModel.ttsStats.collectAsState()
    val ttsHighlight by viewModel.ttsHighlight.collectAsState()
    val ttsFollow by viewModel.ttsFollow.collectAsState()
    // 工具栏开着的面板放在这里：繁简转换完成换文件、阅读页重建后面板不会自己收起
    val panelState = remember { mutableStateOf<String?>(null) }
    LaunchedEffect(panelState.value, ttsUseNeural, ttsSelectedModel) {
        if (panelState.value == "tts") viewModel.warmListeningPanel()
    }
    // Let the reader settle before a bounded, memory-gated warmup. Opening the
    // listening panel still requests it immediately; the engine lock deduplicates.
    val readerReady = state is ReaderState.Ready
    LaunchedEffect(bookId, readerReady, ttsUseNeural, ttsSelectedModel, ttsQwenPrepared) {
        if (readerReady && ttsUseNeural && !ttsQwenPrepared && ttsSelectedModel == com.booknext.app.voice.OfflineTtsModel.QWEN3_06B_Q4) {
            delay(900)
            viewModel.warmListeningPanel(proactive = true)
        }
    }

    val look by viewModel.look.collectAsState()
    val bookLook by viewModel.bookLook.collectAsState()
    val autoVertical by viewModel.autoVertical.collectAsState()
    val pdf by viewModel.pdf.collectAsState()
    val zhFile by viewModel.zhFile.collectAsState()
    val zhProgress by viewModel.zhProgress.collectAsState()
    val zhAsk by viewModel.zhAsk.collectAsState()
    val message by viewModel.message.collectAsState()
    // 扫描版 PDF 的文字识别进度（App 级后台任务，离开阅读页也在跑）
    val ocrStates by com.booknext.app.pdf.ocr.PdfOcr.states.collectAsState()
    // PDF 划线在当前形态里找不到原文的（笔记面板里标「未能定位」）
    var unlocated by remember(bookId) { mutableStateOf<Set<String>>(emptySet()) }
    var showPdfConversion by remember { mutableStateOf(false) }
    val pdfTasks by viewModel.pdfTasks.statuses.collectAsState()
    val pdfTask=pdfTasks[bookId]
    val pdfToastContext=LocalContext.current
    LaunchedEffect(bookId,pdfTask?.draft,pdf?.sourceSha) {
        viewModel.refreshPdfDrafts()
        if(pdfTask?.phase in setOf(PdfConversionPhase.READY,PdfConversionPhase.NEEDS_REVIEW) && pdfTask?.draft!=null && pdf?.sourceSha==pdfTask.sourceSha256){
            showPdfConversion=false
            if(pdfTask.visionFallback>0)Toast.makeText(pdfToastContext,"${pdfTask.visionFallback} 页未通过视觉核验，已保留基础排版",Toast.LENGTH_LONG).show()
            viewModel.openCompletedStructuredPdf(pdfTask)
        }
    }

    val context = LocalContext.current
    val activity = context as? android.app.Activity
    // Load the weights while the reader opens. The actual inference warmup
    // still waits for layout to settle and both share the engine lock.
    LaunchedEffect(bookId, activity, ttsUseNeural, ttsSelectedModel, ttsQwenPrepared) {
        if (activity != null && ttsUseNeural && !ttsQwenPrepared &&
            ttsSelectedModel == com.booknext.app.voice.OfflineTtsModel.QWEN3_06B_Q4) {
            viewModel.setActivity(activity)
            delay(200)
            viewModel.warmListeningPanel(proactive = true, weightsOnly = true)
        }
    }
    val sysDark = isSystemInDarkTheme()
    val night = look.isNight(sysDark)

    var showAnnotationDialog by remember { mutableStateOf(false) }
    var selectedText by remember { mutableStateOf("") }
    var selectedLocator by remember { mutableStateOf("") }
    var showNoteDialog by remember { mutableStateOf(false) }
    // 长按菜单打开的：写想法、阅读助手（翻译 / 解读）、金句卡片
    var thoughtFor by remember { mutableStateOf<SelectionPayload?>(null) }
    var assistantOpen by remember { mutableStateOf(false) }
    var quoteFor by remember { mutableStateOf<SelectionPayload?>(null) }
    // 长按菜单「词典」打开的查词卡片
    var dictFor by remember { mutableStateOf<SelectionPayload?>(null) }
    // 从 AI 解读「做金句卡片」进来时卡片上预填的想法（一句话结论）
    var quoteThought by remember { mutableStateOf("") }
    // AI 读书面板（问这本书 / 本章要点 / 前情提要 / 人物关系）
    var aiBookOpen by remember { mutableStateOf(false) }
    val menuPrefs = remember { SelectionMenuPrefs(context) }
    var showRest by remember { mutableStateOf(false) }
    var restRound by remember { mutableIntStateOf(0) }

    // 离开阅读页时清掉内存里的全文索引（AI 读书用）
    DisposableEffect(bookId) { onDispose { com.booknext.app.ai.AiCorpus.clear() } }
    LaunchedEffect(bookId) {
        viewModel.loadBook(bookId)
        viewModel.loadAnnotations(bookId)
        viewModel.loadSessions(bookId)
        activity?.let { viewModel.setActivity(it) }
    }
    LaunchedEffect(message) {
        message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show(); viewModel.consumeMessage() }
    }

    // 屏幕常亮：设置里打开，或开了「沉浸」
    LaunchedEffect(keepScreenOnPref, look.immersive) {
        val w = activity?.window ?: return@LaunchedEffect
        if (keepScreenOnPref || look.immersive) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    // 沉浸：隐藏状态栏和导航栏（从边缘滑动可临时呼出）；离开阅读页时恢复
    DisposableEffect(look.immersive) {
        val ctrl = activity?.window?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }
        if (ctrl != null) {
            if (look.immersive) {
                ctrl.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                ctrl.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else ctrl.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        onDispose { ctrl?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
    // 状态栏图标颜色跟着正文背景深浅走；离开阅读页时换回界面（书架等）的深浅
    val uiDark = com.booknext.app.ui.common.LocalDarkUi.current
    LaunchedEffect(night) {
        val w = activity?.window ?: return@LaunchedEffect
        androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).isAppearanceLightStatusBars = !night
    }
    DisposableEffect(Unit) {
        onDispose {
            activity?.window?.let { w -> androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).isAppearanceLightStatusBars = !uiDark }
        }
    }
    // 夜读定时：时段内自动打开；只有定时打开的才会被定时关掉
    LaunchedEffect(look.nightAuto, look.nightFrom, look.nightTo) {
        if (!look.nightAuto) return@LaunchedEffect
        while (true) {
            val c = java.util.Calendar.getInstance()
            val minute = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
            val inWin = Scenes.inNightWindow(minute, look.nightFrom, look.nightTo)
            val l = viewModel.look.value
            if (inWin && Scenes.NIGHT !in l.scenes) viewModel.updateLook { Scenes.toggle(it, Scenes.NIGHT, true).copy(nightByTimer = true) }
            if (!inWin && Scenes.NIGHT in l.scenes && l.nightByTimer) viewModel.toggleScene(Scenes.NIGHT, false)
            delay(60_000)
        }
    }
    // 护眼：连续读够 N 分钟提醒休息
    val eyeOn = Scenes.EYE in look.scenes
    LaunchedEffect(eyeOn, look.eyeMinutes, restRound) {
        if (!eyeOn) return@LaunchedEffect
        delay(look.eyeMinutes * 60_000L)
        showRest = true
    }

    val s = state
    val fmt = (s as? ReaderState.Ready)?.format?.lowercase() ?: ""
    val reflowOn = fmt == "pdf" && pdf?.form == "reflow" && pdf?.reflow != null
    val kind = when {
        reflowOn -> "epub"
        fmt == "pdf" -> "pdf"
        fmt == "epub" -> "epub"
        else -> "txt"
    }
    val vertical = kind == "epub" && (bookLook.vertical ?: (autoVertical && !reflowOn))
    val accent = Color(BookAccent.accent(book?.coverColor, night))
    val p = pdf
    val ocrState = ocrStates[bookId]
    val ocrUi = if (fmt == "pdf" && p?.needsOcr == true) PdfOcrUi(
        needed = true,
        done = ocrState?.done ?: 0,
        total = ocrState?.total ?: 0,
        running = ocrState?.running == true,
        error = ocrState?.error,
        start = { viewModel.startOcr() },
        pause = { viewModel.pauseOcr() },
    ) else null
    // 扫描版还没识别完：顶栏按钮变成「识别文字」入口；识别完就和文字版一样能转电子书
    val structured = p?.draft?.takeIf{reflowOn}
    val readingKey = structured?.readingKey ?: bookId
    // Keep generated XHTML paragraph keys and chapter positions separate from original PDF.
    LaunchedEffect(readingKey) { bilingual.open(readingKey); aiBookOpen = false }
    val currentPhysical=progress.toIntOrNull() ?: 0
    val quickDraft=p?.draft?.takeIf{currentPhysical in it.range.indices} ?: p?.drafts?.firstOrNull{currentPhysical in it.range.indices}
    val taskActive=pdfTask?.active()==true
    val pdfSwitch = if (fmt == "pdf" && p != null) PdfSwitch(
        reflow = reflowOn,
        enabled = reflowOn || p.pageCount>0,
        reason = p.reason,
        onToggle = {
            if(taskActive || pdfTask?.phase in setOf(PdfConversionPhase.PAUSED,PdfConversionPhase.FAILED)) showPdfConversion=true
            else if(reflowOn) viewModel.togglePdfForm()
            else if(!taskActive && quickDraft!=null && pdfTask?.phase !in setOf(PdfConversionPhase.PAUSED,PdfConversionPhase.FAILED)) viewModel.openStructuredPdf(quickDraft)
            else showPdfConversion=true
        },
        label = when(pdfTask?.phase){
            PdfConversionPhase.RUNNING->"转换 ${pdfTask.visited}/${pdfTask.request.range.size}"
            PdfConversionPhase.PAUSING->"正在暂停"
            PdfConversionPhase.EXPORTING->if(pdfTask.visionVisited<pdfTask.visionTotal)"视觉 ${pdfTask.visionVisited}/${pdfTask.visionTotal}" else if(pdfTask.layoutVisited<pdfTask.layoutTotal)"排版 ${pdfTask.layoutVisited}/${pdfTask.layoutTotal}" else "生成电子书"
            PdfConversionPhase.PAUSED->"继续转换"
            PdfConversionPhase.FAILED->"转换失败"
            else->null
        },
        onConfigure=if(quickDraft!=null && !taskActive) { {showPdfConversion=true} } else null,
    ) else null
    val bridge = ReaderBridge(
        bookId = bookId,
        look = look,
        systemDark = sysDark,
        bookLook = bookLook,
        updateLook = { f -> viewModel.updateLook(f) },
        toggleScene = { sc, on -> viewModel.toggleScene(sc, on) },
        updateBook = { f -> viewModel.updateBook(f) },
        kind = kind,
        vertical = vertical,
        zhMode = ZhMode.of(bookLook.zh),
        zhProgress = zhProgress,
        pdfSwitch = pdfSwitch,
        annotations = if(structured!=null) annotations.filter { a -> a.locatorJson.contains("pdfv-${structured.id}/") } else annotations,
        onDeleteAnnotation = { viewModel.deleteAnnotation(it) },
        accent = accent,
        onPercent = { viewModel.savePercent(it) },
        charsPerMinute = 400,
        openAiBook = {
            val title = book?.title.orEmpty() + (structured?.takeUnless{it.fullBook}?.let{" (${it.label})"} ?: "")
            if (structured != null && com.booknext.app.ai.AiCorpus.state.value?.takeIf { it.bookKey == readingKey }?.chapters.isNullOrEmpty()) {
                Toast.makeText(context,"正在准备当前重排版本的文字，请稍后再试",Toast.LENGTH_SHORT).show()
            } else {
                aiBook.open(readingKey, title, book?.author.orEmpty()); aiBookOpen = true
            }
        },
        searchVariants = { viewModel.searchVariants(it) },
        selection = SelectionHandlers(
            onMark = { pl, kind, color ->
                if(structured!=null && !pl.locatorJson.contains("\"bnPage\"")) Toast.makeText(context,"无法确认选中文字的原版页码",Toast.LENGTH_SHORT).show()
                else viewModel.saveAnnotation(com.booknext.app.data.local.db.AnnotationEntity(
                    id = java.util.UUID.randomUUID().toString(), bookId = bookId, locatorJson = pl.locatorJson,
                    type = kind.key, color = color.color, selectedText = pl.text,
                ))
            },
            onRestyle = { a, kind, color -> viewModel.saveAnnotation(a.copy(type = kind.key, color = color.color)) },
            onDelete = { a -> viewModel.deleteAnnotation(a.id) },
            onAction = { a, pl ->
                selectedText = pl.text; selectedLocator = pl.locatorJson
                if(structured!=null && a in setOf(MenuAction.NOTE,MenuAction.QUOTE) && !pl.locatorJson.contains("\"bnPage\"")) {
                    Toast.makeText(context,"无法确认选中文字的原版页码",Toast.LENGTH_SHORT).show()
                } else when (a) {
                    MenuAction.NOTE -> thoughtFor = pl
                    MenuAction.DICT -> dictFor = pl
                    MenuAction.TRANSLATE, MenuAction.AI -> {
                        assistant.open(pl, if (a == MenuAction.AI) "explain" else "translate", bookId, book?.title ?: "", book?.author ?: "")
                        assistantOpen = true
                    }
                    MenuAction.QUOTE -> { quoteThought = ""; quoteFor = pl }
                    MenuAction.TTS -> viewModel.startTtsFromHere(pl.fromHere.ifBlank { pl.text })
                    else -> {}
                }
            },
        ),
        tts = TtsBridge(
            current = ttsCurrent, finished = ttsFinished, stats = ttsStats,
            highlight = ttsHighlight, follow = ttsFollow,
            setHighlight = { viewModel.setTtsHighlight(it) }, setFollow = { viewModel.setTtsFollow(it) },
            start = { text, fromHere, scope, tag, next -> viewModel.startTtsSession(text, fromHere, scope, tag, next) },
            prepareOpening = viewModel::prepareTtsOpening,
            cancelOpening = viewModel::cancelTtsOpening,
        ),
        panel = panelState,
        pdfStarts = p?.starts ?: emptyList(),
        pdfOcr = ocrUi,
        unlocated = unlocated,
        reportUnlocated = { set -> if (set != unlocated) unlocated = set },
    )

    val bgHex = ReadThemes.hex(look.bg(sysDark))
    val annotationsClick: () -> Unit = { if (selectedText.isNotEmpty()) showAnnotationDialog = true }
    val onTranslateText: () -> Unit = {
        if (selectedText.isEmpty()) Toast.makeText(context, "请先长按选择要翻译的文字", Toast.LENGTH_SHORT).show()
        else {
            assistant.open(SelectionPayload(selectedText, selectedLocator), "translate", bookId, book?.title ?: "", book?.author ?: "")
            assistantOpen = true
        }
    }
    // 「词典」已去掉：选中一个词时，翻译页签会自动变成查词；词典 App 在「用其他应用」里
    val onDictionaryLookup: () -> Unit = onTranslateText
    // 分级显色：点了渲染层包出来的单词，弹词典卡片（复用长按菜单「词典」同一张卡片，直接传词本身当 rawSelection 用）
    val onVocabWordTap: (String) -> Unit = { word -> dictFor = SelectionPayload(word, "") }
    val onSetCover: (String, String) -> Unit = { id, path -> viewModel.setCoverFromScreenshot(id, path) }
    val onTtsStateChange: (TtsState) -> Unit = { viewModel.setTtsState(it) }
    val onDarkModeChange: (Boolean) -> Unit = { on -> viewModel.toggleScene(Scenes.NIGHT, on) }

    CompositionLocalProvider(LocalReaderBridge provides bridge) {
        Box(Modifier.fillMaxSize().background(Color(look.bg(sysDark)))) {
            when (s) {
                is ReaderState.Idle, is ReaderState.Downloading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = accent) }
                }
                is ReaderState.Error -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                            Text(s.msg, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = { viewModel.loadBook(bookId) }) { Text("重试") }
                            TextButton(onClick = onBack) { Text("返回书架") }
                        }
                    }
                }
                is ReaderState.Ready -> {
                    val title = book?.title ?: ""
                    val epubFile = when {
                        reflowOn -> zhFile ?: p!!.reflow!!
                        else -> zhFile ?: s.file
                    }
                    when {
                        kind == "epub" -> {
                            val starts = p?.starts ?: emptyList()
                            // PDF 电子书形态：书签存原版页码，显示时换成电子书里的位置
                            val marks = if(structured!=null) bookmarks.filter{it in structured.range.indices}.map{it-structured.range.firstIndex}
                                else if (reflowOn) bookmarks.map { ReflowLayout.sectionForPage(starts, it) }.distinct() else bookmarks
                            key(epubFile.absolutePath, vertical) {
                                EpubReaderScreen(
                                    file = epubFile,
                                    title = title,
                                    initialPage = if (reflowOn) bookLook.altPos.coerceAtLeast(0) else progress.toIntOrNull() ?: 0,
                                    positionKey = bookId + if(structured!=null) ":structured:${structured.id}" else if (reflowOn) ":reflow" else ":orig",
                                    structuredPdf=structured,
                                    initialPdfPage=currentPhysical,
                                    onPdfPhysicalPage={ page -> structured?.let{viewModel.onStructuredPhysicalPage(it.id,page)} },
                                    fontSize = look.fontSize,
                                    darkMode = night,
                                    onBack = onBack,
                                    onProgressChange = { if (reflowOn) viewModel.onReflowPosition(it) else viewModel.savePageProgress(it) },
                                    onDarkModeChange = onDarkModeChange,
                                    onFontSizeChange = { v -> viewModel.updateLook { it.copy(fontSize = v) } },
                                    onOrientationChange = { viewModel.setScreenOrientation(it) },
                                    book = book,
                                    sessions = sessions,
                                    coverUrl = viewModel.coverUrl,
                                    onToggleFavorite = { viewModel.toggleFavorite() },
                                    currentVisualOptions = readerVisualOptions,
                                    currentControlOptions = readerControlOptions,
                                    currentOtherOptions = readerOtherOptions,
                                    bookmarks = marks,
                                    onAddBookmark = { idx -> viewModel.toggleBookmark(if(structured!=null) structured.range.firstIndex+idx else if (reflowOn) starts.getOrNull(idx) ?: idx else idx) },
                                    onTtsRequest = { viewModel.startTts(it) },
                                    isTtsPlaying = ttsPlaying,
                                    stopTts = { viewModel.stopTts() },
                                    ttsLoading = ttsLoading,
                                    ttsState = ttsState,
                                    onTtsStateChange = onTtsStateChange,
                                    onOpenTtsSettings = { viewModel.openTtsSettings() },
                                    ttsNeuralState = ttsNeuralState,
                                    ttsUseNeural = ttsUseNeural,
                                    onTtsUseNeural = viewModel::setTtsUseNeural,
                                    onDownloadTtsVoice = viewModel::downloadTtsVoice,
                                    onDeleteTtsVoice = viewModel::deleteTtsVoice,
                                    onSetCoverFromScreenshot = onSetCover,
                                    onTranslateText = onTranslateText,
                                    onDictionaryLookup = onDictionaryLookup,
                                    onAnnotationsClick = annotationsClick,
                                    onNoteClick = { showNoteDialog = true },
                                    onTextLongPress = { text -> selectedText = text; selectedLocator = "epub_sel" },
                                    readerBgColor = bgHex,
                                    bilingual = bilingual,
                                    dictionaryLookup = viewModel.dictionaryLookup,
                                    vocabHighlightEnabled = vocabHighlightEnabled,
                                    vocabEnabledTiers = vocabHighlightTiers,
                                    vocabColors = vocabColors,
                                    onVocabWordTap = onVocabWordTap,
                                    onOpenVocab = { onOpenVocab(bookId) },
                                )
                            }
                        }
                        kind == "pdf" -> PdfReaderScreen(
                            file = s.file,
                            title = title,
                            initialPage = progress.toIntOrNull() ?: 0,
                            onBack = onBack,
                            onProgressChange = { viewModel.savePageProgress(it) },
                            onDarkModeChange = onDarkModeChange,
                            onOrientationChange = { viewModel.setScreenOrientation(it) },
                            book = book,
                            sessions = sessions,
                            coverUrl = viewModel.coverUrl,
                            onToggleFavorite = { viewModel.toggleFavorite() },
                            bookmarks = bookmarks,
                            onAddBookmark = { viewModel.toggleBookmark(it) },
                            onTtsRequest = { viewModel.startTts(it) },
                            onTtsStop = { viewModel.stopTts() },
                            isTtsPlaying = ttsPlaying,
                        )
                        fmt == "html" || fmt == "htm" -> HtmlReaderScreen(
                            file = s.file,
                            title = title,
                            initialPage = progress.toIntOrNull() ?: 0,
                            fontSize = look.fontSize.toFloat(),
                            darkMode = night,
                            onBack = onBack,
                            onProgressChange = { viewModel.savePageProgress(it) },
                            onDarkModeChange = onDarkModeChange,
                            onFontSizeChange = { v -> viewModel.updateLook { it.copy(fontSize = v.toInt()) } },
                            onOrientationChange = { viewModel.setScreenOrientation(it.toString()) },
                            totalPages = 0,
                            book = book,
                            sessions = sessions,
                            coverUrl = viewModel.coverUrl,
                            onToggleFavorite = { viewModel.toggleFavorite() },
                            currentVisualOptions = readerVisualOptions,
                            currentControlOptions = readerControlOptions,
                            currentOtherOptions = readerOtherOptions,
                            onSaveVisualOptions = { viewModel.saveVisualOptions(it) },
                            onSaveControlOptions = { viewModel.saveControlOptions(it) },
                            onSaveOtherOptions = { viewModel.saveOtherOptions(it) },
                            bookmarks = bookmarks,
                            onAddBookmark = { viewModel.toggleBookmark(it) },
                        )
                        else -> TxtReaderScreen(
                            file = s.file,
                            title = title,
                            initialPage = progress.toIntOrNull() ?: 0,
                            fontSize = look.fontSize,
                            darkMode = night,
                            onBack = onBack,
                            onProgressChange = { viewModel.savePageProgress(it) },
                            onTtsRequest = { viewModel.startTts(it) },
                            isTtsPlaying = ttsPlaying,
                            onTtsStop = { viewModel.stopTts() },
                            onAnnotationsClick = annotationsClick,
                            onNoteClick = { showNoteDialog = true },
                            onTextLongPress = { text, loc, start, end ->
                                selectedText = text
                                selectedLocator = if (loc >= 0) "txt_line_${loc}_${start}_${end}" else "0"
                            },
                            onDarkModeChange = onDarkModeChange,
                            onFontSizeChange = { v -> viewModel.updateLook { it.copy(fontSize = v) } },
                            book = book,
                            sessions = sessions,
                            annotations = annotations,
                            coverUrl = viewModel.coverUrl,
                            onToggleFavorite = { viewModel.toggleFavorite() },
                            onSaveVisualOptions = { viewModel.saveVisualOptions(it) },
                            onSaveControlOptions = { viewModel.saveControlOptions(it) },
                            onSaveOtherOptions = { viewModel.saveOtherOptions(it) },
                            bookmarks = bookmarks,
                            onAddBookmark = { viewModel.toggleBookmark(it) },
                            nameReplacements = nameReplacements,
                            onNameReplaceChange = { viewModel.setNameReplacements(it) },
                            smartIndent = smartIndentPref,
                            removeExtraBlank = removeExtraBlankPref,
                            fontFamily = Fonts.legacyName(look.effectiveFont(sysDark)),
                            lineSpacing = look.effectiveLineSpacing(sysDark),
                            onOrientationChange = { viewModel.setScreenOrientation(it) },
                            onTranslateText = onTranslateText,
                            onDictionaryLookup = onDictionaryLookup,
                            readerBgColor = bgHex,
                            showStatusBar = false,
                            showNavBar = false,
                            showProgressBar = true,
                            ttsState = ttsState,
                            onTtsStateChange = onTtsStateChange,
                            onOpenTtsSettings = { viewModel.openTtsSettings() },
                            ttsNeuralState = ttsNeuralState,
                            ttsUseNeural = ttsUseNeural,
                            onTtsUseNeural = viewModel::setTtsUseNeural,
                            onDownloadTtsVoice = viewModel::downloadTtsVoice,
                            onDeleteTtsVoice = viewModel::deleteTtsVoice,
                            onSetCoverFromScreenshot = onSetCover,
                            ttsLoading = ttsLoading,
                            dictionaryLookup = viewModel.dictionaryLookup,
                            vocabHighlightEnabled = vocabHighlightEnabled,
                            vocabEnabledTiers = vocabHighlightTiers,
                            vocabColors = vocabColors,
                            onVocabWordTap = onVocabWordTap,
                            onOpenVocab = { onOpenVocab(bookId) },
                        )
                    }
                }
            }
            // 调暗：半透明黑色遮罩（不改系统亮度，所有主题都能用）
            if (look.dim > 0.01f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = look.dim.coerceIn(0f, 0.6f))))
            // 繁简转换进度
            zhProgress?.let { pr ->
                Surface(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 8.dp), shape = RoundedCornerShape(16.dp),
                    color = Color.Black.copy(alpha = 0.65f), contentColor = Color.White) {
                    Text("正在转换繁简 ${(pr * 100).toInt()}%，先显示原文", modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.labelMedium)
                }
            }
            // 「从这里朗读」的迷你播放条
            if(fmt=="pdf" && pdfTask!=null && pdfTask.phase in setOf(PdfConversionPhase.RUNNING,PdfConversionPhase.PAUSING,PdfConversionPhase.EXPORTING,PdfConversionPhase.PAUSED,PdfConversionPhase.FAILED)){
                Surface(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top=60.dp,start=16.dp,end=16.dp),
                    shape=RoundedCornerShape(12.dp),color=MaterialTheme.colorScheme.surfaceContainerHigh,tonalElevation=3.dp){
                    Column(Modifier.padding(horizontal=12.dp,vertical=4.dp)){
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Text(when(pdfTask.phase){
                                PdfConversionPhase.RUNNING->"转换中 ${pdfTask.visited}/${pdfTask.request.range.size} 页"
                                PdfConversionPhase.PAUSING->"正在暂停"
                                PdfConversionPhase.EXPORTING->if(pdfTask.visionVisited<pdfTask.visionTotal)"视觉分析 ${pdfTask.visionVisited}/${pdfTask.visionTotal} 页" else if(pdfTask.layoutVisited<pdfTask.layoutTotal)"版面重建 ${pdfTask.layoutVisited}/${pdfTask.layoutTotal} 页" else "正在生成电子书与目录"
                                PdfConversionPhase.PAUSED->"转换已暂停"
                                else->"转换失败"
                            },style=MaterialTheme.typography.bodySmall,modifier=Modifier.weight(1f))
                            if(pdfTask.phase in setOf(PdfConversionPhase.RUNNING,PdfConversionPhase.EXPORTING))TextButton(onClick=viewModel::pauseStructuredPdf){Text("暂停")}
                            if(pdfTask.phase in setOf(PdfConversionPhase.PAUSED,PdfConversionPhase.FAILED))TextButton(onClick={showPdfConversion=true}){Text("继续")}
                        }
                        if(pdfTask.phase==PdfConversionPhase.EXPORTING && pdfTask.visionVisited<pdfTask.visionTotal)LinearProgressIndicator(progress={pdfTask.visionVisited.toFloat()/pdfTask.visionTotal},modifier=Modifier.fillMaxWidth())
                        else if(pdfTask.phase==PdfConversionPhase.EXPORTING && pdfTask.layoutTotal>0 && pdfTask.layoutVisited<pdfTask.layoutTotal)LinearProgressIndicator(progress={pdfTask.layoutVisited.toFloat()/pdfTask.layoutTotal},modifier=Modifier.fillMaxWidth())
                        else if(pdfTask.phase==PdfConversionPhase.EXPORTING)LinearProgressIndicator(Modifier.fillMaxWidth())
                        else if(pdfTask.active())LinearProgressIndicator(progress={pdfTask.visited.toFloat()/pdfTask.request.range.size},modifier=Modifier.fillMaxWidth())
                    }
                }
            }
            if (ttsFromHere && (ttsPlaying || ttsPaused)) {
                MiniTtsBar(
                    playing = ttsPlaying, paused = ttsPaused,
                    info = ttsStats?.let { TtsEstimate.line(it) },
                    onPauseResume = { viewModel.pauseOrResumeTts() },
                    onStop = { viewModel.stopTts() },
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 28.dp),
                )
            }
            // 繁体为主的书：提示一次
            if (zhAsk) {
                Surface(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp), shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
                    Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("这本书是繁体，要转成简体吗？", modifier = Modifier.weight(1f))
                        TextButton(onClick = { viewModel.dismissZhAsk(false) }) { Text("不用了", color = MaterialTheme.colorScheme.inverseOnSurface) }
                        TextButton(onClick = { viewModel.dismissZhAsk(true) }) { Text("转换", color = MaterialTheme.colorScheme.inversePrimary) }
                    }
                }
            }
        }
    }

    if(showPdfConversion && p!=null && fmt=="pdf"){
        PdfConversionDialog(p,currentPhysical,pdfTask,viewModel.pdfModels,
            onStart=viewModel::startStructuredPdf,visionChoices=viewModel::pdfVisionChoices,visionPreferred=viewModel::pdfVisionPreferred,onVisionChoice=viewModel::choosePdfVision,onPause=viewModel::pauseStructuredPdf,onResume=viewModel::resumeStructuredPdf,
            onModels={showPdfConversion=false;onOpenPdfModels()},
            onDismiss={showPdfConversion=false})
    }
    if (showRest) {
        AlertDialog(
            onDismissRequest = { showRest = false; restRound++ },
            title = { Text("休息一下眼睛") },
            text = { Text("已经连续读了 ${look.eyeMinutes} 分钟。看看远处 20 秒，再接着读吧。") },
            confirmButton = { TextButton(onClick = { showRest = false; restRound++ }) { Text("好的") } },
        )
    }
    if (showAnnotationDialog) {
        AnnotationDialog(
            bookId = bookId,
            selectedText = selectedText,
            locatorJson = selectedLocator,
            onDismiss = { showAnnotationDialog = false },
            onSave = { ann -> viewModel.saveAnnotation(ann); showAnnotationDialog = false },
        )
    }
    if (showNoteDialog) {
        NoteDialog(
            bookId = bookId,
            selectedText = selectedText,
            selectedLocator = selectedLocator,
            onSave = { ann -> viewModel.saveAnnotation(ann); showNoteDialog = false },
            onDismiss = { showNoteDialog = false },
        )
    }
    if (assistantOpen) {
        AssistantSheet(
            assistant,
            onDismiss = { assistantOpen = false },
            onOpenAiSettings = { assistantOpen = false; assistant.close(); onOpenAiSettings() },
            onQuote = { pl, thought -> assistantOpen = false; assistant.close(); quoteThought = thought; quoteFor = pl },
        )
    }
    if (aiBookOpen) {
        AiBookSheet(
            aiBook,
            onDismiss = { aiBookOpen = false },
            onOpenAiSettings = { aiBookOpen = false; onOpenAiSettings() },
            onOpenKnowledge = { bookId -> aiBookOpen = false; onOpenKnowledge(bookId) },
        )
        // 点了出处：先关面板，阅读页会跳过去
        LaunchedEffect(Unit) { com.booknext.app.ai.AiCorpus.jumps.collect { aiBookOpen = false } }
    }
    thoughtFor?.let { pl ->
        ThoughtDialog(pl.text, pl.existing?.note ?: "", onDismiss = { thoughtFor = null }) { note ->
            val ex = pl.existing
            if (ex != null) viewModel.saveAnnotation(ex.copy(note = note))
            else viewModel.saveAnnotation(com.booknext.app.data.local.db.AnnotationEntity(
                id = java.util.UUID.randomUUID().toString(), bookId = bookId, locatorJson = pl.locatorJson,
                type = menuPrefs.lastKind.key, color = menuPrefs.lastColor.color, selectedText = pl.text, note = note,
            ))
            thoughtFor = null
        }
    }
    dictFor?.let { pl ->
        DictionaryPopupSheet(
            rawSelection = pl.text,
            bookId = bookId,
            bookTitle = book?.title ?: "",
            chapterIndex = -1,
            onSpeak = { text, chineseHint, accent -> viewModel.speakWordOnce(text, chineseHint, accent) },
            onDismiss = { dictFor = null },
        )
    }
    quoteFor?.let { pl ->
        val b = book
        QuoteCardSheet(
            data = QuoteData(
                text = pl.text, title = b?.title ?: "", author = b?.author ?: "", chapter = pl.chapter,
                color = BookAccent.accent(b?.coverColor, false), coverPath = b?.coverPath?.takeIf { !it.startsWith("http") },
                thought = quoteThought,
            ),
            onDismiss = { quoteFor = null; quoteThought = "" },
            onMade = { thought ->
                // 同时存一条划线（设置里可以关）；已经是划线的就不重复存
                if (menuPrefs.quoteSavesMark && pl.existing == null && pl.locatorJson.isNotBlank() && annotations.none { it.locatorJson == pl.locatorJson }) {
                    viewModel.saveAnnotation(com.booknext.app.data.local.db.AnnotationEntity(
                        id = java.util.UUID.randomUUID().toString(), bookId = bookId, locatorJson = pl.locatorJson,
                        type = menuPrefs.lastKind.key, color = menuPrefs.lastColor.color, selectedText = pl.text, note = thought,
                    ))
                }
            },
            onCollect = { thought ->
                val existing = pl.existing ?: annotations.firstOrNull {
                    it.locatorJson == pl.locatorJson && it.selectedText == pl.text
                }
                if (existing != null) {
                    viewModel.saveAnnotation(
                        existing.copy(
                            type = "quote",
                            color = com.booknext.app.ui.reader.HighlightStyles.PINK.color,
                            selectedText = pl.text,
                            note = thought,
                            source = "quote",
                        ),
                    )
                } else {
                    viewModel.saveAnnotation(
                        com.booknext.app.data.local.db.AnnotationEntity(
                            id = java.util.UUID.randomUUID().toString(),
                            bookId = bookId,
                            locatorJson = pl.locatorJson,
                            type = "quote",
                            color = com.booknext.app.ui.reader.HighlightStyles.PINK.color,
                            selectedText = pl.text,
                            note = thought,
                            source = "quote",
                        ),
                    )
                }
                quoteFor = null
                quoteThought = ""
            },
        )
    }
}

/** 写想法：保存为「划线 + 想法」，用上次的颜色 */
@Composable
private fun ThoughtDialog(text: String, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var note by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("写想法") },
        text = {
            Column {
                Text(text.take(160) + if (text.length > 160) "…" else "", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
                OutlinedTextField(value = note, onValueChange = { note = it }, modifier = Modifier.fillMaxWidth(), minLines = 3,
                    placeholder = { Text("此刻的想法…") })
            }
        },
        confirmButton = { TextButton(onClick = { onSave(note.trim()) }, enabled = note.isNotBlank()) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 扫描版 PDF：识别文字的面板（开始 / 暂停 / 继续，识别完可以转电子书） */
@Composable
private fun OcrDialog(ocr: PdfOcrUi, onConvert: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("识别文字") },
        text = {
            Column {
                Text("这是扫描版 PDF，页面是图片。在手机上把文字识别出来（不联网），识别完就能长按划词、搜索、朗读，也能转成电子书。",
                    style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                val pct = if (ocr.total > 0) ocr.done.toFloat() / ocr.total else 0f
                LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Text(
                    when {
                        ocr.complete -> "全部 ${ocr.total} 页已识别"
                        ocr.running -> "正在识别：${ocr.done} / ${ocr.total} 页（可以离开去读别的，识别会在后台接着进行）"
                        ocr.done > 0 -> "已识别 ${ocr.done} / ${ocr.total} 页，已暂停"
                        else -> "共 ${ocr.total} 页，还没开始。大约每页 1～3 秒"
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!ocr.error.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text("上次识别出错：${ocr.error}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            when {
                ocr.complete -> TextButton(onClick = onConvert) { Text("转成电子书") }
                ocr.running -> TextButton(onClick = ocr.pause) { Text("暂停") }
                else -> TextButton(onClick = ocr.start) { Text(if (ocr.done > 0) "继续识别" else "开始识别") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}
