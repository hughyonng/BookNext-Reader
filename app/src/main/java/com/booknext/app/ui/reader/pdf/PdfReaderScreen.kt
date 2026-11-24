package com.booknext.app.ui.reader.pdf

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.ui.zIndex
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.data.local.db.ReadingSessionEntity
import com.booknext.app.ui.reader.ReaderToolbarOverlay
import com.booknext.app.ui.reader.ReaderToolbarState
import com.booknext.app.ui.reader.readerGestures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

private val pdfRenderMutex = Mutex()

/** 关闭 PDF 用的后台协程：要等正在渲染的那一页画完（拿到锁）再关 */
private val pdfCloseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
) {
    var currentPage by remember { mutableIntStateOf(initialPage) }
    var totalPages by remember { mutableIntStateOf(0) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var scrollMode by remember { mutableStateOf(false) }
    var uiVisible by remember { mutableStateOf(true) }

    val renderer = remember(file) {
        try {
            PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
        } catch (e: Exception) {
            null
        }
    }
    if (renderer == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("PDF 文件加载失败，可能尚未上传完成。请稍后重试。", color = MaterialTheme.colorScheme.error)
        }
        return
    }
    var pageBitmaps = remember { mutableStateListOf<Bitmap?>() }
    val scope = rememberCoroutineScope()

    // 只在离开阅读器（renderer 不再使用）时关闭 PDF。
    // 后台可能还有一页正在渲染，直接 close() 会闪退「Current page not closed」，所以放到锁里关。
    DisposableEffect(renderer) {
        totalPages = renderer.pageCount
        onDispose {
            pdfCloseScope.launch {
                pdfRenderMutex.withLock {
                    try { renderer.close() } catch (_: Exception) { }
                }
            }
        }
    }

    // 滚动模式：在后台逐页渲染。切换模式时只停掉渲染任务，不关闭 PDF
    DisposableEffect(renderer, scrollMode) {
        val job = if (scrollMode) {
            scope.launch {
                for (i in pageBitmaps.size until totalPages) {
                    val bmp = withContext(Dispatchers.IO) { renderPage(renderer, i) }
                    pageBitmaps.add(bmp)
                }
            }
        } else null
        onDispose {
            job?.cancel()
            // 图片可能还在屏幕上显示，不手动 recycle，交给系统回收
            pageBitmaps.clear()
        }
    }

    LaunchedEffect(currentPage, renderer, scrollMode) {
        if (!scrollMode) {
            withContext(Dispatchers.IO) {
                bitmap = renderPage(renderer, currentPage.coerceIn(0, totalPages - 1))
            }
        }
    }

    fun goPage(delta: Int) {
        val next = (currentPage + delta).coerceIn(0, totalPages - 1)
        if (next != currentPage) {
            currentPage = next
            onProgressChange(next)
        }
    }

    Box(Modifier.fillMaxSize()) {
        if (scrollMode) {
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentPage)

            LaunchedEffect(listState.firstVisibleItemIndex) {
                val idx = listState.firstVisibleItemIndex
                if (idx in 0 until totalPages) {
                    onProgressChange(idx)
                }
            }

            LaunchedEffect(listState.layoutInfo.visibleItemsInfo) {
                val visibleIndices = listState.layoutInfo.visibleItemsInfo.map { it.index }
                val keepRange = ((visibleIndices.minOrNull() ?: 0) - 3)..
                                ((visibleIndices.maxOrNull() ?: 0) + 3)
                for (i in pageBitmaps.indices) {
                    if (i !in keepRange && pageBitmaps[i] != null) {
                        pageBitmaps[i]?.recycle()
                        pageBitmaps[i] = null
                    }
                }
                for (idx in visibleIndices) {
                    while (idx >= pageBitmaps.size) {
                        val i = pageBitmaps.size
                        if (i >= totalPages) break
                        val bmp = withContext(Dispatchers.IO) { renderPage(renderer, i) }
                        pageBitmaps.add(bmp)
                    }
                }
            }

            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                items(totalPages) { i ->
                    if (i < pageBitmaps.size && pageBitmaps[i] != null) {
                        Image(
                            bitmap = pageBitmaps[i]!!.asImageBitmap(),
                            contentDescription = "Page ${i + 1}",
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        HorizontalDivider(thickness = 1.dp)
                    } else {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(200.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                            Text("${i + 1}")
                        }
                    }
                }
            }
        } else {
            Box(
                modifier = Modifier.fillMaxSize()
                    .readerGestures(
                        onPrevPage = { goPage(-1) },
                        onNextPage = { goPage(1) },
                        onToggleUI = { uiVisible = !uiVisible },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                bitmap?.let {
                    Image(
                        bitmap = it.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } ?: CircularProgressIndicator()
            }
        }

        ReaderToolbarOverlay(
            modifier = Modifier.zIndex(1f),
            state = ReaderToolbarState(
                title = title,
                currentPage = currentPage,
                totalPages = totalPages,
                bookmarks = bookmarks,
            ),
            visible = uiVisible,
            onBack = onBack,
            onDarkModeChange = onDarkModeChange,
            onFontSizeChange = onFontSizeChange,
            onBrightnessChange = onBrightnessChange,
            onOrientationChange = onOrientationChange,
            onPageChange = { goPage(it - currentPage) },
            onTtsStart = {},
            onTtsStop = {},
            onTocJump = { goPage(it - currentPage) },
            onAddBookmark = { onAddBookmark(currentPage) },
            onAutoScroll = { _, _ -> scrollMode = true },
            onSearch = { _, _ -> },
            onPrevChapter = onPrevChapter,
            onNextChapter = onNextChapter,
            onPageTextCopy = onPageTextCopy,
            onBookmarkManage = onBookmarkManage,
            book = book,
            sessions = sessions,
            coverUrl = coverUrl,
            onToggleFavorite = onToggleFavorite,
            currentVisualOptions = currentVisualOptions,
            currentControlOptions = currentControlOptions,
            currentOtherOptions = currentOtherOptions,
            onSaveVisualOptions = onSaveVisualOptions,
            onSaveControlOptions = onSaveControlOptions,
            onSaveOtherOptions = onSaveOtherOptions,
        )
    }
}

suspend fun renderPage(renderer: PdfRenderer, pageIndex: Int): Bitmap? {
    return pdfRenderMutex.withLock {
        try {
            // PDF 已经关闭时 pageCount 会抛异常，所以也放在锁和 try 里面
            if (pageIndex < 0 || pageIndex >= renderer.pageCount) return@withLock null
            val page = renderer.openPage(pageIndex)
            try {
                val w = 1080
                val h = (w * page.height.toFloat() / page.width).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                // PDF 页面本身是透明底，先铺白色，夜间模式下文字才看得清
                bmp.eraseColor(android.graphics.Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            } finally {
                page.close()
            }
        } catch (_: Exception) { null }
    }
}
