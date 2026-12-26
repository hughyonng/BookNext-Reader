package com.booknext.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.booknext.app.data.importer.BookImporter
import com.booknext.app.update.UpdateDialog
import com.booknext.app.update.Updater
import com.booknext.app.data.importer.OpenBookRequest
import com.booknext.app.data.local.prefs.UiPrefs
import com.booknext.app.ui.common.BookNextIcons
import com.booknext.app.data.repository.BookRepository
import com.booknext.app.assistant.nav.AppNavigationBus
import com.booknext.app.assistant.nav.UiIntent
import com.booknext.app.assistant.runtime.AppSessionSnapshot
import com.booknext.app.assistant.runtime.AppSessionState
import com.booknext.app.assistant.runtime.AppSurface
import com.booknext.app.ui.bookshelf.BookshelfScreen
import com.booknext.app.ui.category.CategoryScreen
import com.booknext.app.ui.common.BookNextTheme
import com.booknext.app.ui.home.MeScreen
import com.booknext.app.ui.home.NotesScreen
import com.booknext.app.ui.reader.look.LookStore
import com.booknext.app.ui.settings.BackupScreen
import com.booknext.app.ui.settings.LicensesScreen
import com.booknext.app.ui.settings.SettingsScreen
import com.booknext.app.ui.settings.TapZonesScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

sealed class Overlay {
    data class Reader(val bookId: String) : Overlay()
    data object Settings : Overlay()
    data object Stats : Overlay()
    data object Categories : Overlay()
    data object Backup : Overlay()
    data object TapZones : Overlay()
    data object Vocab : Overlay()
    data object Licenses : Overlay()
    data object Notes : Overlay()
    data object AiAssistant : Overlay()
    data object KnowledgeCenter : Overlay()
    data class KnowledgeDetail(val bookId: String) : Overlay()
    data object SelectionMenu : Overlay()
}

/** BookNext Cloud「用 BookNext 打开」时可以顺带传书名和作者，书名和书库里保持一致 */
const val EXTRA_TITLE = "com.booknext.extra.TITLE"
const val EXTRA_AUTHOR = "com.booknext.extra.AUTHOR"
/** 桌面快捷方式、小部件 */
const val ACTION_CONTINUE = "com.booknext.action.CONTINUE"
const val ACTION_IMPORT = "com.booknext.action.IMPORT"
const val EXTRA_BOOK_ID = "com.booknext.extra.BOOK_ID"

val LocalActivity = staticCompositionLocalOf<FragmentActivity> {
    error("No Activity provided")
}

/** 阅读页打开时注册：音量键翻页（返回 true 表示已处理） */
object ReaderKeys {
    @Volatile var handler: ((forward: Boolean) -> Boolean)? = null
}

/** 主界面要做的一次性动作：快捷方式「导入」→ 打开文件选择器 */
object HomeActions {
    val pending = MutableStateFlow<String?>(null)
}

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    companion object {
        const val ACTION_ASSISTANT_REMINDER = "com.booknext.action.ASSISTANT_REMINDER"
    }

    @Inject lateinit var uiPrefs: UiPrefs
    @Inject lateinit var bookImporter: BookImporter
    @Inject lateinit var bookRepository: BookRepository
    @Inject lateinit var lookStore: LookStore
    @Inject lateinit var appNavigationBus: AppNavigationBus
    @Inject lateinit var appSessionState: AppSessionState

    override fun onCreate(savedInstanceState: Bundle?) {
        // 进程被系统回收后重建时，不恢复 Readium 的阅读器 Fragment（它没有无参构造函数，恢复会闪退）；
        // 阅读页由 Compose 按状态重新打开。转屏、改字号、深浅色已在 Manifest 的 configChanges 里处理，不会重建。
        savedInstanceState?.let { s ->
            s.remove("android:support:fragments")
            s.getBundle("androidx.lifecycle.BundlableSavedStateRegistry.key")?.remove("android:support:fragments")
        }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        lifecycleScope.launch {
            if (!uiPrefs.cleanupV3Done.first()) {
                val n = bookRepository.removeBooksWithoutFiles()
                android.util.Log.i("BookNext", "一次性清理：删除 $n 条没有本地文件的书目")
                uiPrefs.setCleanupV3Done()
            }
        }
        addOnNewIntentListener { newIntent ->
            setIntent(newIntent)
            handleIncoming(newIntent)
        }

        setContent {
            val look by lookStore.look.collectAsState()
            val uiFontScale by uiPrefs.uiFontScale.collectAsState(initial = 1.0f)
            val importBusy by bookImporter.busy.collectAsState()
            val openRequest by bookImporter.openRequest.collectAsState()
            val importMessage by bookImporter.message.collectAsState()
            // 在线更新：正式版打开时查一次（测试版不自动查，免得弹窗打断虚拟手机测试）
            LaunchedEffect(Unit) {
                if (!BuildConfig.DEBUG) Updater.check(this@MainActivity, manual = false)
            }
            LaunchedEffect(importMessage) {
                importMessage?.let {
                    toast(it)
                    bookImporter.consumeMessage()
                }
            }

            BookNextTheme(appearance = look.appearance, dynamicColor = look.dynamicColor, uiFontScale = uiFontScale) {
                CompositionLocalProvider(LocalActivity provides this@MainActivity) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        MainShell(
                            openRequest = openRequest,
                            onOpenRequestHandled = { bookImporter.consumeOpenRequest() },
                            appNavigationBus = appNavigationBus,
                            appSessionState = appSessionState,
                        )
                        if (importBusy) ImportingOverlay()
                        UpdateDialog()
                    }
                }
            }
        }

        if (savedInstanceState == null) handleIncoming(intent)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            val h = ReaderKeys.handler
            if (h != null && lookStore.look.value.volumeKeys && h(keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) &&
            ReaderKeys.handler != null && lookStore.look.value.volumeKeys) return true
        return super.onKeyUp(keyCode, event)
    }

    /** 处理「用其他应用打开」「分享」、桌面快捷方式和小部件 */
    private fun handleIncoming(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            ACTION_ASSISTANT_REMINDER -> {
                appNavigationBus.dispatch(UiIntent.SwitchTab("chat"))
                return
            }
            ACTION_CONTINUE -> {
                val id = intent.getStringExtra(EXTRA_BOOK_ID)
                lifecycleScope.launch {
                    val target = id ?: bookRepository.recentBookId()
                    if (target != null) bookImporter.requestOpen(target) else toast("还没有读过的书")
                }
                return
            }
            ACTION_IMPORT -> { HomeActions.pending.value = "import"; return }
        }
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
        val debugFile = debugName?.takeIf { it.isNotBlank() }?.let { File(File(filesDir, "debug_import"), File(it).name) }
        bookImporter.enqueue(uris, debugFile, intent.getStringExtra(EXTRA_TITLE), intent.getStringExtra(EXTRA_AUTHOR))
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

