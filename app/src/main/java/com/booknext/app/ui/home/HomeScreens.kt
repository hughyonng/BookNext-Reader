package com.booknext.app.ui.home

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.BuildConfig
import com.booknext.app.update.Updater
import com.booknext.app.Overlay
import com.booknext.app.data.backup.BackupService
import com.booknext.app.data.local.db.AnnotationDao
import com.booknext.app.data.local.db.AnnotationEntity
import com.booknext.app.data.local.db.BookDao
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.data.local.prefs.UiPrefs
import com.booknext.app.ui.common.tnum
import com.booknext.app.ui.common.AppListRow
import com.booknext.app.ui.common.AppMetricTile
import com.booknext.app.ui.common.AppSectionCard
import com.booknext.app.ui.common.AppSectionTitle
import com.booknext.app.ui.common.AppUi
import com.booknext.app.ui.reader.HighlightStyles
import com.booknext.app.ui.reader.Excerpts
import com.booknext.app.ui.reader.ReaderJump
import com.booknext.app.pdf.PdfReflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

data class NoteGroup(
    val book: BookEntity,
    val bookmarks: List<Int>,
    val notes: List<AnnotationEntity>,
    /** PDF：按原版页码分好组的笔记（其他格式为 null） */
    val pages: List<Excerpts.PageGroup<AnnotationEntity>>? = null,
    /** PDF 电子书形态每一节在原版的起始页 */
    val starts: List<Int> = emptyList(),
)

@HiltViewModel
class NotesViewModel @Inject constructor(
    bookDao: BookDao,
    annotationDao: AnnotationDao,
    private val uiPrefs: UiPrefs,
    private val backup: BackupService,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
) : ViewModel() {
    private val _groups = MutableStateFlow<List<NoteGroup>>(emptyList())
    val groups: StateFlow<List<NoteGroup>> = _groups

    init {
        viewModelScope.launch {
            combine(bookDao.observeAll(), annotationDao.observeAll(), uiPrefs.allBookmarks) { b, a, marks ->
                Triple(b, a, marks)
            }.collect { (books, anns, allMarks) ->
                val byBook = anns.groupBy { it.bookId }
                val out = ArrayList<NoteGroup>()
                for (book in books.sortedByDescending { it.lastReadAt }) {
                    val marks = allMarks[book.bookId].orEmpty()
                    val notes = byBook[book.bookId].orEmpty().sortedBy { it.createdAt }
                    if (marks.isEmpty() && notes.isEmpty()) continue
                    if (book.format.equals("pdf", true) && notes.isNotEmpty()) {
                        val starts = withContext(Dispatchers.IO) {
                            runCatching { PdfReflow.cached(appContext, book.bookId)?.second }.getOrNull() ?: emptyList()
                        }
                        out += NoteGroup(book, marks.sorted(), notes, Excerpts.groupByPage(notes) { Excerpts.pageOf(it.locatorJson, starts) }, starts)
                    } else out += NoteGroup(book, marks.sorted(), notes)
                }
                _groups.value = out
            }
        }
    }

    fun exportMarkdown(uri: Uri, done: (String) -> Unit) {
        viewModelScope.launch {
            val r = runCatching { backup.exportNotesMarkdown(uri) }
            done(r.fold({ "已导出 $it 条笔记" }, { "导出失败：${it.message}" }))
        }
    }
}

