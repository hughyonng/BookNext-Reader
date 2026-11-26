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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.booknext.app.ReaderKeys
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.data.local.db.ReadingSessionEntity
import com.booknext.app.pdf.PdfExtract
import com.booknext.app.ui.reader.LocalReaderBridge
import com.booknext.app.ui.reader.ReaderToolbarOverlay
import com.booknext.app.ui.reader.ReaderToolbarState
import com.booknext.app.ui.reader.TocEntry
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

/** PDF 原版：PDFBox 读出来的书签、每页文字（搜索 / 朗读用） */
private class PdfText(val file: File) {
    @Volatile var toc: List<TocEntry> = emptyList()
    @Volatile var hasText: Boolean? = null
    private val pages = HashMap<Int, String>()
    private var doc: PDDocument? = null
    private val lock = Any()

    fun open() = synchronized(lock) {
        if (doc == null) doc = try { PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()) } catch (_: Exception) { null }
        doc
    }

    fun loadToc() {
        val d = open() ?: return
        val items = synchronized(lock) { PdfExtract.outline(d) }
        toc = items.map { TocEntry(("　".repeat(it.level)) + it.title, it.page) }
        val n = synchronized(lock) { d.numberOfPages }
        val sample = listOf(0, n / 3, n / 2, (2 * n) / 3).distinct().filter { it in 0 until n }
        hasText = sample.any { text(it).count { c -> !c.isWhitespace() } >= 30 }
    }

    fun text(i: Int): String = synchronized(lock) {
        pages[i] ?: run {
            val d = open() ?: return@run ""
            PdfExtract.pageText(d, i).also { pages[i] = it }
        }
    }

    fun close() = synchronized(lock) { try { doc?.close() } catch (_: Exception) {}; doc = null }
}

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
    val text = remember(file) { PdfText(file) }
    var toc by remember { mutableStateOf<List<TocEntry>>(emptyList()) }
    var hasText by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(text) {
        withContext(Dispatchers.IO) { text.loadToc() }
        toc = text.toc; hasText = text.hasText
    }
    DisposableEffect(renderer) {
        onDispose {
            pdfCloseScope.launch {
                pdfRenderMutex.withLock { try { renderer.close() } catch (_: Exception) { } }
                text.close()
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

    fun report(p: Int) {
        if (p != current) {
            current = p
            onProgressChange(p)
        }
        bridge?.onPercent?.invoke((p + 1f) / total.coerceAtLeast(1))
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

    val widthPx = (LocalConfiguration.current.screenWidthDp * ctx.resources.displayMetrics.density).toInt().coerceIn(600, 1600)

    @Composable
    fun PageImage(i: Int, modifier: Modifier) {
        var bmp by remember(i, widthPx) { mutableStateOf(cache.get(i)) }
        LaunchedEffect(i, widthPx) {
            if (bmp == null) bmp = withContext(Dispatchers.IO) { renderPage(renderer, i, widthPx) }?.also { cache.put(i, it) }
        }
        Box(modifier.background(if (invert) Color(0xFF262626) else Color.White), contentAlignment = Alignment.Center) {
            val b = bmp
            if (b != null) {
                Image(b.asImageBitmap(), contentDescription = "第 ${i + 1} 页",
                    contentScale = if (fitHeight && paged) ContentScale.FillHeight else ContentScale.FillWidth,
                    colorFilter = if (invert) softInvert else null, modifier = Modifier.fillMaxSize())
            } else Text("${i + 1}", color = Color.Gray)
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
                onTap = { pos ->
                    val w = size.width
                    when {
                        paged && scale <= 1f && pos.x < w * 0.3f -> jump(current - if (spread) 2 else 1)
                        paged && scale <= 1f && pos.x > w * 0.7f -> jump(current + if (spread) 2 else 1)
                        else -> uiVisible = !uiVisible
                    }
                },
            )
        }

    Box(Modifier.fillMaxSize().background(if (invert) Color(0xFF1A1A1A) else Color(0xFFE9E7E3))) {
        Box(Modifier.fillMaxSize().then(zoomMod).graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)) {
            if (paged) {
                HorizontalPager(state = pager, userScrollEnabled = scale <= 1f, modifier = Modifier.fillMaxSize().systemBarsPadding()) { pg ->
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
                    if (hasText == false) " · 扫描版" else "",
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
                val page = com.booknext.app.ui.reader.Excerpts.pageOf(a.locatorJson, bridge?.pdfStarts ?: emptyList())
                if (page != null) jump(page - 1)
                else Toast.makeText(ctx, "这条笔记认不出页码", Toast.LENGTH_SHORT).show()
            },
            onTtsStart = {
                if (hasText == false) Toast.makeText(ctx, "扫描版 PDF 没有文字层，不能朗读", Toast.LENGTH_LONG).show()
                else scope.launch {
                    val t = withContext(Dispatchers.IO) { (current until (current + 3).coerceAtMost(total)).joinToString("\n") { text.text(it) } }
                    if (t.isNotBlank()) onTtsRequest(t.take(4000))
                }
            },
            onTtsStop = onTtsStop,
            onTocJump = { jump(it) },
            onAddBookmark = { onAddBookmark(current) },
            onSearch = { q, _ ->
                if (hasText == false) {
                    Toast.makeText(ctx, "扫描版 PDF 没有文字层，不能搜索", Toast.LENGTH_LONG).show()
                } else if (q.isNotBlank()) {
                    searching = true
                    searchResults = emptyList()
                    val variants = bridge?.searchVariants?.invoke(q) ?: listOf(q)
                    scope.launch {
                        val out = ArrayList<Pair<Int, String>>()
                        withContext(Dispatchers.IO) {
                            for (i in 0 until total) {
                                val t = text.text(i).replace(Regex("\\s+"), " ")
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
