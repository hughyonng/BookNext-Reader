package com.booknext.app.ui.bookshelf

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.ui.common.AppUi
import java.io.File

enum class SortOrder { TITLE, AUTHOR, UPLOAD_TIME, LAST_READ }
enum class LayoutMode { GRID_3, GRID_4, LIST }


// ── Book components ──────────────────────────────────────


@Composable
fun BookSpinePlaceholder(book: BookEntity, compact: Boolean) {
    val baseColor = when (book.format.lowercase()) {
        "epub" -> Color(0xFF1565C0); "pdf" -> Color(0xFFC62828)
        "txt" -> Color(0xFF2E7D32); "mobi", "azw3" -> Color(0xFF6A1B9A)
        else -> Color(0xFF37474F)
    }
    val darkColor = baseColor.copy(alpha = 0.85f)

    Box(
        modifier = Modifier.fillMaxSize().background(
            Brush.verticalGradient(colors = listOf(baseColor, darkColor))
        ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp),
        ) {
            Surface(shape = RoundedCornerShape(3.dp), color = Color.White.copy(alpha = 0.2f)) {
                Text(book.format.uppercase(), color = Color.White.copy(alpha = 0.9f),
                    fontSize = if (compact) 8.sp else 9.sp, fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
            }
            Spacer(Modifier.height(if (compact) 6.dp else 10.dp))
            Box(modifier = Modifier.width(if (compact) 20.dp else 26.dp).height(1.dp).background(Color.White.copy(alpha = 0.25f)))
            Spacer(Modifier.height(if (compact) 6.dp else 10.dp))
            Text(book.title.take(1), color = Color.White.copy(alpha = 0.5f),
                fontSize = if (compact) 22.sp else 34.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
            Spacer(Modifier.height(if (compact) 4.dp else 6.dp))
            Box(modifier = Modifier.width(if (compact) 16.dp else 22.dp).height(1.dp).background(Color.White.copy(alpha = 0.25f)))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ListBookRow(
    book: BookEntity,
    isSelected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
) {
    Row(
        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .clip(RoundedCornerShape(10.dp))
            .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(width = 44.dp, height = 60.dp)) {
            Card(
                modifier = Modifier.fillMaxSize(),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                shape = RoundedCornerShape(6.dp),
            ) {
                if (book.coverPath != null) {
                    AsyncImage(model = File(book.coverPath), contentDescription = book.title,
                        contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    val bg = when (book.format.lowercase()) {
                        "epub" -> Color(0xFF1565C0); "pdf" -> Color(0xFFC62828)
                        "txt" -> Color(0xFF2E7D32); "mobi", "azw3" -> Color(0xFF6A1B9A)
                        else -> Color(0xFF37474F)
                    }
                    Box(Modifier.fillMaxSize().background(bg), contentAlignment = Alignment.Center) {
                        Text(book.format.uppercase(), color = Color.White.copy(alpha = 0.9f),
                            fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(book.title, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface)
            val author = if (book.author.isNotEmpty() && book.author != "未知") book.author else ""
            if (author.isNotEmpty()) {
                Text(author, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (book.readingPercent > 0f) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(progress = { book.readingPercent },
                        modifier = Modifier.height(3.dp).width(60.dp))
                    Text("${(book.readingPercent * 100).toInt()}%", fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (isSelected) {
            Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        }
    }
}

fun formatSize(bytes: Long): String = when {
    bytes > 1024 * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
    bytes > 1024 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("$label：", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, maxLines = 1)
    }
}

// ── Bookshelf page ───────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookshelfScreen(
    onBookClick: (BookEntity) -> Unit,
    onManageCategories: () -> Unit = {},
    onOpenVocab: () -> Unit = {},
    wide: Boolean = false,
    viewModel: BookshelfViewModel = hiltViewModel(),
) {
    val books by viewModel.books.collectAsState()
    val recentBooks by viewModel.recentBooks.collectAsState()
    var showFavoritesOnly by rememberSaveable { mutableStateOf(false) }
    val onFavoritesFilterCleared = { showFavoritesOnly = false }
    val searchQuery by viewModel.searchQuery.collectAsState()
    val selectedFolder by viewModel.selectedFolder.collectAsState()

    val context = LocalContext.current

    var isSearching by remember { mutableStateOf(false) }
    var selectedBooks by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showSortSheet by remember { mutableStateOf(false) }
    var showLayoutPicker by remember { mutableStateOf(false) }
    var sortOrder by remember { mutableStateOf(SortOrder.UPLOAD_TIME) }
    var layoutMode by remember { mutableStateOf(LayoutMode.GRID_3) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showFolderSheet by remember { mutableStateOf(false) }
    var showInfoDialog by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }


    var coverTargetBookId by remember { mutableStateOf<String?>(null) }
    var showCoverPickerDialog by remember { mutableStateOf(false) }
    val coverPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        val bookId = coverTargetBookId ?: return@rememberLauncherForActivityResult
        if (uri != null) viewModel.saveCoverFromUri(bookId, uri)
        coverTargetBookId = null
    }

    val folders by viewModel.folders.collectAsState()
    val localFolders = folders
    val importing by viewModel.importing.collectAsState()
    val importMessage by viewModel.message.collectAsState()
    LaunchedEffect(importMessage) {
        importMessage?.takeIf { it.isNotBlank() }?.let {
            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show()
        }
        if (importMessage != null) viewModel.clearMessage()
    }
    val importFilePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> -> viewModel.importUris(uris) }
    // 「扫描文件夹」：选一个目录（比如 下载），把里面支持的书全部导入（走同一个导入队列，自动去重）
    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? -> if (uri != null) viewModel.importTree(uri) }
    val pendingAction by com.booknext.app.HomeActions.pending.collectAsState()
    LaunchedEffect(pendingAction) {
        if (pendingAction == "import") {
            com.booknext.app.HomeActions.pending.value = null
            importFilePicker.launch(arrayOf("*/*"))
        }
    }

    val displayedBooks = remember(books, sortOrder, showFavoritesOnly, selectedFolder, searchQuery) {
        val filtered = books.filter { book ->
            val matchFav = !showFavoritesOnly || book.isFavorite
            val matchFolder = selectedFolder == null || book.category == selectedFolder
            val matchSearch = searchQuery.isEmpty() ||
                book.title.contains(searchQuery, ignoreCase = true) ||
                book.author.contains(searchQuery, ignoreCase = true)
            matchFav && matchFolder && matchSearch
        }
        when (sortOrder) {
            SortOrder.TITLE -> filtered.sortedBy { it.title }
            SortOrder.AUTHOR -> filtered.sortedBy { it.author }
            SortOrder.UPLOAD_TIME -> filtered.sortedByDescending { it.uploadTime }
            SortOrder.LAST_READ -> filtered.sortedByDescending { it.lastReadAt }
        }
    }

    val columns = when (layoutMode) {
        LayoutMode.GRID_3 -> if (wide) GridCells.Adaptive(120.dp) else GridCells.Fixed(3)
        LayoutMode.GRID_4 -> if (wide) GridCells.Adaptive(100.dp) else GridCells.Fixed(4)
        LayoutMode.LIST -> GridCells.Fixed(1)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    if (isSearching) {
                        OutlinedTextField(
                            value = searchQuery, onValueChange = { viewModel.onSearch(it) },
                            placeholder = { Text("搜索书名、作者…") }, modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                unfocusedBorderColor = Color.Transparent, focusedBorderColor = Color.Transparent,
                            ),
                        )
                    } else if (showFavoritesOnly) {
                        Text("我的收藏", maxLines = 1)
                    } else if (selectedBooks.isNotEmpty()) {
                        Text("已选 ${selectedBooks.size} 本")
                    } else {
                        Text("书架", maxLines = 1, style = MaterialTheme.typography.headlineLarge)
                    }
                },
                navigationIcon = {
                    when {
                        showFavoritesOnly -> IconButton(onClick = onFavoritesFilterCleared) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回全部书籍")
                        }
                        isSearching -> IconButton(onClick = { isSearching = false; viewModel.onSearch("") }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "关闭搜索")
                        }
                        selectedBooks.isNotEmpty() -> IconButton(onClick = { selectedBooks = emptySet() }) {
                            Icon(Icons.Default.Close, "取消选择")
                        }
                        else -> {}
                    }
                },
                actions = {
                    if (selectedBooks.isNotEmpty()) {
                        IconButton(onClick = { selectedBooks.forEach { viewModel.toggleFavorite(it) } }) {
                            Icon(Icons.Default.Star, "收藏")
                        }
                        IconButton(onClick = { showFolderSheet = true }) {
                            Icon(Icons.Default.FolderOpen, "添加到分组")
                        }
                        IconButton(onClick = { showDeleteConfirm = true }) {
                            Icon(Icons.Default.Delete, "删除", tint = MaterialTheme.colorScheme.error)
                        }
                        var showMultiMenu by remember { mutableStateOf(false) }
                        IconButton(onClick = { showMultiMenu = true }) { Icon(Icons.Default.MoreVert, "更多") }
                        DropdownMenu(expanded = showMultiMenu, onDismissRequest = { showMultiMenu = false }) {
                            DropdownMenuItem(text = { Text("书籍信息") },
                                onClick = { showMultiMenu = false; showInfoDialog = true },
                                leadingIcon = { Icon(Icons.Default.Info, null) })
                            if (selectedBooks.size == 1) {
                                DropdownMenuItem(text = { Text("设置封面") }, onClick = {
                                    showMultiMenu = false; coverTargetBookId = selectedBooks.first(); showCoverPickerDialog = true
                                }, leadingIcon = { Icon(Icons.Default.Image, null) })
                            }
                        }
                    } else if (!isSearching) {
                        IconButton(onClick = { isSearching = true }) { Icon(Icons.Default.Search, "搜索") }
                        IconButton(onClick = { showLayoutPicker = true }) {
                            Icon(when (layoutMode) {
                                LayoutMode.GRID_3 -> Icons.Default.GridView
                                LayoutMode.GRID_4 -> Icons.Default.Apps
                                LayoutMode.LIST -> Icons.AutoMirrored.Filled.ViewList
                            }, "布局")
                        }
                        IconButton(onClick = { importFilePicker.launch(arrayOf("*/*")) }) { Icon(Icons.Default.Add, "导入书籍") }
                        IconButton(onClick = { showMenu = true }) { Icon(Icons.Default.MoreVert, "更多") }
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            DropdownMenuItem(text = { Text("排序方式") },
                                onClick = { showMenu = false; showSortSheet = true },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, null) })
                            DropdownMenuItem(text = { Text("导入书籍") }, onClick = {
                                showMenu = false; importFilePicker.launch(arrayOf("*/*"))
                            }, leadingIcon = { Icon(Icons.Default.FileOpen, null) })
                            DropdownMenuItem(text = { Text("扫描文件夹导入") }, onClick = {
                                showMenu = false; folderPicker.launch(null)
                            }, leadingIcon = { Icon(Icons.Default.FolderOpen, null) })
                            DropdownMenuItem(text = { Text("全选") }, onClick = {
                                showMenu = false; selectedBooks = books.map { it.bookId }.toSet()
                            }, leadingIcon = { Icon(Icons.Default.SelectAll, null) })
                        }
                    }
                },
            )
        }
    ) { padding ->
        // ── 分类：全部 / 收藏 / 各分类 / 管理（竖屏是顶部标签，横屏 / 平板是左侧列表） ──
        val tabLabels = remember(localFolders) { listOf("全部", "收藏") + localFolders + listOf("生词本", "管理") }
        val selectedTabIndex = remember(selectedFolder, tabLabels, showFavoritesOnly) {
            when {
                showFavoritesOnly -> 1
                selectedFolder == null -> 0
                else -> tabLabels.indexOf(selectedFolder).coerceAtLeast(0)
            }
        }
        val onCategory: (Int, String) -> Unit = { index, label ->
            when (index) {
                0 -> { showFavoritesOnly = false; viewModel.selectFolder(null) }
                1 -> { showFavoritesOnly = true; viewModel.selectFolder(null) }
                tabLabels.size - 1 -> onManageCategories()
                tabLabels.size - 2 -> onOpenVocab()
                else -> { showFavoritesOnly = false; viewModel.selectFolder(label) }
            }
        }
        val current = recentBooks.firstOrNull()
        val showContinue = current != null && !isSearching && selectedBooks.isEmpty() && books.isNotEmpty()
        val shelfBody: @Composable ColumnScope.() -> Unit = {
            if (importing) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

            // ── 书籍内容 ──
            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    books.isEmpty() && searchQuery.isEmpty() -> {
                        EmptyShelf(
                            onImport = { importFilePicker.launch(arrayOf("*/*")) },
                            onScanFolder = { folderPicker.launch(null) },
                        )
                    }
                    displayedBooks.isEmpty() -> {
                        Text(
                            if (showFavoritesOnly) "还没有收藏的书籍"
                            else if (searchQuery.isNotEmpty()) "未找到匹配的书籍"
                            else "书架还是空的\n点右上角 + 导入书籍，或在 BookNext Cloud 里选「用 BookNext Reader 打开」",
                            modifier = Modifier.align(Alignment.Center).padding(horizontal = 40.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            lineHeight = 22.sp,
                        )
                    }
                    else -> {
                        Box(
                            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                        ) {
                            if (layoutMode == LayoutMode.LIST) {
                                LazyColumn(
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    itemsIndexed(displayedBooks) { _, book ->
                                        val isSelected = selectedBooks.contains(book.bookId)
                                        ListBookRow(book = book,
                                            isSelected = isSelected,
                                            onClick = {
                                                if (selectedBooks.isNotEmpty()) {
                                                    selectedBooks = if (isSelected) selectedBooks - book.bookId
                                                    else selectedBooks + book.bookId
                                                } else onBookClick(book)
                                            },
                                            onLongClick = {
                                                selectedBooks = selectedBooks + book.bookId
                                            },
                                        )
                                    }
                                }
                            } else {
                                LazyVerticalGrid(
                                    columns = columns,
                                    contentPadding = PaddingValues(horizontal = AppUi.PagePadding, vertical = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(16.dp),
                                ) {
                                    itemsIndexed(displayedBooks) { _, book ->
                                        val isSelected = selectedBooks.contains(book.bookId)
                                        BookCard(book = book,
                                            isSelected = isSelected,
                                            onClick = {
                                                if (selectedBooks.isNotEmpty()) {
                                                    selectedBooks = if (isSelected) selectedBooks - book.bookId
                                                    else selectedBooks + book.bookId
                                                } else onBookClick(book)
                                            },
                                            onLongClick = {
                                                selectedBooks = selectedBooks + book.bookId
                                            },
                                        )
                                    }
                                }
                            }

                        }
                    }
                }

            }
        }
        if (wide) {
            // 横屏 / 平板（宽度 ≥ 600dp）：左边分类列表，右边书（设计文档 §一）
            Row(Modifier.fillMaxSize().padding(padding)) {
                CategoryPane(tabLabels, selectedTabIndex, books.size, onCategory,
                    Modifier.width(200.dp).fillMaxHeight())
                Box(Modifier.width(0.5.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    if (showContinue && current != null) ContinueCard(book = current, onClick = { onBookClick(current) })
                    shelfBody()
                }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(padding)) {
                // ── 继续阅读 ──
                if (showContinue && current != null) ContinueCard(book = current, onClick = { onBookClick(current) })
                ScrollableTabRow(
                    selectedTabIndex = selectedTabIndex,
                    edgePadding = 8.dp, divider = {},
                    containerColor = Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.primary,
                ) {
                    tabLabels.forEachIndexed { index, label ->
                        Tab(
                            selected = selectedTabIndex == index,
                            onClick = { onCategory(index, label) },
                            text = {
                                Text(if (index == 0) "全部 (${books.size})" else label,
                                    maxLines = 1, fontSize = 13.sp,
                                    fontWeight = if (selectedTabIndex == index) FontWeight.SemiBold else FontWeight.Normal)
                            },
                        )
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                shelfBody()
            }
        }
    }

    // ── Dialogs ────────────────────────────────────────────

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除书籍") },
            text = { Text("确认删除选中的 ${selectedBooks.size} 本书籍？此操作不可恢复。") },
            confirmButton = {
                TextButton(onClick = { selectedBooks.forEach { viewModel.deleteBook(it) }; selectedBooks = emptySet(); showDeleteConfirm = false }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("取消") } },
        )
    }

    if (showInfoDialog && selectedBooks.size == 1) {
        val book = books.find { it.bookId == selectedBooks.first() }
        if (book != null) {
            AlertDialog(
                onDismissRequest = { showInfoDialog = false },
                title = { Text(book.title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        InfoRow("书号", book.bookId); InfoRow("作者", book.author)
                        InfoRow("格式", book.format.uppercase()); InfoRow("大小", formatSize(book.fileSize))
                        InfoRow("分类", book.category.ifEmpty { "未分类" })
                        InfoRow("进度", if (book.readingPercent > 0) "${(book.readingPercent * 100).toInt()}%" else "—")
                        InfoRow("收藏", if (book.isFavorite) "是" else "否")
                    }
                },
                confirmButton = { TextButton(onClick = { showInfoDialog = false }) { Text("关闭") } },
            )
        }
    }

    if (showFolderSheet && selectedBooks.isNotEmpty()) {
        ModalBottomSheet(onDismissRequest = { showFolderSheet = false }) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("添加到分组", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 12.dp))
                if (folders.isEmpty()) {
                    Text("暂无分组，请先在分类页创建", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 24.dp))
                } else {
                    folders.forEach { folder ->
                        Row(modifier = Modifier.fillMaxWidth().clickable {
                            selectedBooks.forEach { viewModel.addBookToFolder(it, folder) }
                            selectedBooks = emptySet(); showFolderSheet = false
                        }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary); Text(folder, style = MaterialTheme.typography.bodyLarge)
                        }
                        HorizontalDivider()
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (showSortSheet) {
        ModalBottomSheet(onDismissRequest = { showSortSheet = false }) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("排序方式", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
                Text("排序", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                listOf(SortOrder.UPLOAD_TIME to "添加时间", SortOrder.LAST_READ to "最近阅读", SortOrder.TITLE to "书名", SortOrder.AUTHOR to "作者")
                    .forEach { (order, label) ->
                        Row(modifier = Modifier.fillMaxWidth().clickable { sortOrder = order; showSortSheet = false }.padding(vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(label, style = MaterialTheme.typography.bodyLarge)
                            if (sortOrder == order) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
                        }
                        HorizontalDivider()
                    }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (showLayoutPicker) {
        ModalBottomSheet(onDismissRequest = { showLayoutPicker = false }) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("显示布局", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
                Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf(LayoutMode.LIST to Pair(Icons.AutoMirrored.Filled.ViewList, "列表"),
                        LayoutMode.GRID_3 to Pair(Icons.Default.GridView, "3列"),
                        LayoutMode.GRID_4 to Pair(Icons.Default.Apps, "4列"))
                        .forEach { (mode, pair) ->
                            val (icon, label) = pair; val selected = layoutMode == mode
                            Column(modifier = Modifier.weight(1f).clip(MaterialTheme.shapes.medium)
                                .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                                .clickable { layoutMode = mode; showLayoutPicker = false }.padding(vertical = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(icon, null, tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(label, fontSize = 12.sp, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (showCoverPickerDialog) {
        val book = coverTargetBookId?.let { id -> books.find { it.bookId == id } }
        AlertDialog(
            onDismissRequest = { showCoverPickerDialog = false; coverTargetBookId = null },
            title = { Text("设置封面") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(book?.title ?: "", style = MaterialTheme.typography.bodyMedium)
                    HorizontalDivider()
                    TextButton(onClick = { showCoverPickerDialog = false; coverPicker.launch("image/*") }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.Image, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("从相册选择")
                    }
                    if (book?.filePath != null) {
                        TextButton(onClick = {
                            showCoverPickerDialog = false; val id = coverTargetBookId ?: return@TextButton
                            viewModel.extractCoverFromFile(id, book.filePath!!, book.format); coverTargetBookId = null
                        }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Refresh, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("从文件提取封面")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showCoverPickerDialog = false; coverTargetBookId = null }) { Text("取消") } },
        )
    }


}


// ── 继续阅读卡片（按封面取色） ──────────────────────────
@Composable
fun ContinueCard(book: BookEntity, onClick: () -> Unit) {
    val dark = com.booknext.app.ui.common.LocalDarkUi.current
    val accentInt = com.booknext.app.ui.common.BookAccent.accent(book.coverColor, dark)
    val accent = Color(accentInt)
    val container = Color(com.booknext.app.ui.common.BookAccent.container(accentInt, dark))
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(AppUi.CardRadius),
        color = container,
        modifier = Modifier.fillMaxWidth().padding(horizontal = AppUi.PagePadding, vertical = 8.dp)
            .semantics { contentDescription = "继续阅读 ${book.title}" },
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 56.dp, height = 78.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                if (book.coverPath != null) {
                    AsyncImage(model = coverRequest(book), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("继续阅读", style = MaterialTheme.typography.labelMedium, color = accent)
                Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(6.dp))
                val pct = (book.readingPercent * 100).toInt().coerceIn(0, 100)
                Box(
                    Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
                        .background(accent.copy(alpha = 0.18f)),
                ) {
                    Box(
                        Modifier.fillMaxHeight()
                            .fillMaxWidth(book.readingPercent.coerceIn(0f, 1f))
                            .background(accent),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text("已读 $pct%", style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}


/** 封面缩略图：按书 id + 文件修改时间缓存，缩到 360 像素宽 */
@Composable
fun coverRequest(book: BookEntity): coil.request.ImageRequest {
    val ctx = LocalContext.current
    val f = File(book.coverPath ?: "")
    val key = "${book.bookId}_${f.lastModified()}"
    return remember(key) {
        coil.request.ImageRequest.Builder(ctx).data(f).size(360).memoryCacheKey(key).diskCacheKey(key).crossfade(true).build()
    }
}

// ── 空书架 ──────────────────────────────────────────────
@Composable
fun EmptyShelf(onImport: () -> Unit, onScanFolder: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Default.AutoStories, null, modifier = Modifier.size(72.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
        Spacer(Modifier.height(16.dp))
        Text("书架还是空的", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(6.dp))
        Text("支持 EPUB、PDF、TXT、MOBI、AZW3、DOCX、Markdown", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.height(28.dp))
        Button(onClick = onImport, modifier = Modifier.fillMaxWidth(0.8f).height(56.dp), shape = RoundedCornerShape(16.dp)) {
            Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("导入书", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onScanFolder, modifier = Modifier.fillMaxWidth(0.8f).height(52.dp), shape = RoundedCornerShape(16.dp)) {
            Icon(Icons.Default.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text("扫描下载文件夹")
        }
        Spacer(Modifier.height(16.dp))
        Text("也可以在 BookNext Cloud 里选「用 BookNext Reader 打开」", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}


/** 横屏 / 平板书架左侧的分类列表 */
@Composable
private fun CategoryPane(
    labels: List<String>,
    selected: Int,
    total: Int,
    onClick: (Int, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.semantics { contentDescription = "分类列表" },
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        itemsIndexed(labels) { index, label ->
            val sel = index == selected && index != labels.size - 1
            val manage = index == labels.size - 1
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(if (sel) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                    .clickable { onClick(index, label) }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    when (index) { 0 -> Icons.Default.LibraryBooks; 1 -> Icons.Default.Favorite; else -> if (manage) Icons.Default.Settings else Icons.Default.Folder },
                    contentDescription = null, modifier = Modifier.size(18.dp),
                    tint = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    if (index == 0) "全部 ($total)" else label,
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
