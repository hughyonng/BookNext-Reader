package com.booknext.app.ui.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.data.local.db.AnnotationEntity
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.data.local.db.ReadingSessionEntity
import com.booknext.app.data.local.prefs.ReaderPrefs
import com.booknext.app.data.local.prefs.UiPrefs
import com.booknext.app.data.remote.TranslatorService
import com.booknext.app.data.repository.AnnotationRepository
import com.booknext.app.data.repository.BookRepository
import com.booknext.app.data.repository.ChapterRepository
import com.booknext.app.data.repository.AbnormalChapter
import com.booknext.app.data.repository.PreparedBook
import com.booknext.app.data.repository.ReadingSessionRepository
import com.booknext.app.ui.reader.options.ControlOptions
import com.booknext.app.ui.reader.options.OtherOptions
import com.booknext.app.ui.reader.options.VisualOptions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

sealed class ReaderState {
    data object Idle : ReaderState()
    data object Downloading : ReaderState()
    data class Ready(val file: File, val format: String) : ReaderState()
    data class Error(val msg: String) : ReaderState()
}

@HiltViewModel
class ReaderViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val annotationRepository: AnnotationRepository,
    private val sessionRepository: ReadingSessionRepository,
    private val chapterRepository: ChapterRepository,
    private val ttsController: TtsController,
    val autoScrollController: AutoScrollController,
    private val readerPrefs: ReaderPrefs,
    private val uiPrefs: UiPrefs,
    val translator: TranslatorService,
    private val lookStore: com.booknext.app.ui.reader.look.LookStore,
    private val aiWarmup: com.booknext.app.ai.AiWarmup,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
) : ViewModel() {

    // ── 阅读外观（设计文档 §六、§二） ─────────────────────
    val look: StateFlow<com.booknext.app.ui.reader.look.Look> = lookStore.look
    private val _bookLook = MutableStateFlow(com.booknext.app.ui.reader.look.BookLook())
    val bookLook: StateFlow<com.booknext.app.ui.reader.look.BookLook> = _bookLook
    /** 自动判断的竖排（这本书还没手动选过时用） */
    private val _autoVertical = MutableStateFlow(false)
    val autoVertical: StateFlow<Boolean> = _autoVertical

    fun updateLook(f: (com.booknext.app.ui.reader.look.Look) -> com.booknext.app.ui.reader.look.Look) = lookStore.update(block = f)
    fun toggleScene(s: String, on: Boolean) = lookStore.update { com.booknext.app.ui.reader.look.Scenes.toggle(it, s, on) }
    fun updateBook(f: (com.booknext.app.ui.reader.look.BookLook) -> com.booknext.app.ui.reader.look.BookLook) {
        val id = _book.value?.bookId ?: return
        val before = _bookLook.value
        _bookLook.value = lookStore.updateBook(id, f)
        if (before.zh != _bookLook.value.zh || before.zhPhrases != _bookLook.value.zhPhrases) refreshZh()
    }

    // ── PDF：原版 / 电子书（重排）两种形态（设计文档 §四） ──
    data class PdfInfo(
        val kind: com.booknext.app.pdf.reflow.PdfKind? = null,
        val reason: String? = null,
        /** original / reflow */
        val form: String = "original",
        val reflow: File? = null,
        val starts: List<Int> = emptyList(),
        val progress: Float? = null,
        val error: String? = null,
        /** 扫描版或文字层是乱码：要先在手机上识别文字（识别完才能划词、搜索、转电子书） */
        val needsOcr: Boolean = false,
    )
    private val _pdf = MutableStateFlow<PdfInfo?>(null)
    val pdf: StateFlow<PdfInfo?> = _pdf
    private var reflowJob: Job? = null
    /** 打开时要跳到的 PDF 原版页（从「笔记」页点进来） */
    @Volatile private var pendingJumpPage: Int? = null

    private fun startPdf(file: File) {
        val b = _book.value ?: return
        val bl = _bookLook.value
        viewModelScope.launch(Dispatchers.IO) {
            val kind = bl.pdfKind?.let { k -> runCatching { com.booknext.app.pdf.reflow.PdfKind.valueOf(k) }.getOrNull() }
                ?: com.booknext.app.pdf.PdfReflow.classify(file).kind.also { k ->
                    _bookLook.value = lookStore.updateBook(b.bookId) { it.copy(pdfKind = k.name) }
                }
            val form = _bookLook.value.pdfForm ?: if (kind == com.booknext.app.pdf.reflow.PdfKind.TEXT) "reflow" else "original"
            val cached = com.booknext.app.pdf.PdfReflow.cached(appContext, b.bookId)
            val needsOcr = needsOcr(kind)
            if (needsOcr) {
                val n = runCatching {
                    android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                        android.graphics.pdf.PdfRenderer(fd).use { it.pageCount }
                    }
                }.getOrDefault(0)
                com.booknext.app.pdf.ocr.PdfOcr.refresh(appContext, b.bookId, n)
            }
            val jp = pendingJumpPage
            pendingJumpPage = null
            if (jp != null && cached != null) {
                _bookLook.value = lookStore.updateBook(b.bookId) { it.copy(altPos = com.booknext.app.pdf.reflow.ReflowLayout.sectionForPage(cached.second, jp)) }
            }
            _pdf.value = PdfInfo(kind = kind, reason = reasonOf(kind), form = if (cached != null) form else "original",
                reflow = cached?.first, starts = cached?.second ?: emptyList(), needsOcr = needsOcr)
            if (form == "reflow" && kind.canReflow && cached == null) buildReflow(file, switchWhenDone = true)
            if (_pdf.value?.form == "reflow") refreshZh()
        }
    }

    private fun reasonOf(k: com.booknext.app.pdf.reflow.PdfKind): String? = when (k) {
        com.booknext.app.pdf.reflow.PdfKind.SCAN -> "这是扫描版 PDF（页面是图片）：先在手机上识别文字，识别完就能划词、搜索、转电子书"
        com.booknext.app.pdf.reflow.PdfKind.GARBLED -> "这本 PDF 的文字层是乱码：先在手机上重新识别文字，识别完就能划词、搜索、转电子书"
        else -> null
    }

    /** 扫描版、文字层是乱码的 PDF 要先识别文字 */
    private fun needsOcr(k: com.booknext.app.pdf.reflow.PdfKind?): Boolean =
        k == com.booknext.app.pdf.reflow.PdfKind.SCAN || k == com.booknext.app.pdf.reflow.PdfKind.GARBLED

    private fun ocrComplete(bookId: String): Boolean = com.booknext.app.pdf.ocr.PdfOcr.states.value[bookId]?.complete == true

    /** 扫描版：开始 / 继续识别文字（App 级后台进行，离开阅读页也接着识别） */
    fun startOcr() {
        val b = _book.value ?: return
        val file = (state.value as? ReaderState.Ready)?.file ?: return
        com.booknext.app.pdf.ocr.PdfOcr.start(appContext, b.bookId, file)
    }

    fun pauseOcr() {
        val b = _book.value ?: return
        com.booknext.app.pdf.ocr.PdfOcr.pause(b.bookId)
    }

    private fun buildReflow(file: File, switchWhenDone: Boolean) {
        val b = _book.value ?: return
        if (reflowJob?.isActive == true) return
        reflowJob = viewModelScope.launch(Dispatchers.IO) {
            _pdf.value = (_pdf.value ?: PdfInfo()).copy(progress = 0f, error = null)
            try {
                // 扫描版 / 乱码版：用文字识别的结果代替 PDF 自带的文字
                val ocr: ((Int) -> com.booknext.app.pdf.textlayer.PageText?)? =
                    if (_pdf.value?.needsOcr == true) { i -> com.booknext.app.pdf.ocr.PdfOcr.cached(appContext, b.bookId, i) } else null
                val (epub, starts) = com.booknext.app.pdf.PdfReflow.build(appContext, file, b.bookId, b.title, b.author, ocr = ocr) { p ->
                    _pdf.value = _pdf.value?.copy(progress = p)
                }
                val wantReflow = (_bookLook.value.pdfForm ?: "reflow") == "reflow"
                val cur = _pdf.value ?: PdfInfo()
                if (switchWhenDone && wantReflow) {
                    val page = _progress.value.toIntOrNull() ?: 0
                    _bookLook.value = lookStore.updateBook(b.bookId) { it.copy(altPos = com.booknext.app.pdf.reflow.ReflowLayout.sectionForPage(starts, page)) }
                    _pdf.value = cur.copy(form = "reflow", reflow = epub, starts = starts, progress = null)
                    _message.value = "已转换为电子书，可以点顶栏「原版」切回去"
                    refreshZh()
                } else {
                    _pdf.value = cur.copy(reflow = epub, starts = starts, progress = null)
                }
            } catch (e: Throwable) {
                android.util.Log.w("BookNext", "PDF 重排失败", e)
                _pdf.value = _pdf.value?.copy(progress = null, error = e.message, form = "original")
                _message.value = "转换电子书失败：${e.message ?: e.javaClass.simpleName}，先显示原版"
            }
        }
    }

    /** 顶栏「电子书 / 原版」：停在同一段附近（按页对齐） */
    fun togglePdfForm() {
        val info = _pdf.value ?: return
        val b = _book.value ?: return
        val file = (state.value as? ReaderState.Ready)?.file ?: return
        if (info.form == "reflow") {
            val page = info.starts.getOrNull(_bookLook.value.altPos.coerceAtLeast(0)) ?: (_progress.value.toIntOrNull() ?: 0)
            savePageProgress(page)
            _bookLook.value = lookStore.updateBook(b.bookId) { it.copy(pdfForm = "original") }
            _pdf.value = info.copy(form = "original")
        } else {
            if (info.kind?.canReflow == false && !(info.needsOcr && ocrComplete(b.bookId))) {
                _message.value = info.reason ?: "这本 PDF 不能转成电子书"
                return
            }
            _bookLook.value = lookStore.updateBook(b.bookId) { it.copy(pdfForm = "reflow") }
            if (info.reflow != null) {
                val page = _progress.value.toIntOrNull() ?: 0
                _bookLook.value = lookStore.updateBook(b.bookId) { it.copy(altPos = com.booknext.app.pdf.reflow.ReflowLayout.sectionForPage(info.starts, page)) }
                _pdf.value = info.copy(form = "reflow")
                refreshZh()
            } else buildReflow(file, switchWhenDone = true)
        }
    }

    /** 电子书形态里读到第 [idx] 个文件：记下来，并把原版页码同步过去（书架进度、切回原版都用它） */
    fun onReflowPosition(idx: Int) {
        val b = _book.value ?: return
        val info = _pdf.value ?: return
        if (_bookLook.value.altPos != idx) _bookLook.value = lookStore.updateBook(b.bookId) { it.copy(altPos = idx) }
        info.starts.getOrNull(idx)?.let { savePageProgress(it) }
    }

    // ── 繁简转换（设计文档 §九） ───────────────────────────
    private val _zhFile = MutableStateFlow<File?>(null)
    /** 转换后的 EPUB；null = 显示原文（或还在转换） */
    val zhFile: StateFlow<File?> = _zhFile
    private val _zhProgress = MutableStateFlow<Float?>(null)
    val zhProgress: StateFlow<Float?> = _zhProgress
    private val _zhAsk = MutableStateFlow(false)
    /** 繁体为主的书：提示一次要不要转简体 */
    val zhAsk: StateFlow<Boolean> = _zhAsk
    private var zhJob: Job? = null

    fun dismissZhAsk(convert: Boolean) {
        _zhAsk.value = false
        updateBook { it.copy(zhAsked = true, zh = if (convert) com.booknext.app.util.zh.ZhMode.TO_SIMP.key else it.zh) }
    }

    /** 当前要显示的 EPUB（原书或 PDF 重排结果），繁简转换以它为源 */
    private fun zhSource(): Pair<File, String>? {
        val s = state.value as? ReaderState.Ready ?: return null
        val p = _pdf.value
        return when {
            s.format.equals("pdf", true) && p?.form == "reflow" && p.reflow != null -> p.reflow to "r${com.booknext.app.pdf.PdfReflow.VERSION}"
            s.format.equals("epub", true) -> s.file to "o"
            else -> null
        }
    }

    fun refreshZh() {
        val b = _book.value ?: return
        val mode = com.booknext.app.util.zh.ZhMode.of(_bookLook.value.zh)
        zhJob?.cancel()
        val src = zhSource()
        if (mode == com.booknext.app.util.zh.ZhMode.NONE || src == null) { _zhFile.value = null; _zhProgress.value = null; return }
        val phr = if (_bookLook.value.zhPhrases) "p" else "n"
        val out = File(appContext.filesDir, "zh/${b.bookId}_${src.second}_${mode.key}${phr}_d${com.booknext.app.util.zh.Zh.DICT_VERSION}.epub")
        if (out.exists() && out.length() > 0) { _zhFile.value = out; _zhProgress.value = null; return }
        _zhFile.value = null
        zhJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                _zhProgress.value = 0f
                val conv = zhLoader(appContext).converter(mode, _bookLook.value.zhPhrases) ?: return@launch
                com.booknext.app.util.zh.Zh.convertEpub(src.first, out, conv) { _zhProgress.value = it }
                _zhFile.value = out
            } catch (e: Exception) {
                out.delete()
                _message.value = "繁简转换失败：${e.message}"
            } finally {
                _zhProgress.value = null
            }
        }
    }

    fun searchVariants(q: String): List<String> = try { zhLoader(appContext).variants(q) } catch (_: Exception) { listOf(q) }

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    fun consumeMessage() { _message.value = null }

    private var lastPercent = -1f
    fun savePercent(p: Float) {
        val id = _book.value?.bookId ?: return
        if (kotlin.math.abs(p - lastPercent) < 0.005f) return
        lastPercent = p
        viewModelScope.launch(Dispatchers.IO) { bookRepository.updatePercent(id, p.coerceIn(0f, 1f)) }
    }

    /** 竖排、繁体自动判断（只读 EPUB 里的 OPF / CSS / 前几章文字） */
    private fun probeEpub(file: File) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                java.util.zip.ZipFile(file).use { z ->
                    val names = z.entries().toList().map { it.name }
                    fun read(n: String, max: Int = 200_000): String = z.getInputStream(z.getEntry(n)).use { ins ->
                        val buf = ByteArray(max); var off = 0
                        while (off < max) { val r = ins.read(buf, off, max - off); if (r <= 0) break; off += r }
                        String(buf, 0, off, Charsets.UTF_8)
                    }
                    val opf = names.firstOrNull { it.endsWith(".opf", true) }?.let { read(it) } ?: ""
                    val rtl = Regex("page-progression-direction\\s*=\\s*[\"']rtl", RegexOption.IGNORE_CASE).containsMatchIn(opf)
                    val vcss = names.filter { it.endsWith(".css", true) }.take(10).any { n ->
                        read(n).contains(Regex("writing-mode\\s*:\\s*vertical-rl|-epub-writing-mode\\s*:\\s*vertical-rl", RegexOption.IGNORE_CASE))
                    }
                    val lang = Regex("<dc:language[^>]*>([^<]+)<", RegexOption.IGNORE_CASE).find(opf)?.groupValues?.get(1)?.trim()?.lowercase() ?: ""
                    val cjkVert = lang in setOf("zh-hant", "zh-tw", "zh-hk", "ja", "ja-jp") && vcss
                    _autoVertical.value = rtl || vcss || cjkVert
                    if (!_bookLook.value.zhAsked && _bookLook.value.zh == "none") {
                        val sample = names.filter { it.endsWith(".xhtml", true) || it.endsWith(".html", true) || it.endsWith(".htm", true) }
                            .filterNot { it.contains("nav", true) || it.contains("toc", true) }.take(4)
                            .joinToString(" ") { read(it, 40_000).replace(Regex("<[^>]+>"), " ") }.take(6000)
                        if (zhLoader(appContext).traditionalRatio(sample) > 0.2f) _zhAsk.value = true
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("BookNext", "EPUB 探测失败: ${e.message}")
            }
        }
    }

    companion object {
        @Volatile private var loader: com.booknext.app.util.zh.Zh.Loader? = null
        fun zhLoader(ctx: android.content.Context): com.booknext.app.util.zh.Zh.Loader =
            loader ?: synchronized(this) {
                loader ?: com.booknext.app.util.zh.Zh.Loader { name -> ctx.assets.open("opencc/$name") }.also { loader = it }
            }
    }

    private val _state = MutableStateFlow<ReaderState>(ReaderState.Idle)
    val state: StateFlow<ReaderState> = _state

    private val _book = MutableStateFlow<BookEntity?>(null)
    val book: StateFlow<BookEntity?> = _book

    private val _progress = MutableStateFlow("")
    val progress: StateFlow<String> = _progress

    private val _bookmarks = MutableStateFlow<List<Int>>(emptyList())
    val bookmarks: StateFlow<List<Int>> = _bookmarks

    private val _annotations = MutableStateFlow<List<AnnotationEntity>>(emptyList())
    val annotations: StateFlow<List<AnnotationEntity>> = _annotations

    private val _sessions = MutableStateFlow<List<ReadingSessionEntity>>(emptyList())
    val sessions: StateFlow<List<ReadingSessionEntity>> = _sessions

    /** 2026-12-05 第三轮复核修复新增：这本书检测到的异常章节（疑似章节合并/切分异常，见
     * [ChapterRepository.findAbnormalChapters]）——每次打开书（AiCorpus 发布新章节列表后）都会重新
     * 检测一次，不管是新导入的书还是很久以前导入的旧书，所以旧书也能在下次打开时看到。 */
    private val _abnormalChapters = MutableStateFlow<List<AbnormalChapter>>(emptyList())
    val abnormalChapters: StateFlow<List<AbnormalChapter>> = _abnormalChapters
    /** 非空时界面应该弹一次非阻塞提示；用户确认后调 [dismissAbnormalChapterAlert] 置空，这本书这次
     * 不再重复弹（持久化在 SharedPreferences，见该函数）。 */
    private val _abnormalChapterAlert = MutableStateFlow<List<AbnormalChapter>?>(null)
    val abnormalChapterAlert: StateFlow<List<AbnormalChapter>?> = _abnormalChapterAlert

    private var annotationsJob: Job? = null
    private var sessionsJob: Job? = null
    private var sessionStartMs: Long = 0L
    private var sessionStartProgress: Float = 0f
    private var sessionStartChars: Long = 0L
    private var loadedBook: PreparedBook? = null

    // ── 偏好 StateFlows ───────────────────────────────
    val darkMode: StateFlow<Boolean> = uiPrefs.darkMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val fontSize: StateFlow<Int> = readerPrefs.fontSize.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 17)
    val fontFamily: StateFlow<String> = readerPrefs.fontFamily.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "serif")
    val lineSpacing: StateFlow<Float> = readerPrefs.lineSpacing.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 1.8f)
    val screenOrientation: StateFlow<String> = readerPrefs.screenOrientation.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "auto")
    val brightness: StateFlow<Float> = readerPrefs.brightness.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), -1f)
    val textColor: StateFlow<String> = readerPrefs.textColor.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")
    val bgColor: StateFlow<String> = readerPrefs.bgColor.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")
    val fontBold: StateFlow<Boolean> = readerPrefs.fontBold.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val fontItalic: StateFlow<Boolean> = readerPrefs.fontItalic.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val fontUnderline: StateFlow<Boolean> = readerPrefs.fontUnderline.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val fontShadow: StateFlow<Boolean> = readerPrefs.fontShadow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val textJustify: StateFlow<Boolean> = readerPrefs.textJustify.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val chineseLayout: StateFlow<Boolean> = readerPrefs.chineseLayout.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val verticalMode: StateFlow<Boolean> = readerPrefs.verticalMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val simplifiedTrad: StateFlow<String> = readerPrefs.simplifiedTrad.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "none")
    val paraSpacing: StateFlow<Float> = readerPrefs.paraSpacing.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0.7f)
    val charSpacing: StateFlow<Float> = readerPrefs.charSpacing.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0f)
    val fontScale: StateFlow<Float> = readerPrefs.fontScale.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 1.0f)
    val paddingH: StateFlow<Int> = readerPrefs.paddingH.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 20)
    val paddingTop: StateFlow<Int> = readerPrefs.paddingTop.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 16)
    val paddingBottom: StateFlow<Int> = readerPrefs.paddingBottom.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 16)
    val pageAnimation: StateFlow<String> = readerPrefs.pageAnimation.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "none")
    val customFontPath: StateFlow<String> = readerPrefs.customFontPath.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")
    val tapLeftAction: StateFlow<String> = readerPrefs.tapLeftAction.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "prev_page")
    val tapRightAction: StateFlow<String> = readerPrefs.tapRightAction.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "next_page")
    val tapCenterAction: StateFlow<String> = readerPrefs.tapCenterAction.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "toggle_ui")
    val tapZone: StateFlow<String> = readerPrefs.tapZone.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "three_zone")
    val nineZoneConfig: StateFlow<String> = readerPrefs.nineZoneConfig.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")
    val longPressAction: StateFlow<String> = readerPrefs.longPressAction.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "select_text")
    val volumeUpAction: StateFlow<String> = readerPrefs.volumeUpAction.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "prev_page")
    val volumeDownAction: StateFlow<String> = readerPrefs.volumeDownAction.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "next_page")
    val swipeLeftAction: StateFlow<String> = readerPrefs.swipeLeftAction.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "none")
    val swipeRightAction: StateFlow<String> = readerPrefs.swipeRightAction.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "none")
    val swipeUpAction: StateFlow<String> = readerPrefs.swipeUpAction.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "none")
    val swipeDownAction: StateFlow<String> = readerPrefs.swipeDownAction.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "none")
    val keepScreenOn: StateFlow<Boolean> = readerPrefs.keepScreenOn.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val edgeSwipeFontSize: StateFlow<Boolean> = readerPrefs.edgeSwipeFontSize.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val smartIndent: StateFlow<Boolean> = readerPrefs.smartIndent.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val removeExtraBlank: StateFlow<Boolean> = readerPrefs.removeExtraBlank.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val blueLight: StateFlow<Boolean> = uiPrefs.blueLight.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val blueLightAmount: StateFlow<Float> = uiPrefs.blueLightAmount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0.3f)
    val showStatusBar: StateFlow<Boolean> = readerPrefs.showStatusBar.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val showNavBar: StateFlow<Boolean> = readerPrefs.showNavBar.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val showProgressBar: StateFlow<Boolean> = readerPrefs.showProgressBar.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val keepLastLine: StateFlow<Boolean> = readerPrefs.keepLastLine.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val readingReminder: StateFlow<Boolean> = readerPrefs.readingReminder.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val readingReminderMins: StateFlow<Int> = readerPrefs.readingReminderMins.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 30)
    val ttsSplitMode: StateFlow<String> = readerPrefs.ttsSplitMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "sentence")
    val allowTiltFlip: StateFlow<Boolean> = readerPrefs.allowTiltFlip.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val allowPinchFont: StateFlow<Boolean> = readerPrefs.allowPinchFont.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val allowSwipeFlip: StateFlow<Boolean> = readerPrefs.allowSwipeFlip.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val epubUseBookFont: StateFlow<Boolean> = readerPrefs.epubUseBookFont.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val epubDisableCss: StateFlow<Boolean> = readerPrefs.epubDisableCss.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val epubShowAnnotations: StateFlow<Boolean> = readerPrefs.epubShowAnnotations.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val translateEngine: StateFlow<String> = readerPrefs.translateEngine.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "google")
    val translateTargetLang: StateFlow<String> = readerPrefs.translateTargetLang.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "zh-CN")
    val nameReplacements: StateFlow<String> = readerPrefs.nameReplacements.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    // ── 合并选项 ──────────────────────────────────────
    val visualOptions: StateFlow<VisualOptions> = combine(
        listOf<Flow<*>>(fontSize, lineSpacing, fontFamily, customFontPath)
    ) { arr ->
        VisualOptions(fontSize = arr[0] as Int, lineSpacing = arr[1] as Float, fontFamily = arr[2] as String, customFontPath = arr[3] as String)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), VisualOptions())
    val controlOptions: StateFlow<ControlOptions> = combine(
        listOf<Flow<*>>(tapLeftAction, tapRightAction, tapCenterAction, longPressAction, volumeUpAction, volumeDownAction, tapZone, nineZoneConfig, swipeLeftAction, swipeRightAction, swipeUpAction, swipeDownAction)
    ) { arr ->
        ControlOptions(tapLeftAction = arr[0] as String, tapRightAction = arr[1] as String, tapCenterAction = arr[2] as String, longPressAction = arr[3] as String, volumeUpAction = arr[4] as String, volumeDownAction = arr[5] as String, tapZone = arr[6] as String, nineZoneConfig = arr[7] as String, swipeLeftAction = arr[8] as String, swipeRightAction = arr[9] as String, swipeUpAction = arr[10] as String, swipeDownAction = arr[11] as String)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ControlOptions())
    val otherOptions: StateFlow<OtherOptions> = combine(
        listOf<Flow<*>>(showStatusBar, showNavBar, showProgressBar, keepScreenOn, edgeSwipeFontSize, keepLastLine, smartIndent, removeExtraBlank, blueLight, blueLightAmount, readingReminder, readingReminderMins, ttsSplitMode, allowTiltFlip, allowPinchFont, allowSwipeFlip, epubUseBookFont, epubDisableCss, epubShowAnnotations)
    ) { arr ->
        OtherOptions(showStatusBar = arr[0] as Boolean, showNavBar = arr[1] as Boolean, showProgressBar = arr[2] as Boolean, keepScreenOn = arr[3] as Boolean, edgeSwipeFontSize = arr[4] as Boolean, keepLastLine = arr[5] as Boolean, smartIndent = arr[6] as Boolean, removeExtraBlank = arr[7] as Boolean, blueLight = arr[8] as Boolean, blueLightAmount = arr[9] as Float, readingReminder = arr[10] as Boolean, readingReminderMins = arr[11] as Int, ttsSplitMode = arr[12] as String, allowTiltFlip = arr[13] as Boolean, allowPinchFont = arr[14] as Boolean, allowSwipeFlip = arr[15] as Boolean, epubUseBookFont = arr[16] as Boolean, epubDisableCss = arr[17] as Boolean, epubShowAnnotations = arr[18] as Boolean)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), OtherOptions())

    // ── TTS 委托 ──────────────────────────────────────
    val ttsPlaying: StateFlow<Boolean> get() = ttsController.playing
    val ttsLoading: StateFlow<Boolean> get() = ttsController.loading
    val ttsRate: StateFlow<Float> get() = ttsController.rate
    val ttsPitch: StateFlow<Float> get() = ttsController.pitch
    val ttsVolume: StateFlow<Float> get() = ttsController.volume
    val ttsNeuralState get() = ttsController.neuralState
    val ttsUseNeural get() = ttsController.useNeural
    val ttsSelectedModel get() = ttsController.selectedNeuralModel
    val ttsSpeakers get() = ttsController.neuralSpeakers
    val ttsSentencePauseMs get() = ttsController.sentencePauseMs
    val ttsQwenPrepared get() = ttsController.qwenPrepared
    fun setTtsState(s: TtsState) = ttsController.applyTtsState(s)
    fun setTtsUseNeural(on: Boolean) = ttsController.setUseNeural(on)
    fun previewTtsVoice(model: com.booknext.app.voice.OfflineTtsModel, speakerId: Int) =
        ttsController.previewTtsVoice(model, speakerId)
    fun downloadTtsVoice() = ttsController.downloadNeuralVoice()
    fun deleteTtsVoice() = ttsController.deleteNeuralVoice()
    fun openTtsSettings() = ttsController.openTtsSettings()
    suspend fun warmListeningPanel(proactive: Boolean = false, weightsOnly: Boolean = false) = ttsController.warmListeningPanel(proactive, weightsOnly)
    fun startTts(text: String) = ttsController.start(text, _book.value?.bookId)
    fun stopTts() = ttsController.stop()
    val ttsPaused: StateFlow<Boolean> get() = ttsController.paused
    val ttsFromHere: StateFlow<Boolean> get() = ttsController.fromHere
    /** 长按菜单「从这里朗读」 */
    fun startTtsFromHere(text: String) = ttsController.startFromHere(text, _book.value?.bookId)
    /** 查词弹层里的"朗读"：只读一个词/几个字，和听书互不干扰 */
    fun speakWordOnce(text: String, chineseHint: Boolean) = ttsController.speakOnce(text, chineseHint)
    /** 听书：正在读的句子、自然读完的信号、进度与预计时间、高亮 / 跟随开关 */
    val ttsCurrent: StateFlow<TtsCurrent?> get() = ttsController.current
    val ttsFinished: StateFlow<TtsFinished?> get() = ttsController.finished
    val ttsStats: StateFlow<TtsStats?> get() = ttsController.stats
    val ttsHighlight: StateFlow<Boolean> get() = ttsController.highlight
    val ttsFollow: StateFlow<Boolean> get() = ttsController.follow
    fun setTtsHighlight(on: Boolean) = ttsController.setHighlight(on)
    fun setTtsFollow(on: Boolean) = ttsController.setFollow(on)
    fun prepareTtsOpening(text: String, tag: String) = ttsController.prepareVisibleOpening(text, tag, _book.value?.bookId)
    fun cancelTtsOpening() = ttsController.cancelSpeculativeOpening()
    fun startTtsSession(text: String, fromHere: Boolean, scope: TtsScope?, tag: String, next: (suspend () -> TtsNextChapter?)?) =
        ttsController.startSession(text, fromHere, scope, tag, _book.value?.bookId, next)
    fun pauseOrResumeTts() { if (ttsController.paused.value) ttsController.resume() else ttsController.pause() }
    fun setActivity(activity: android.app.Activity) = ttsController.setActivity(activity)

    val coverUrl: String?
        get() {
            val b = _book.value ?: return null
            return if (b.coverPath?.startsWith("http") == true) b.coverPath else null
        }

    init {
        ttsController.initPrefs()
    }

    fun loadBook(bookId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _state.value = ReaderState.Downloading
            try {
                val prepared = bookRepository.loadBook(bookId)
                loadedBook = prepared
                _book.value = prepared.book
                // A7 第①项：按当前页面已选的 AI 引擎预热本机模型 / 混元翻译，不等用户真正提问才加载
                aiWarmup.warmUpForReading()
                // 从「笔记」页点 PDF 笔记打开：先跳到那一页（电子书形态在 startPdf 里换成对应的一节）
                val jump = if (prepared.format.equals("pdf", true)) ReaderJump.take(bookId) else null
                _progress.value = jump?.toString() ?: prepared.book.progress
                if (jump != null) {
                    pendingJumpPage = jump
                    bookRepository.updateProgressNumeric(bookId, jump.toString(), System.currentTimeMillis())
                }
                _bookmarks.value = uiPrefs.observeBookmarks(bookId).first()
                _bookLook.value = lookStore.book(bookId)
                sessionStartMs = System.currentTimeMillis()
                sessionStartProgress = prepared.book.readingPercent
                _state.value = ReaderState.Ready(prepared.file, prepared.format)
                when (prepared.format.lowercase()) {
                    "pdf" -> startPdf(prepared.file)
                    "epub" -> { probeEpub(prepared.file); refreshZh() }
                }
                // 预先在后台加载繁简词库，搜索时同时匹配简繁写法不用等
                launch { runCatching { zhLoader(appContext).variants("书") } }
                // B1 新增：EPUB/TXT 阅读页在后台把 AiCorpus 发布出来的内存章节落进持久化章节表
                // （供 B4~B9 跨次启动查询）。EPUB 会先发一次空标题版本、目录读完后再补一次标题，
                // 两次都会收到，按 bookId+chapterIndex upsert，不会重复堆积，以最后一次为准。
                // 离开阅读页 viewModelScope 取消，这个收集自动停止，不用手动管理。
                launch {
                    com.booknext.app.ai.AiCorpus.state.collect { snap ->
                        if (snap != null && snap.bookKey == bookId) {
                            chapterRepository.saveFrom(bookId, snap.chapters)
                            checkAbnormalChapters(bookId)
                        }
                    }
                }
            } catch (e: Exception) {
                _state.value = ReaderState.Error(e.message ?: "加载失败")
            }
        }
    }

    /** 2026-12-05 第三轮复核修复新增：检测这本书是否有异常章节（疑似章节合并/切分异常），每次打开书
     * 都会重新查一次——不只是新导入的书，很久以前导入的旧书下次打开也能补上这次检测（不需要重新导入）。
     * 检测结果始终存一份到 [_abnormalChapters] 给诊断信息用；只有这本书还没对这批异常章节弹过提示时
     * （按 SharedPreferences 里记的"已提示过的章节指纹"判断）才触发 [_abnormalChapterAlert]，
     * 避免每次打开书都重复弹同一个提示。 */
    private fun checkAbnormalChapters(bookId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val entities = chapterRepository.chaptersFor(bookId)
            val abnormal = ChapterRepository.findAbnormalChapters(entities)
            _abnormalChapters.value = abnormal
            if (abnormal.isEmpty()) return@launch
            val prefs = appContext.getSharedPreferences("abnormal_chapter_prefs", android.content.Context.MODE_PRIVATE)
            val fingerprint = abnormal.joinToString(",") { it.chapterIndex.toString() }
            if (prefs.getString("warned_$bookId", null) != fingerprint) _abnormalChapterAlert.value = abnormal
        }
    }

    /** 用户在一次性提示里点了"知道了"——这本书这一批异常章节不再重复弹；如果以后重新导入、章节
     * 发生变化（指纹不同），还是会再提示一次。 */
    fun dismissAbnormalChapterAlert() {
        val bid = _book.value?.bookId ?: return
        val abnormal = _abnormalChapterAlert.value ?: return
        val prefs = appContext.getSharedPreferences("abnormal_chapter_prefs", android.content.Context.MODE_PRIVATE)
        prefs.edit().putString("warned_$bid", abnormal.joinToString(",") { it.chapterIndex.toString() }).apply()
        _abnormalChapterAlert.value = null
    }

    fun toggleBookmark(page: Int) {
        val bookId = _book.value?.bookId ?: return
        val current = _bookmarks.value
        viewModelScope.launch {
            if (page in current) {
                _bookmarks.value = current - page
                uiPrefs.saveBookmarks(bookId, current - page)
            } else {
                _bookmarks.value = (current + page).distinct()
                uiPrefs.saveBookmarks(bookId, (current + page).distinct())
            }
        }
    }

    fun saveProgress(locatorJson: String) {
        val bookId = _book.value?.bookId ?: return
        _progress.value = locatorJson
        viewModelScope.launch(Dispatchers.IO) {
            bookRepository.updateProgress(bookId, locatorJson, 0f, System.currentTimeMillis())
        }
    }

    fun savePageProgress(page: Int) {
        val bookId = _book.value?.bookId ?: return
        _progress.value = page.toString()
        viewModelScope.launch(Dispatchers.IO) {
            bookRepository.updateProgressNumeric(bookId, page.toString(), System.currentTimeMillis())
        }
    }

    fun toggleFavorite() {
        val bookId = _book.value?.bookId ?: return
        viewModelScope.launch { bookRepository.toggleFavorite(bookId) }
    }

    // ── 标注 ───────────────────────────────────────────
    fun loadAnnotations(bookId: String) {
        annotationsJob?.cancel()
        annotationsJob = viewModelScope.launch(Dispatchers.IO) {
            annotationRepository.observeByBook(bookId).collect { _annotations.value = it }
        }
    }
    fun saveAnnotation(annotation: AnnotationEntity) {
        viewModelScope.launch(Dispatchers.IO) { annotationRepository.upsert(annotation) }
    }
    fun deleteAnnotation(id: String) {
        viewModelScope.launch(Dispatchers.IO) { annotationRepository.deleteById(id) }
    }

    // ── 阅读会话 ───────────────────────────────────────
    fun loadSessions(bookId: String) {
        sessionsJob?.cancel()
        sessionsJob = viewModelScope.launch(Dispatchers.IO) {
            sessionRepository.observeSessions(bookId).collect { _sessions.value = it }
        }
    }

    // ── 偏好写入 ───────────────────────────────────────
    fun setDarkMode(enabled: Boolean) { viewModelScope.launch { uiPrefs.saveDarkMode(enabled) } }
    fun setFontSize(size: Int) { viewModelScope.launch { readerPrefs.saveFontSize(size) } }
    fun setScreenOrientation(orientation: String) { viewModelScope.launch { readerPrefs.saveScreenOrientation(orientation) } }
    fun setBrightness(value: Float) { viewModelScope.launch { readerPrefs.saveBrightness(value) } }
    fun setBgColor(hex: String) { viewModelScope.launch { readerPrefs.saveBgColor(hex) } }
    fun setNameReplacements(json: String) { viewModelScope.launch { readerPrefs.saveNameReplacements(json) } }
    fun setTranslateEngine(engine: String) { viewModelScope.launch { readerPrefs.saveTranslateEngine(engine) } }
    fun setTranslateTargetLang(lang: String) { viewModelScope.launch { readerPrefs.saveTranslateTargetLang(lang) } }
    fun getPageTextForCopy(): String = ""
    fun saveVisualOptions(opt: VisualOptions) {
        viewModelScope.launch {
            readerPrefs.saveVisualOptions(fontSize = opt.fontSize, lineSpacing = opt.lineSpacing, fontFamily = opt.fontFamily)
            readerPrefs.saveCustomFontPath(opt.customFontPath)
        }
    }
    fun saveControlOptions(opt: ControlOptions) {
        viewModelScope.launch { readerPrefs.saveControlOptions(tapLeftAction = opt.tapLeftAction, tapRightAction = opt.tapRightAction, tapCenterAction = opt.tapCenterAction, longPressAction = opt.longPressAction, volumeUpAction = opt.volumeUpAction, volumeDownAction = opt.volumeDownAction, tapZone = opt.tapZone, nineZoneConfig = opt.nineZoneConfig, swipeLeftAction = opt.swipeLeftAction, swipeRightAction = opt.swipeRightAction, swipeUpAction = opt.swipeUpAction, swipeDownAction = opt.swipeDownAction) }
    }
    fun saveOtherOptions(opt: OtherOptions) {
        viewModelScope.launch { readerPrefs.saveOtherOptions(showStatusBar = opt.showStatusBar, showNavBar = opt.showNavBar, showProgressBar = opt.showProgressBar, keepScreenOn = opt.keepScreenOn, edgeSwipeFontSize = opt.edgeSwipeFontSize, keepLastLine = opt.keepLastLine, smartIndent = opt.smartIndent, removeExtraBlank = opt.removeExtraBlank, blueLight = opt.blueLight, blueLightAmount = opt.blueLightAmount, readingReminder = opt.readingReminder, readingReminderMins = opt.readingReminderMins, ttsSplitMode = opt.ttsSplitMode, allowTiltFlip = opt.allowTiltFlip, allowPinchFont = opt.allowPinchFont, allowSwipeFlip = opt.allowSwipeFlip, epubUseBookFont = opt.epubUseBookFont, epubDisableCss = opt.epubDisableCss, epubShowAnnotations = opt.epubShowAnnotations) }
    }
    fun setCoverFromScreenshot(bookId: String, filePath: String) {
        viewModelScope.launch(Dispatchers.IO) {
            bookRepository.updateCoverPath(bookId, filePath)
        }
    }

    fun clearError() { _state.value = ReaderState.Idle }

    override fun onCleared() {
        ttsController.release()
        super.onCleared()
        // 进度变了：刷新桌面小部件
        com.booknext.app.widget.BookGlanceWidget.refresh(appContext)
        val bookId = _book.value?.bookId ?: return
        val elapsed = (System.currentTimeMillis() - sessionStartMs) / 1000
        val endProgress = _book.value?.readingPercent ?: 0f
        if (elapsed > 5 && loadedBook != null) {
            kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                bookRepository.addReadingTime(bookId, elapsed)
                val session = ReadingSessionEntity(
                    id = java.util.UUID.randomUUID().toString(),
                    bookId = bookId,
                    startTime = sessionStartMs,
                    durationSeconds = elapsed,
                    progressPercent = endProgress,
                )
                sessionRepository.insert(session)
            }
        }
    }
}
