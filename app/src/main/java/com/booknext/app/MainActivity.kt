package com.booknext.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import com.booknext.app.data.importer.BookImporter
import com.booknext.app.data.repository.BookRepository
import androidx.compose.ui.graphics.Color
import androidx.fragment.app.FragmentActivity
import com.booknext.app.data.local.prefs.UiPrefs
import com.booknext.app.ui.bookshelf.BookshelfScreen
import com.booknext.app.ui.category.CategoryScreen
import com.booknext.app.ui.common.BookNextTheme
import com.booknext.app.ui.common.LocalAppTheme
import com.booknext.app.ui.drawer.DrawerContent
import com.booknext.app.ui.drawer.DrawerPage
import com.booknext.app.ui.recent.RecentScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

sealed class Overlay {
    data class Reader(val bookId: String) : Overlay()
    data object Settings : Overlay()
    data object Quotes : Overlay()
    data object Stats : Overlay()
    data object Bookmarks : Overlay()
}

/** 打开某本书的请求（nonce 让同一本书连着打开两次也能生效） */
data class OpenBookRequest(val bookId: String, val nonce: Long = System.nanoTime())

/** BookNext Cloud「用 BookNext 打开」时可以顺带传书名和作者，书名和书库里保持一致 */
const val EXTRA_TITLE = "com.booknext.extra.TITLE"
const val EXTRA_AUTHOR = "com.booknext.extra.AUTHOR"

val LocalActivity = staticCompositionLocalOf<FragmentActivity> {
    error("No Activity provided")
}

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject lateinit var uiPrefs: UiPrefs
    @Inject lateinit var bookImporter: BookImporter
    @Inject lateinit var bookRepository: BookRepository

    private val openRequest = mutableStateOf<OpenBookRequest?>(null)
    private val importing = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // 改造成纯本地阅读器后的一次性清理：删掉旧云盘留下、手机上没有文件的书目
        lifecycleScope.launch {
            if (!uiPrefs.cleanupV3Done.first()) {
                val n = bookRepository.removeBooksWithoutFiles()
                android.util.Log.i("BookNext", "一次性清理：删除 $n 条没有本地文件的书目")
                uiPrefs.setCleanupV3Done()
            }
        }
        // App 已经开着时，再从别的应用「用 BookNext 打开」走这里（launchMode = singleTask）
        addOnNewIntentListener { newIntent ->
            setIntent(newIntent)
            handleIncoming(newIntent)
        }

        setContent {
            val themeId by uiPrefs.themeId.collectAsState(initial = "blue")
            val darkMode by uiPrefs.darkMode.collectAsState(initial = false)
            val uiFontScale by uiPrefs.uiFontScale.collectAsState(initial = 1.0f)
            val uiFontFamily by uiPrefs.uiFontFamily.collectAsState(initial = "sans-serif")
            val uiLineSpacing by uiPrefs.uiLineSpacing.collectAsState(initial = 1.5f)
            val blueLight by uiPrefs.blueLight.collectAsState(initial = false)
            val blueLightAmount by uiPrefs.blueLightAmount.collectAsState(initial = 0.3f)
            val scope = rememberCoroutineScope()

            BookNextTheme(
                themeId = themeId,
                darkTheme = darkMode,
                uiFontScale = uiFontScale,
                uiFontFamily = uiFontFamily,
                uiLineSpacing = uiLineSpacing,
            ) {
                CompositionLocalProvider(LocalActivity provides this@MainActivity) {
                    Box(Modifier.fillMaxSize()) {
                        MainDrawerScaffold(
                            isDarkMode = darkMode,
                            onDarkModeToggle = {
                                scope.launch { uiPrefs.saveDarkMode(!darkMode) }
                            },
                            blueLight = blueLight,
                            blueLightAmount = blueLightAmount,
                            openRequest = openRequest.value,
                            onOpenRequestHandled = { openRequest.value = null },
                        )
                        if (importing.value) ImportingOverlay()
                    }
                }
            }
        }

        // 转屏等重建时 savedInstanceState 不为空，不重复导入
        if (savedInstanceState == null) handleIncoming(intent)
    }

    /** 处理「用其他应用打开」「分享」进来的书：先导入书库，只有一本时直接打开 */
    private fun handleIncoming(intent: Intent?) {
        if (intent == null) return
        val uris = mutableListOf<Uri>()
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.data?.let { uris += it }
            Intent.ACTION_SEND ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { uris += it }
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { uris += it }
        }
        // 只给测试版用：虚拟手机测试把示例书放在 files/debug_import/ 里，用文件名触发导入
        val debugName = if (BuildConfig.DEBUG) intent.getStringExtra("debug_import_name") else null
        if (uris.isEmpty() && debugName.isNullOrBlank()) return
        val hintTitle = intent.getStringExtra(EXTRA_TITLE)
        val hintAuthor = intent.getStringExtra(EXTRA_AUTHOR)
        val single = uris.size + (if (debugName.isNullOrBlank()) 0 else 1) == 1

        importing.value = true
        lifecycleScope.launch {
            val results = mutableListOf<BookImporter.Result>()
            if (!debugName.isNullOrBlank()) {
                val f = File(File(filesDir, "debug_import"), File(debugName).name)
                results += if (f.exists()) bookImporter.importFile(f, hintTitle, hintAuthor)
                else BookImporter.Result.Failed("测试文件不存在：${f.name}")
            }
            for (u in uris) {
                results += bookImporter.importUri(u, if (single) hintTitle else null, if (single) hintAuthor else null)
            }
            importing.value = false

            val opened = results.mapNotNull { it.bookId }
            val failed = results.filterIsInstance<BookImporter.Result.Failed>()
            if (single) {
                when (val r = results.firstOrNull()) {
                    is BookImporter.Result.Existing -> toast("这本书已在书架上，接着上次的进度读")
                    is BookImporter.Result.Failed -> toast(r.message)
                    else -> Unit
                }
                opened.firstOrNull()?.let { openRequest.value = OpenBookRequest(it) }
            } else {
                toast(buildString {
                    append("已加入书架 ${opened.size} 本")
                    if (failed.isNotEmpty()) append("，${failed.size} 本失败：${failed.first().message}")
                })
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }
}