private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesScreen(
    onOpenBook: (String) -> Unit,
    onBack: (() -> Unit)? = null,
    vm: NotesViewModel = hiltViewModel(),
) {
    val groups by vm.groups.collectAsState()
    val ctx = LocalContext.current
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) vm.exportMarkdown(uri) { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show() }
    }
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("笔记与书签", style = MaterialTheme.typography.headlineLarge) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    }
                },
                actions = {
                    if (groups.isNotEmpty()) IconButton(onClick = { exporter.launch("BookNext 笔记.md") }) {
                        Icon(Icons.Default.IosShare, contentDescription = "导出为 Markdown")
                    }
                },
            )
        },
    ) { pad ->
        if (groups.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                    Icon(Icons.Default.EditNote, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
                    Spacer(Modifier.height(12.dp))
                    Text("还没有书签和划线", style = MaterialTheme.typography.titleMedium)
                    Text("读书时长按文字可以划线、写想法；往下拉可以加书签", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(groups, key = { it.book.bookId }) { g ->
                Surface(shape = RoundedCornerShape(AppUi.CardRadius), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Row(
                            Modifier.fillMaxWidth().clickable { onOpenBook(g.book.bookId) }.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(g.book.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${g.notes.size} 条划线和想法 · ${g.bookmarks.size} 个书签", style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "打开这本书")
                        }
                        val pages = g.pages
                        if (pages == null) {
                            g.notes.forEach { n -> NoteRow(n, onCopy = { copyNote(ctx, g, n) }) { onOpenBook(g.book.bookId) } }
                        } else {
                            // PDF：按页码分组，点一条直接打开到那一页
                            pages.forEach { pg ->
                                Text(if (pg.page != null) "第 ${pg.page} 页" else "页码未知", style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 2.dp))
                                pg.items.forEach { n ->
                                    NoteRow(n, onCopy = { copyNote(ctx, g, n) }) {
                                        pg.page?.let { ReaderJump.set(g.book.bookId, it - 1) }
                                        onOpenBook(g.book.bookId)
                                    }
                                }
                            }
                        }
                        if (g.bookmarks.isNotEmpty()) {
                            Text("书签：" + g.bookmarks.joinToString("、") { "第 ${it + 1} 处" },
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                        }
                    }
                }
            }
        }
    }
}

/** 复制一条笔记：原文、想法和出处「——《书名》作者 · 章节 · 第 N 页」 */
private fun copyNote(ctx: android.content.Context, g: NoteGroup, n: AnnotationEntity) {
    val page = if (g.pages != null) Excerpts.pageOf(n.locatorJson, g.starts) else null
    val text = Excerpts.copyText(n.selectedText, n.note, g.book.title, g.book.author, Excerpts.chapterOf(n.locatorJson), page)
    val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    cm.setPrimaryClip(android.content.ClipData.newPlainText("BookNext", text))
    Toast.makeText(ctx, "已复制（带出处）", Toast.LENGTH_SHORT).show()
}

@Composable
private fun NoteRow(n: AnnotationEntity, onCopy: () -> Unit, onClick: () -> Unit) {
    val style = HighlightStyles.of(n)
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)) {
        Box(Modifier.width(4.dp).heightIn(min = 36.dp).clip(RoundedCornerShape(2.dp)).background(Color(style.color)))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            if (n.selectedText.isNotBlank()) Text(n.selectedText, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
            if (n.source == "quote") {
                Text(
                    "金句收藏" + if (n.note.isNotBlank()) "：" + n.note else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else if (n.note.isNotBlank()) {
                Text(HighlightStyles.noteLabel(n) + "：" + n.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            Text("${style.label} · ${dateFmt.format(Date(n.createdAt))}", style = MaterialTheme.typography.labelSmall.tnum(),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onCopy) { Icon(Icons.Default.ContentCopy, contentDescription = "复制这条笔记（带出处）") }
    }
}

// ── 我的 ────────────────────────────────────────────────

data class MeStats(val totalSeconds: Long = 0, val books: Int = 0, val finished: Int = 0, val notes: Int = 0, val weekSeconds: Long = 0)

@HiltViewModel
class MeViewModel @Inject constructor(bookDao: BookDao, annotationDao: AnnotationDao) : ViewModel() {
    val stats: StateFlow<MeStats> = combine(bookDao.observeAll(), annotationDao.observeAll()) { b, a ->
        MeStats(b.sumOf { it.totalReadingSeconds }, b.size, b.count { it.isFinished || it.readingPercent >= 0.99f }, a.size)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), MeStats())
}

private fun hm(s: Long): Pair<String, String> = if (s < 3600) "${s / 60}" to "分钟" else "%.1f".format(s / 3600f) to "小时"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeScreen(onOpen: (Overlay) -> Unit, vm: MeViewModel = hiltViewModel()) {
    val st by vm.stats.collectAsState()
    val ctx = LocalContext.current
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { TopAppBar(title = { Text("我的", style = MaterialTheme.typography.headlineLarge) }) },
    ) { pad ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = AppUi.PagePadding, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(AppUi.CardGap),
        ) {
            val (v, u) = hm(st.totalSeconds)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppMetricTile(v, "累计$u", Modifier.weight(1f).clickable { onOpen(Overlay.Stats) })
                AppMetricTile("${st.books}", "书库", Modifier.weight(1f).clickable { onOpen(Overlay.Stats) })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppMetricTile("${st.finished}", "读完", Modifier.weight(1f).clickable { onOpen(Overlay.Stats) })
                AppMetricTile("${st.notes}", "笔记", Modifier.weight(1f).clickable { onOpen(Overlay.Notes) })
            }

            AppSectionTitle("阅读")
            AppSectionCard {
                MeRow(Icons.Default.BarChart, "阅读统计", "累计时长、读书数量和最近阅读") { onOpen(Overlay.Stats) }
                MeRow(Icons.Default.EditNote, "笔记与书签", "查看所有划线、想法和书签", showDivider = false) { onOpen(Overlay.Notes) }
            }

            AppSectionTitle("偏好与数据")
            AppSectionCard {
                MeRow(Icons.Default.Settings, "设置", "外观、阅读、AI、朗读和存储") { onOpen(Overlay.Settings) }
                MeRow(Icons.Default.TouchApp, "点击区域", "设置左右或上下翻页区域") { onOpen(Overlay.TapZones) }
                MeRow(Icons.Default.Backup, "备份与恢复", "导出或恢复书目、进度和笔记", showDivider = false) { onOpen(Overlay.Backup) }
            }

            AppSectionTitle("关于")
            AppSectionCard {
                MeRow(Icons.Default.Info, "关于与开源许可", "BookNext Reader ${BuildConfig.VERSION_NAME}") { onOpen(Overlay.Licenses) }
                MeRow(Icons.Default.SystemUpdate, "检查更新", "当前版本 ${BuildConfig.VERSION_NAME}", showDivider = false) {
                    Updater.check(ctx, manual = true)
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
fun MeRow(
    icon: ImageVector,
    title: String,
    sub: String? = null,
    showDivider: Boolean = true,
    onClick: () -> Unit,
) {
    AppListRow(
        icon = icon,
        title = title,
        subtitle = sub,
        onClick = onClick,
        showDivider = showDivider,
    )
}