private data class TabItem(
    val key: String,
    val label: String,
    @DrawableRes val icon: Int,
    @DrawableRes val selectedIcon: Int,
)

private val TABS = listOf(
    TabItem("shelf", "书架", R.drawable.ic_nav_shelf, R.drawable.ic_nav_shelf_filled),
    TabItem("chat", "AI 助手", R.drawable.ic_nav_ai, R.drawable.ic_nav_ai_filled),
    TabItem("tools", "阅读工具", R.drawable.ic_nav_tools, R.drawable.ic_nav_tools_filled),
    TabItem("me", "我的", R.drawable.ic_nav_me, R.drawable.ic_nav_me_filled),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainShell(
    openRequest: OpenBookRequest? = null,
    onOpenRequestHandled: () -> Unit = {},
    appNavigationBus: AppNavigationBus? = null,
    appSessionState: AppSessionState? = null,
) {
    var tab by rememberSaveable { mutableStateOf("shelf") }
    var overlayStack by remember { mutableStateOf(listOf<Overlay>()) }
    val currentOverlay = overlayStack.lastOrNull()
    val imeVisible = WindowInsets.isImeVisible
    val navigationCommand by (appNavigationBus?.command ?: MutableStateFlow<com.booknext.app.assistant.nav.NavigationCommand?>(null))
        .collectAsState()

    fun push(o: Overlay) { overlayStack = overlayStack + o }
    fun pop() { overlayStack = overlayStack.dropLast(1) }

    LaunchedEffect(openRequest) {
        val r = openRequest ?: return@LaunchedEffect
        overlayStack = listOf(Overlay.Reader(r.bookId))
        onOpenRequestHandled()
    }
    LaunchedEffect(navigationCommand?.commandId) {
        val command = navigationCommand ?: return@LaunchedEffect
        when (val intent = command.intent) {
            is UiIntent.OpenBook -> overlayStack = listOf(Overlay.Reader(intent.bookId))
            is UiIntent.OpenKnowledge -> {
                overlayStack = listOf(
                    intent.bookId?.let(Overlay::KnowledgeDetail) ?: Overlay.KnowledgeCenter,
                )
            }
            is UiIntent.OpenSettings -> overlayStack = listOf(Overlay.Settings)
            is UiIntent.SwitchTab -> {
                if (intent.tab in TABS.map { it.key }) {
                    overlayStack = emptyList()
                    tab = intent.tab
                }
            }
        }
        appNavigationBus?.consume(command.commandId)
    }
    LaunchedEffect(tab, currentOverlay) {
        val surface = when (currentOverlay) {
            is Overlay.Reader -> AppSurface.READER
            is Overlay.Settings, is Overlay.AiAssistant -> AppSurface.SETTINGS
            is Overlay.KnowledgeCenter, is Overlay.KnowledgeDetail -> AppSurface.KNOWLEDGE
            else -> AppSurface.HOME
        }
        val previous = appSessionState?.state?.value ?: AppSessionSnapshot()
        appSessionState?.publish(
            previous.copy(
                surface = surface,
                currentTab = tab,
                currentOverlay = currentOverlay?.let { it::class.simpleName },
                currentBookId = (currentOverlay as? Overlay.Reader)?.bookId
                    ?: (currentOverlay as? Overlay.KnowledgeDetail)?.bookId,
            ),
        )
    }
    val pending by HomeActions.pending.collectAsState()
    LaunchedEffect(pending) { if (pending == "import") { overlayStack = emptyList(); tab = "shelf" } }

    BackHandler(enabled = overlayStack.isNotEmpty()) { pop() }
    BackHandler(enabled = overlayStack.isEmpty() && tab != "shelf") { tab = "shelf" }

    when (val o = currentOverlay) {
        is Overlay.Reader -> {
            key(o.bookId) {
                com.booknext.app.ui.reader.ReaderScreen(
                    bookId = o.bookId,
                    onBack = { pop() },
                    onOpenAiSettings = { push(Overlay.AiAssistant) },
                    onOpenKnowledge = { push(Overlay.KnowledgeDetail(it)) },
                )
            }
            return
        }
        is Overlay.Settings -> { SettingsScreen(onBack = { pop() }, onOpen = { push(it) }); return }
        is Overlay.Stats -> { com.booknext.app.ui.stats.StatsScreen(onBack = { pop() }); return }
        is Overlay.Categories -> { CategoryScreen(onBookClick = { push(Overlay.Reader(it)) }, onMenuClick = { pop() }); return }
        is Overlay.Vocab -> { com.booknext.app.ui.vocab.VocabListScreen(onBack = { pop() }); return }
        is Overlay.Backup -> { BackupScreen(onBack = { pop() }); return }
        is Overlay.TapZones -> { TapZonesScreen(onBack = { pop() }); return }
        is Overlay.Licenses -> { LicensesScreen(onBack = { pop() }); return }
        is Overlay.Notes -> { NotesScreen(onOpenBook = { push(Overlay.Reader(it)) }, onBack = { pop() }); return }
        is Overlay.AiAssistant -> { com.booknext.app.ui.settings.AiAssistantScreen(onBack = { pop() }); return }
        is Overlay.KnowledgeCenter -> {
            com.booknext.app.ui.knowledge.KnowledgeCenterScreen(
                onBack = { pop() },
                onOpenBookKnowledge = { push(Overlay.KnowledgeDetail(it)) },
            )
            return
        }
        is Overlay.KnowledgeDetail -> {
            key(o.bookId) {
                com.booknext.app.ui.knowledge.KnowledgeDetailScreen(
                    bookId = o.bookId,
                    onBack = { pop() },
                )
            }
            return
        }
        is Overlay.SelectionMenu -> { com.booknext.app.ui.settings.SelectionMenuSettingsScreen(onBack = { pop() }); return }
        null -> {}
    }

    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val content: @Composable (Modifier) -> Unit = { m ->
        Box(m) {
            AnimatedContent(targetState = tab, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(200)) }, label = "tab") { t ->
                when (t) {
                    "chat" -> com.booknext.app.ui.ai.AiChatScreen(
                        onOpenSettings = { push(Overlay.AiAssistant) },
                    )
                    "tools" -> com.booknext.app.ui.ai.ReaderToolsScreen(
                        onOpenBook = { push(Overlay.Reader(it)) },
                        onOpenSettings = { push(Overlay.AiAssistant) },
                        onOpenKnowledge = { push(Overlay.KnowledgeCenter) },
                    )
                    "me" -> MeScreen(onOpen = { push(it) })
                    else -> BookshelfScreen(
                        onBookClick = { push(Overlay.Reader(it.bookId)) },
                        onManageCategories = { push(Overlay.Categories) },
                        onOpenVocab = { push(Overlay.Vocab) },
                        wide = wide,
                    )
                }
            }
        }
    }
    if (wide) {
        Row(Modifier.fillMaxSize()) {
            NavigationRail(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxHeight(),
                windowInsets = WindowInsets.systemBars.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
            ) {
                Spacer(Modifier.height(12.dp))
                TABS.forEach { t ->
                    NavigationRailItem(
                        selected = tab == t.key,
                        onClick = { tab = t.key },
                        icon = { Icon(painterResource(if (tab == t.key) t.selectedIcon else t.icon), contentDescription = t.label) },
                        label = { Text(t.label, style = MaterialTheme.typography.labelSmall) },
                        colors = NavigationRailItemDefaults.colors(
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }
            }
            content(Modifier.weight(1f).fillMaxHeight())
        }
    } else {
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (!imeVisible) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 0.dp,
                        modifier = Modifier.heightIn(min = 68.dp),
                    ) {
                        TABS.forEach { t ->
                            NavigationBarItem(
                                selected = tab == t.key,
                                onClick = { tab = t.key },
                                icon = { Icon(painterResource(if (tab == t.key) t.selectedIcon else t.icon), contentDescription = t.label) },
                                label = { Text(t.label, style = MaterialTheme.typography.labelSmall, maxLines = 1) },
                                alwaysShowLabel = true,
                                colors = NavigationBarItemDefaults.colors(
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                ),
                            )
                        }
                    }
                }
            },
        ) { pad ->
            content(Modifier.fillMaxSize().padding(bottom = pad.calculateBottomPadding()))
        }
    }
}
