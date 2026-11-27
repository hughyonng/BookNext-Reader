package com.booknext.app.ui.reader.pdf

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.booknext.app.ReaderKeys
import com.booknext.app.ai.AiCorpus
import com.booknext.app.ai.BookChapter
import com.booknext.app.data.local.db.AnnotationEntity
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.data.local.db.ReadingSessionEntity
import com.booknext.app.pdf.textlayer.NRect
import com.booknext.app.pdf.textlayer.PdfAnchor
import com.booknext.app.pdf.textlayer.PdfReadAloud
import com.booknext.app.pdf.textlayer.PdfTextSource
import com.booknext.app.pdf.textlayer.TextLayerOps
import com.booknext.app.ui.reader.Excerpts
import com.booknext.app.ui.reader.HighlightStyles
import com.booknext.app.ui.reader.LocalReaderBridge
import com.booknext.app.ui.reader.MarkKind
import com.booknext.app.ui.reader.MenuAction
import com.booknext.app.ui.reader.ReaderToolbarOverlay
import com.booknext.app.ui.reader.ReaderToolbarState
import com.booknext.app.ui.reader.SelectionMenu
import com.booknext.app.ui.reader.SelectionMenuPrefs
import com.booknext.app.ui.reader.SelectionPayload
import com.booknext.app.ui.reader.TocEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

private val pdfRenderMutex = Mutex()

/** 关闭 PDF 用的后台协程：要等正在渲染的那一页画完（拿到锁）再关，否则会闪退「Current page not closed」 */
private val pdfCloseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** 夜间柔和反色：反色后亮度降到 85% */
private val softInvert = ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
    -0.85f, 0f, 0f, 0f, 216.75f,
    0f, -0.85f, 0f, 0f, 216.75f,
    0f, 0f, -0.85f, 0f, 216.75f,
    0f, 0f, 0f, 1f, 0f,
)))