@Composable
private fun ImportingOverlay() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.35f))
            .pointerInput(Unit) {},
        contentAlignment = Alignment.Center,
    ) {
        Surface(shape = RoundedCornerShape(12.dp), tonalElevation = 4.dp) {
            Row(
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                Spacer(Modifier.width(14.dp))
                Text("正在导入…")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainDrawerScaffold(
    isDarkMode: Boolean,
    onDarkModeToggle: () -> Unit,
    blueLight: Boolean = false,
    blueLightAmount: Float = 0.3f,
    openRequest: OpenBookRequest? = null,
    onOpenRequestHandled: () -> Unit = {},
) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var currentPage by rememberSaveable { mutableStateOf(DrawerPage.BOOKSHELF.name) }
    var overlayStack by remember { mutableStateOf(listOf<Overlay>()) }
    var showFavoritesOnly by rememberSaveable { mutableStateOf(false) }
    val currentOverlay = overlayStack.lastOrNull()

    fun pushOverlay(o: Overlay) { overlayStack = overlayStack + o }

    // 从别的应用打开的书：直接进入阅读器（返回后回到书架）
    LaunchedEffect(openRequest) {
        val r = openRequest ?: return@LaunchedEffect
        drawerState.snapTo(DrawerValue.Closed)
        overlayStack = listOf(Overlay.Reader(r.bookId))
        onOpenRequestHandled()
    }
    fun popOverlay() { overlayStack = overlayStack.dropLast(1) }

    BackHandler(enabled = overlayStack.isNotEmpty() || drawerState.isOpen) {
        when {
            overlayStack.isNotEmpty() -> popOverlay()
            drawerState.isOpen -> scope.launch { drawerState.close() }
        }
    }

    when (val overlay = currentOverlay) {
        is Overlay.Reader -> {
            com.booknext.app.ui.reader.ReaderScreen(
                bookId = overlay.bookId,
                onBack = { popOverlay() },
            )
            return
        }
        is Overlay.Settings -> {
            com.booknext.app.ui.settings.SettingsScreen(
                onBack = { popOverlay() },
            )
            return
        }
        is Overlay.Quotes -> {
            com.booknext.app.ui.quotes.QuotesScreen(onBack = { popOverlay() })
            return
        }
        is Overlay.Stats -> {
            com.booknext.app.ui.stats.StatsScreen(onBack = { popOverlay() })
            return
        }
        is Overlay.Bookmarks -> {
            com.booknext.app.ui.bookmarks.BookmarksScreen(
                onBack = { popOverlay() },
                onBookClick = { pushOverlay(Overlay.Reader(it)) },
            )
            return
        }
        null -> { /* continue to main content */ }
    }

    val currentThemeId = LocalAppTheme.current.id

    Box(modifier = Modifier.fillMaxSize()) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                DrawerContent(
                    currentPage = DrawerPage.entries.firstOrNull { it.name == currentPage } ?: DrawerPage.BOOKSHELF,
                    onPageSelect = { page ->
                        currentPage = page.name
                        scope.launch { drawerState.close() }
                    },
                    onSettingsClick = {
                        scope.launch { drawerState.close() }
                        pushOverlay(Overlay.Settings)
                    },
                    onDarkModeToggle = onDarkModeToggle,
                    isDarkMode = isDarkMode,
                )
            },
        ) {
            AnimatedContent(
                targetState = "$currentPage-$currentThemeId",
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "page_switch",
            ) { key ->
                val page = DrawerPage.entries.firstOrNull { it.name == key.substringBefore("-") } ?: DrawerPage.BOOKSHELF
                when (page) {
                    DrawerPage.RECENT -> RecentScreen(
                        onBookClick = { pushOverlay(Overlay.Reader(it)) },
                        onMenuClick = { scope.launch { drawerState.open() } },
                        onNavigateToNotes = { pushOverlay(Overlay.Quotes) },
                        onNavigateToStats = { pushOverlay(Overlay.Stats) },
                        onNavigateToFavorites = {
                            currentPage = DrawerPage.BOOKSHELF.name
                            showFavoritesOnly = true
                        },
                        onNavigateToBookmarks = { pushOverlay(Overlay.Bookmarks) },
                    )
                    DrawerPage.BOOKSHELF -> BookshelfScreen(
                        onBookClick = { pushOverlay(Overlay.Reader(it.bookId)) },
                        onMenuClick = { scope.launch { drawerState.open() } },
                        showFavoritesOnly = showFavoritesOnly,
                        onFavoritesFilterCleared = { showFavoritesOnly = false },
                    )
                    DrawerPage.CATEGORY -> CategoryScreen(
                        onBookClick = { pushOverlay(Overlay.Reader(it)) },
                        onMenuClick = { scope.launch { drawerState.open() } },
                    )
                }
            }
        }

        if (blueLight) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(1f, 0.7f, 0.4f, (blueLightAmount * 0.2f).coerceIn(0f, 0.4f)))
            )
        }
    }
}