/** 「问这本书」用的全文最多取多少页（太厚的书只取前面这些，避免打开时卡很久） */
private const val CORPUS_MAX_PAGES = 1500

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PdfReaderScreen(
    file: File,
    title: String,
    initialPage: Int = 0,
    onBack: () -> Unit = {},
    onProgressChange: (Int) -> Unit = {},
    onDarkModeChange: (Boolean) -> Unit = {},
    onFontSizeChange: (Int) -> Unit = {},
    onOrientationChange: (String) -> Unit = {},
    onBrightnessChange: (Float) -> Unit = {},
    onToggleUI: () -> Unit = {},
    book: BookEntity? = null,
    sessions: List<ReadingSessionEntity> = emptyList(),
    coverUrl: String? = null,
    onToggleFavorite: () -> Unit = {},
    currentVisualOptions: com.booknext.app.ui.reader.options.VisualOptions = com.booknext.app.ui.reader.options.VisualOptions(),
    currentControlOptions: com.booknext.app.ui.reader.options.ControlOptions = com.booknext.app.ui.reader.options.ControlOptions(),
    currentOtherOptions: com.booknext.app.ui.reader.options.OtherOptions = com.booknext.app.ui.reader.options.OtherOptions(),
    onSaveVisualOptions: (com.booknext.app.ui.reader.options.VisualOptions) -> Unit = {},
    onSaveControlOptions: (com.booknext.app.ui.reader.options.ControlOptions) -> Unit = {},
    onSaveOtherOptions: (com.booknext.app.ui.reader.options.OtherOptions) -> Unit = {},
    bookmarks: List<Int> = emptyList(),
    onAddBookmark: (Int) -> Unit = {},
    onPrevChapter: () -> Unit = {},
    onNextChapter: () -> Unit = {},
    onPageTextCopy: () -> Unit = {},
    onBookmarkManage: () -> Unit = {},
    onTtsRequest: (String) -> Unit = {},
    onTtsStop: () -> Unit = {},
    isTtsPlaying: Boolean = false,
) {
    val bridge = LocalReaderBridge.current
    val ctx = LocalContext.current
    val bl = bridge?.bookLook
    val paged = bl?.pdfPaged ?: false
    val fitHeight = (bl?.pdfFit ?: "width") == "height"
    val invert = bl?.pdfInvert ?: (bridge?.look?.isNight(bridge.systemDark) ?: false)
    val night = bridge?.look?.isNight(bridge.systemDark) ?: false
    val accent = bridge?.accent ?: MaterialTheme.colorScheme.primary
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val spread = paged && landscape

    val renderer = remember(file) {
        try { PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) } catch (_: Exception) { null }
    }
    if (renderer == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("PDF 打不开：文件可能损坏或有密码", color = MaterialTheme.colorScheme.error)
        }
        return
    }
    val total = remember(renderer) { try { renderer.pageCount } catch (_: Exception) { 0 } }
    val aspect = remember(renderer) {
        runCatching { kotlinx.coroutines.runBlocking { pdfRenderMutex.withLock { renderer.openPage(0).use { it.width.toFloat() / it.height } } } }.getOrDefault(0.707f)
    }
    val cache = remember(renderer) { object : LruCache<Int, Bitmap>(48 * 1024 * 1024) { override fun sizeOf(key: Int, value: Bitmap) = value.byteCount } }

    // ── 文字层（PDF 自带文字，或扫描版的识别结果） ─────────────
    val bookKey = bridge?.bookId?.takeIf { it.isNotBlank() } ?: file.absolutePath
    val ocr = bridge?.pdfOcr
    val useOcr = ocr?.needed == true
    val ocrDone = ocr?.done ?: 0
    val src = remember(file) { PdfTextSource(ctx.applicationContext, file, bookKey) }
    var toc by remember { mutableStateOf<List<TocEntry>>(emptyList()) }
    var hasText by remember { mutableStateOf<Boolean?>(null) }
    // 多识别了几页就刷新一次（每 5 页），识别过的页马上能搜索、划词
    val ocrTick = if (useOcr) ocrDone / 5 + (if (ocr?.complete == true) 100000 else 0) else -1
    LaunchedEffect(src, useOcr, ocrTick) {
        withContext(Dispatchers.IO) {
            src.useOcr = useOcr
            if (useOcr) src.invalidate()
        }
        if (toc.isEmpty()) {
            val items = withContext(Dispatchers.IO) { src.outline() }
            toc = items.map { TocEntry(("\u3000".repeat(it.level)) + it.title, it.page) }
        }
        hasText = if (useOcr) ocrDone > 0 else withContext(Dispatchers.IO) { src.hasText() }
    }
    DisposableEffect(renderer) {
        onDispose {
            pdfCloseScope.launch {
                pdfRenderMutex.withLock { try { renderer.close() } catch (_: Exception) { } }
                src.close()
            }
        }
    }

    var current by remember { mutableIntStateOf(initialPage.coerceIn(0, (total - 1).coerceAtLeast(0))) }
    var uiVisible by remember { mutableStateOf(false) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var searchResults by remember { mutableStateOf<List<Pair<Int, String>>?>(null) }
    var searching by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = current)
    val pageCount = if (spread) (total + 1) / 2 else total
    val pager = rememberPagerState(initialPage = if (spread) current / 2 else current) { pageCount.coerceAtLeast(1) }

    // 按目录分章（听书进度、「问这本书」用）
    val chapterRanges = remember(toc, total) {
        PdfReadAloud.chapterRanges(toc.filter { !it.title.startsWith("\u3000") }.map { it.index }, total)
    }
    val rangesNow = rememberUpdatedState(chapterRanges)

    fun report(p: Int) {
        if (p != current) {
            current = p
            onProgressChange(p)
        }
        bridge?.onPercent?.invoke((p + 1f) / total.coerceAtLeast(1))
        val rs = rangesNow.value
        val ci = PdfReadAloud.chapterOf(rs, p)
        rs.getOrNull(ci)?.let { r -> AiCorpus.position(ci, (p - r.first).toDouble() / (r.last - r.first + 1).coerceAtLeast(1)) }
    }
    LaunchedEffect(listState.firstVisibleItemIndex, paged) { if (!paged) report(listState.firstVisibleItemIndex) }
    LaunchedEffect(pager.currentPage, paged, spread) { if (paged) report(if (spread) pager.currentPage * 2 else pager.currentPage) }

    fun jump(p: Int) {
        val t = p.coerceIn(0, (total - 1).coerceAtLeast(0))
        scope.launch {
            if (paged) pager.scrollToPage(if (spread) t / 2 else t) else listState.scrollToItem(t)
            report(t)
        }
    }
    DisposableEffect(paged) {
        ReaderKeys.handler = { fwd -> jump(current + (if (fwd) 1 else -1) * (if (spread) 2 else 1)); true }
        onDispose { ReaderKeys.handler = null }
    }

    // ── 「问这本书」：原版也建全文（每章一节），点出处跳到对应的页 ─────────────
    LaunchedEffect(src, chapterRanges, ocrTick) {
        if (chapterRanges.isEmpty()) return@LaunchedEffect
        delay(1500) // 先让页面画出来
        val chapters = withContext(Dispatchers.IO) {
            chapterRanges.mapIndexedNotNull { k, r ->
                if (r.first >= CORPUS_MAX_PAGES) return@mapIndexedNotNull null
                val text = (r.first..minOf(r.last, CORPUS_MAX_PAGES - 1)).joinToString("\n") { TextLayerOps.joinLines(src.text(it)) }
                val name = toc.firstOrNull { it.index == r.first && !it.title.startsWith("\u3000") }?.title?.trim()
                BookChapter(k, name ?: "第 ${r.first + 1}～${r.last + 1} 页", text, href = "pdf:${r.first + 1}")
            }
        }
        if (chapters.any { it.text.isNotBlank() }) {
            AiCorpus.publish(bookKey, chapters)
            report(current)
        }
    }
    LaunchedEffect(Unit) {
        AiCorpus.jumps.collect { j ->
            val r = rangesNow.value.getOrNull(j.chapter) ?: return@collect
            jump(r.first + ((r.last - r.first + 1) * j.progression.coerceIn(0.0, 0.999)).toInt())
        }
    }

    // ── 划线：按页码在文字层里找原文，画在页面上；找不到的告诉外层（笔记里标「未能定位」） ─────────────
    val anns = bridge?.annotations ?: emptyList()
    var marks by remember { mutableStateOf<Map<Int, List<PdfDrawMark>>>(emptyMap()) }
    LaunchedEffect(anns, src, ocrTick, bridge?.pdfStarts) {
        val starts = bridge?.pdfStarts ?: emptyList()
        val (found, missing) = withContext(Dispatchers.IO) {
            val out = HashMap<Int, MutableList<PdfDrawMark>>()
            val miss = HashSet<String>()
            for (a in anns) {
                val mark = PdfAnchor.parse(a.locatorJson, a.selectedText, starts) ?: continue
                // 扫描版：这一页还没识别时先不算「找不到」
                if (useOcr && src.layer(mark.page - 1) == null) continue
                val hit = PdfAnchor.locateOriginal(mark, total) { src.layer(it) }
                if (hit == null) { miss += a.id; continue }
                val layer = src.layer(hit.pageIndex) ?: continue
                out.getOrPut(hit.pageIndex) { mutableListOf() } +=
                    PdfDrawMark(a.id, hit.pageIndex, TextLayerOps.rectsFor(layer, hit.start, hit.end), MarkKind.of(a.type), HighlightStyles.colorOf(a).color)
            }
            out to miss
        }
        marks = found
        bridge?.reportUnlocated?.invoke(missing)
    }

    // ── 选区与长按菜单 ─────────────
    val handlers = bridge?.selection
    val menuPrefs = remember { SelectionMenuPrefs(ctx) }
    var menuKind by remember { mutableStateOf(menuPrefs.lastKind) }
    var sel by remember { mutableStateOf<PdfSel?>(null) }
    /** 点中的已有划线和它在阅读区里的位置 */
    var tapped by remember { mutableStateOf<Pair<AnnotationEntity, Rect>?>(null) }
    var areaSize by remember { mutableStateOf(IntSize.Zero) }
    var rootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val pageCoords = remember { HashMap<Int, LayoutCoordinates>() }
    val pageImg = remember { HashMap<Int, IntSize>() }
    var layoutTick by remember { mutableIntStateOf(0) }
    val displayFitHeight = fitHeight && paged

    /** 第 [i] 页图片在阅读区里实际画的位置（还没排版出来时为 null） */
    fun geomOf(i: Int): PageGeom? {
        val root = rootCoords ?: return null
        val c = pageCoords[i] ?: return null
        if (!root.isAttached || !c.isAttached) return null
        val b = runCatching { root.localBoundingBoxOf(c, clipBounds = false) }.getOrNull() ?: return null
        val sz = c.size
        if (sz.width <= 0 || sz.height <= 0) return null
        val img = pageImg[i]
        val cr = if (img != null) TextLayerOps.contentRect(sz.width.toFloat(), sz.height.toFloat(), img.width.toFloat(), img.height.toFloat(), displayFitHeight)
        else NRect(0f, 0f, sz.width.toFloat(), sz.height.toFloat())
        val sx = b.width / sz.width
        val sy = b.height / sz.height
        return PageGeom(b.left + cr.x0 * sx, b.top + cr.y0 * sy, b.left + cr.x1 * sx, b.top + cr.y1 * sy)
    }

    fun visiblePages(): List<Int> = pageCoords.keys.sorted()

    fun chapterTitleOf(page: Int): String = toc.lastOrNull { it.index <= page }?.title?.trim() ?: title

    fun clearSel() { sel = null; tapped = null }

    /** 选区 → 交给翻译 / AI 解读 / 金句卡片 / 写想法 / 划线的信息 */
    fun payloadOf(s: PdfSel): SelectionPayload {
        val t = s.layer.text
        val raw = s.text
        val text = TextLayerOps.joinLines(raw).trim()
        val (b, a) = TextLayerOps.context(t, s.start, s.end)
        val chapter = chapterTitleOf(s.page)
        // 前文只取这一页选区之前的部分（在主线程里调用，不去读上一页，免得卡顿）
        val before = TextLayerOps.joinLines(t.substring(0, s.start.coerceIn(0, t.length))).takeLast(3000)
        val para = TextLayerOps.paragraphRange(s.layer, s.start)
        val paragraph = if (para.isEmpty()) text else TextLayerOps.joinLines(t.substring(para.first, (para.last + 1).coerceAtMost(t.length)))
        return SelectionPayload(
            text = text,
            locatorJson = PdfAnchor.originalLocator(s.page + 1, s.start, s.end, text, TextLayerOps.joinLines(b), TextLayerOps.joinLines(a), chapter),
            chapter = chapter,
            before = before,
            paragraph = paragraph,
        )
    }

    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

    /** 长按：吸附到词，弹出长按菜单 */
    fun onLongPress(pos: Offset) {
        if (handlers == null) return
        val page = visiblePages().firstOrNull { geomOf(it)?.contains(pos.x, pos.y) == true } ?: return
        val g = geomOf(page) ?: return
        val (nx, ny) = g.toPage(pos.x, pos.y) ?: return
        scope.launch {
            val layer = withContext(Dispatchers.IO) { src.layer(page) }
            if (layer == null || layer.isEmpty) {
                toast(if (useOcr) "这一页还没识别文字：点顶栏「识别文字」开始识别" else "这一页没有可以选的文字")
                return@launch
            }
            val off = TextLayerOps.hitOffset(layer, nx, ny) ?: return@launch
            val r = TextLayerOps.wordRange(layer.text, off)
            if (r.isEmpty()) return@launch
            tapped = null
            uiVisible = false
            sel = PdfSel(page, r.first, r.last + 1, layer)
        }
    }

    /** 轻点：点在已有划线上就弹出它的菜单 */
    fun markAt(pos: Offset): Pair<AnnotationEntity, Rect>? {
        for ((page, list) in marks) {
            val g = geomOf(page) ?: continue
            if (!g.contains(pos.x, pos.y)) continue
            val (nx, ny) = g.toPage(pos.x, pos.y) ?: continue
            val hit = list.lastOrNull { m -> m.rects.any { it.contains(nx, ny, 0.006f) } } ?: continue
            val a = anns.firstOrNull { it.id == hit.id } ?: continue
            val box = hit.rects.map { g.toScreen(it) }.reduce { x, y -> Rect(minOf(x.left, y.left), minOf(x.top, y.top), maxOf(x.right, y.right), maxOf(x.bottom, y.bottom)) }
            return a to box
        }
        return null
    }

    // ── 听书：几页一组读，高亮当前句、翻页跟随，读完一组接着下一组 ─────────────
    val tts = bridge?.tts
    var plan by remember { mutableStateOf<PdfReadAloud.Plan?>(null) }
    var ttsMark by remember { mutableStateOf<Pair<Int, List<NRect>>?>(null) }

    fun startRead(first: Int, fromOffset: Int, fromHere: Boolean) {
        if (useOcr && ocrDone == 0) { toast("扫描版要先识别文字才能朗读：点顶栏「识别文字」"); return }
        scope.launch {
            val pl = withContext(Dispatchers.IO) { PdfReadAloud.plan(first, fromOffset, total) { src.text(it) } }
            if (pl == null) { toast("这几页没有文字可以朗读"); return@launch }
            plan = pl
            val t = tts
            if (t != null) t.start(pl.text, fromHere, PdfReadAloud.scope(pl, rangesNow.value, total), PdfReadAloud.tag(pl.nextPage(total)))
            else onTtsRequest(pl.text.take(4000))
        }
    }
    val ttsCur = tts?.current
    LaunchedEffect(ttsCur, plan, tts?.highlight) {
        val c = ttsCur
        val pl = plan
        if (c == null || pl == null || PdfReadAloud.parseTag(c.tag) == null) { ttsMark = null; return@LaunchedEffect }
        val (pg, off) = PdfReadAloud.locate(pl, c.offset) ?: return@LaunchedEffect
        val layer = withContext(Dispatchers.IO) { src.layer(pg) } ?: return@LaunchedEffect
        val end = (off + c.text.length).coerceAtMost(layer.text.length)
        ttsMark = pg to (if (tts?.highlight != false) TextLayerOps.rectsFor(layer, off, end) else emptyList())
        if (tts?.follow != false && pg != current && !(spread && pg / 2 == current / 2)) jump(pg)
    }
    val ttsFin = tts?.finished
    LaunchedEffect(ttsFin) {
        val f = ttsFin ?: return@LaunchedEffect
        val next = PdfReadAloud.parseTag(f.tag) ?: return@LaunchedEffect
        if (plan == null) return@LaunchedEffect
        if (next >= 0) startRead(next, 0, false)
        else { plan = null; ttsMark = null; toast("全书读完了") }
    }

    val widthPx = (LocalConfiguration.current.screenWidthDp * ctx.resources.displayMetrics.density).toInt().coerceIn(600, 1600)

    @Composable
    fun PageImage(i: Int, modifier: Modifier) {
        var bmp by remember(i, widthPx) { mutableStateOf(cache.get(i)) }
        LaunchedEffect(i, widthPx) {
            if (bmp == null) bmp = withContext(Dispatchers.IO) { renderPage(renderer, i, widthPx) }?.also { cache.put(i, it) }
        }
        var boxSize by remember { mutableStateOf(IntSize.Zero) }
        DisposableEffect(i) { onDispose { pageCoords.remove(i) } }
        Box(
            modifier
                .background(if (invert) Color(0xFF262626) else Color.White)
                .onSizeChanged { boxSize = it }
                .onGloballyPositioned { c ->
                    pageCoords[i] = c
                    if (sel?.page == i) layoutTick++
                },
            contentAlignment = Alignment.Center,
        ) {
            val b = bmp
            if (b != null) {
                pageImg[i] = IntSize(b.width, b.height)
                Image(b.asImageBitmap(), contentDescription = "第 ${i + 1} 页",
                    contentScale = if (displayFitHeight) ContentScale.FillHeight else ContentScale.FillWidth,
                    colorFilter = if (invert) softInvert else null, modifier = Modifier.fillMaxSize())
            } else Text("${i + 1}", color = Color.Gray)
            val content = if (b != null) TextLayerOps.contentRect(boxSize.width.toFloat(), boxSize.height.toFloat(), b.width.toFloat(), b.height.toFloat(), displayFitHeight)
            else NRect(0f, 0f, boxSize.width.toFloat(), boxSize.height.toFloat())
            val tm = ttsMark
            PageMarksCanvas(marks[i] ?: emptyList(), if (tm != null && tm.first == i) tm.second else emptyList(), content, night, accent)
            // 选区和两头的把手画在页面里面：跟着页面滚动、缩放
            val s = sel
            if (s != null && s.page == i && content.width > 0f) {
                fun toBox(r: NRect) = Rect(content.x0 + r.x0 * content.width, content.y0 + r.y0 * content.height,
                    content.x0 + r.x1 * content.width, content.y0 + r.y1 * content.height)
                val rects = TextLayerOps.rectsFor(s.layer, s.start, s.end).map { toBox(it) }
                SelectionCanvas(rects, accent)
                if (rects.isNotEmpty()) {
                    fun dragTo(p: Offset, isStart: Boolean) {
                        val nx = ((p.x - content.x0) / content.width).coerceIn(0f, 1f)
                        val ny = ((p.y - content.y0) / content.height).coerceIn(0f, 1f)
                        val o = TextLayerOps.nearestOffset(s.layer, nx, ny) ?: return
                        val cur = sel ?: return
                        val (a, z) = if (isStart) o to cur.end else cur.start to o
                        if (a == z) return
                        sel = cur.copy(start = minOf(a, z), end = maxOf(a, z))
                    }
                    SelectionHandle(Offset(rects.first().left, rects.first().bottom), true, accent, onDrag = { dragTo(it, true) }, onDragEnd = {})
                    SelectionHandle(Offset(rects.last().right, rects.last().bottom), false, accent, onDrag = { dragTo(it, false) }, onDragEnd = {})
                }
            }
        }
    }

    val zoomMod = Modifier
        .pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ ->
                scale = (scale * zoom).coerceIn(1f, 5f)
                offset = if (scale <= 1.01f) Offset.Zero else Offset(
                    (offset.x + pan.x).coerceIn(-size.width * (scale - 1) / 2, size.width * (scale - 1) / 2),
                    (offset.y + pan.y).coerceIn(-size.height * (scale - 1) / 2, size.height * (scale - 1) / 2),
                )
            }
        }
        .pointerInput(paged, spread) {
            detectTapGestures(
                onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f },
                onLongPress = { pos -> onLongPress(pos) },
                onTap = { pos ->
                    if (sel != null || tapped != null) { clearSel(); return@detectTapGestures }
                    val hit = if (handlers != null) markAt(pos) else null
                    if (hit != null) { tapped = hit; uiVisible = false; return@detectTapGestures }
                    val w = size.width
                    when {
                        paged && scale <= 1f && pos.x < w * 0.3f -> jump(current - if (spread) 2 else 1)
                        paged && scale <= 1f && pos.x > w * 0.7f -> jump(current + if (spread) 2 else 1)
                        else -> uiVisible = !uiVisible
                    }
                },
            )
        }

    Box(Modifier.fillMaxSize().background(if (invert) Color(0xFF1A1A1A) else Color(0xFFE9E7E3)).onSizeChanged { areaSize = it }) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { rootCoords = it }.then(zoomMod)
            .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)) {
            if (paged) {
                HorizontalPager(state = pager, userScrollEnabled = scale <= 1f && sel == null, modifier = Modifier.fillMaxSize().systemBarsPadding()) { pg ->
                    if (spread) {
                        Row(Modifier.fillMaxSize().padding(4.dp), horizontalArrangement = Arrangement.Center) {
                            PageImage(pg * 2, Modifier.weight(1f).fillMaxHeight())
                            if (pg * 2 + 1 < total) PageImage(pg * 2 + 1, Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            PageImage(pg, if (fitHeight) Modifier.fillMaxHeight().aspectRatio(aspect) else Modifier.fillMaxWidth().aspectRatio(aspect))
                        }
                    }
                }
            } else {
                // 页面可以滚到状态栏下面，但第一页和最后一页不被状态栏 / 导航栏挡住
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = WindowInsets.systemBars.asPaddingValues(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(total) { i -> PageImage(i, Modifier.fillMaxWidth().aspectRatio(aspect)) }
                }
            }
        }

        // 长按菜单（和 EPUB、TXT 同一个）
        val s = sel
        val tp = tapped
        if (handlers != null && (s != null || tp != null)) {
            // 读一下 layoutTick：页面滚动、缩放后重新算菜单位置，菜单跟着选区走
            val tickRead = layoutTick
            val anchor: Rect = if (s != null) {
                val g = geomOf(s.page)
                val rs = TextLayerOps.rectsFor(s.layer, s.start, s.end)
                if (g != null && rs.isNotEmpty()) {
                    val a = g.toScreen(rs.first())
                    val z = g.toScreen(rs.last())
                    Rect(minOf(a.left, z.left), a.top, maxOf(a.right, z.right), z.bottom)
                } else Rect(areaSize.width / 2f, areaSize.height / 3f, areaSize.width / 2f, areaSize.height / 3f)
            } else tp!!.second
            val existing = tp?.first
            SelectionMenu(
                anchor = anchor,
                containerSize = areaSize,
                kind = existing?.let { MarkKind.of(it.type) } ?: menuKind,
                existing = existing,
                actions = if (existing != null) menuPrefs.visible.filter { it != MenuAction.PARAGRAPH && it != MenuAction.TTS } else menuPrefs.visible,
                night = night,
                onKindChange = { k ->
                    if (existing != null) {
                        handlers.onRestyle(existing, k, HighlightStyles.colorOf(existing))
                        tapped = existing.copy(type = k.key) to (tp?.second ?: anchor)
                    } else { menuKind = k; menuPrefs.lastKind = k }
                },
                onColor = { st ->
                    if (existing != null) { handlers.onRestyle(existing, MarkKind.of(existing.type), st); tapped = null }
                    else if (s != null) {
                        menuPrefs.lastColor = st
                        handlers.onMark(payloadOf(s), menuKind, st)
                        clearSel()
                    }
                },
                onDelete = { if (existing != null) { handlers.onDelete(existing); tapped = null } },
                onAction = { a ->
                    if (s != null) when (a) {
                        MenuAction.COPY -> {
                            val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("BookNext", TextLayerOps.joinLines(s.text)))
                            toast("已复制")
                            clearSel()
                        }
                        MenuAction.PARAGRAPH -> {
                            // 第一次扩到本句，已经是整句时扩到本段；菜单保持打开
                            val sr = TextLayerOps.sentenceRange(s.layer.text, s.start)
                            val r = if (s.start == sr.first && s.end == sr.last + 1) TextLayerOps.paragraphRange(s.layer, s.start) else sr
                            if (r.isEmpty()) toast("这里找不到完整的段落")
                            else sel = s.copy(start = r.first, end = r.last + 1)
                        }
                        MenuAction.TTS -> {
                            val from = TextLayerOps.sentenceRange(s.layer.text, s.start).first.coerceAtLeast(0)
                            startRead(s.page, from, fromHere = true)
                            clearSel()
                        }
                        else -> {
                            handlers.onAction(a, payloadOf(s))
                            clearSel()
                        }
                    } else if (existing != null) {
                        tapped = null
                        val pl = SelectionPayload(existing.selectedText, existing.locatorJson, Excerpts.chapterOf(existing.locatorJson), existing = existing)
                        if (a == MenuAction.COPY) {
                            val clip = Excerpts.copyText(existing.selectedText, existing.note, book?.title ?: title, book?.author ?: "",
                                Excerpts.chapterOf(existing.locatorJson), page = Excerpts.pageOf(existing.locatorJson, bridge?.pdfStarts ?: emptyList()))
                            val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("BookNext", clip))
                            toast("已复制（带出处）")
                        } else if (a == MenuAction.NOTE || a == MenuAction.TRANSLATE || a == MenuAction.AI || a == MenuAction.QUOTE) {
                            handlers.onAction(a, pl)
                        }
                    }
                },
            )
        }

        // 扫描版：识别进度（工具栏呼出时显示）
        if (useOcr && ocr != null && !ocr.complete && uiVisible) {
            Surface(
                Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 64.dp, start = 16.dp, end = 16.dp),
                shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            ) {
                Row(Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (ocr.running) "正在识别文字 ${ocr.done} / ${ocr.total} 页" else "扫描版：已识别 ${ocr.done} / ${ocr.total} 页",
                        style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f, fill = false),
                    )
                    TextButton(onClick = { if (ocr.running) ocr.pause() else ocr.start() }) {
                        Text(if (ocr.running) "暂停" else if (ocr.done > 0) "继续识别" else "开始识别", color = MaterialTheme.colorScheme.inversePrimary)
                    }
                }
            }
        }

        ReaderToolbarOverlay(
            state = ReaderToolbarState(
                title = title,
                currentPage = current,
                totalPages = total,
                bookmarks = bookmarks,
                tocEntries = toc,
                isTtsPlaying = isTtsPlaying,
                chapterTitle = toc.lastOrNull { it.index <= current }?.title?.trim() ?: title,
                progressLine = "第 ${current + 1} / $total 页 · ${((current + 1) * 100 / total.coerceAtLeast(1))}%" +
                    when {
                        useOcr && ocr != null && !ocr.complete -> " · 扫描版 · 已识别 ${ocr.done}/${ocr.total} 页"
                        useOcr -> " · 扫描版（已识别文字）"
                        hasText == false -> " · 扫描版"
                        else -> ""
                    },
                pageLabel = "页",
            ),
            visible = uiVisible,
            onVisibleChange = { uiVisible = it },
            onBack = onBack,
            onDarkModeChange = onDarkModeChange,
            onFontSizeChange = onFontSizeChange,
            onBrightnessChange = onBrightnessChange,
            onOrientationChange = onOrientationChange,
            onPageChange = { jump(it) },
            onNoteJump = { a ->
                val page = Excerpts.pageOf(a.locatorJson, bridge?.pdfStarts ?: emptyList())
                if (page != null) jump(page - 1)
                else Toast.makeText(ctx, "这条笔记认不出页码", Toast.LENGTH_SHORT).show()
            },
            onTtsStart = {
                if (hasText == false && !useOcr) Toast.makeText(ctx, "扫描版 PDF 没有文字层，不能朗读", Toast.LENGTH_LONG).show()
                else startRead(current, 0, fromHere = false)
            },
            onTtsStop = { plan = null; ttsMark = null; onTtsStop() },
            onTocJump = { jump(it) },
            onAddBookmark = { onAddBookmark(current) },
            onSearch = { q, _ ->
                if (useOcr && ocrDone == 0) {
                    Toast.makeText(ctx, "扫描版要先识别文字才能搜索：点顶栏「识别文字」", Toast.LENGTH_LONG).show()
                } else if (hasText == false && !useOcr) {
                    Toast.makeText(ctx, "扫描版 PDF 没有文字层，不能搜索", Toast.LENGTH_LONG).show()
                } else if (q.isNotBlank()) {
                    searching = true
                    searchResults = emptyList()
                    val variants = bridge?.searchVariants?.invoke(q) ?: listOf(q)
                    scope.launch {
                        val out = ArrayList<Pair<Int, String>>()
                        withContext(Dispatchers.IO) {
                            for (i in 0 until total) {
                                val t = src.text(i).replace(Regex("\\s+"), " ")
                                val v = variants.firstOrNull { t.contains(it, ignoreCase = true) } ?: continue
                                val p = t.indexOf(v, ignoreCase = true)
                                out += i to t.substring((p - 30).coerceAtLeast(0), (p + v.length + 50).coerceAtMost(t.length))
                                if (out.size % 5 == 0) withContext(Dispatchers.Main) { searchResults = out.toList() }
                            }
                        }
                        searchResults = out
                        searching = false
                    }
                }
            },
            book = book,
            sessions = sessions,
            coverUrl = coverUrl,
            onToggleFavorite = onToggleFavorite,
            pdfThumbs = { onJump -> Thumbnails(renderer, total, current, invert, onJump) },
        )

        searchResults?.let { res ->
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.fillMaxSize().statusBarsPadding()) {
                    Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (searching) "搜索中… 已找到 ${res.size} 页" else "找到 ${res.size} 页", modifier = Modifier.weight(1f))
                        TextButton(onClick = { searchResults = null }) { Text("关闭") }
                    }
                    if (searching) LinearProgressIndicator(Modifier.fillMaxWidth())
                    LazyColumn {
                        items(res) { (p, s) ->
                            Column(Modifier.fillMaxWidth().clickable { searchResults = null; jump(p) }.padding(16.dp, 10.dp)) {
                                Text("第 ${p + 1} 页", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                Text(s, style = MaterialTheme.typography.bodyMedium, maxLines = 3)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 缩略图网格 + 输入页码跳转 */
@Composable
private fun Thumbnails(renderer: PdfRenderer, total: Int, current: Int, invert: Boolean, onJump: (Int) -> Unit) {
    var input by remember { mutableStateOf("") }
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = input, onValueChange = { input = it.filter { c -> c.isDigit() }.take(5) }, singleLine = true,
                label = { Text("跳到第几页（共 $total 页）") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Button(onClick = { input.toIntOrNull()?.let { onJump((it - 1).coerceIn(0, total - 1)) } }, enabled = input.isNotEmpty()) { Text("跳转") }
        }
        LazyVerticalGrid(columns = GridCells.Adaptive(96.dp), modifier = Modifier.heightIn(max = 360.dp),
            contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items((0 until total).toList()) { i ->
                var bmp by remember(i) { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(i) { bmp = withContext(Dispatchers.IO) { renderPage(renderer, i, 200) } }
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { onJump(i) }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(0.72f).background(Color.White)) {
                        bmp?.let { Image(it.asImageBitmap(), contentDescription = "第 ${i + 1} 页缩略图", colorFilter = if (invert) softInvert else null, modifier = Modifier.fillMaxSize()) }
                    }
                    Text("${i + 1}", style = MaterialTheme.typography.labelSmall,
                        color = if (i == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** 渲染一页：整个过程（包括判断页数）都在锁里，并在 finally 里关页面 */
suspend fun renderPage(renderer: PdfRenderer, pageIndex: Int, width: Int = 1080): Bitmap? {
    return pdfRenderMutex.withLock {
        try {
            if (pageIndex < 0 || pageIndex >= renderer.pageCount) return@withLock null
            val page = renderer.openPage(pageIndex)
            try {
                val h = (width * page.height.toFloat() / page.width).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            } finally {
                page.close()
            }
        } catch (_: Exception) { null }
    }
}
