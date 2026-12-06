package com.booknext.app.ui.recent

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import com.booknext.app.ui.bookshelf.BookshelfViewModel

import java.text.SimpleDateFormat
import java.util.*

private const val MAX_SUMMARY_BOOKS = 5

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecentScreen(
    onBookClick: (String) -> Unit,
    onMenuClick: () -> Unit,
    onNavigateToNotes: () -> Unit = {},
    onNavigateToStats: () -> Unit = {},
    onNavigateToFavorites: () -> Unit = {},
    onNavigateToBookmarks: () -> Unit = {},
    viewModel: BookshelfViewModel = hiltViewModel(),
) {
    val recentBooks by viewModel.recentBooks.collectAsState()
    val context = LocalContext.current
    var showDetail by remember { mutableStateOf(false) }


    if (showDetail) {
        RecentDetailPage(
            books = recentBooks,
            onBookClick = onBookClick,
            onBack = { showDetail = false },
        )
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("最近阅读") },
                navigationIcon = {
                    IconButton(onClick = onMenuClick) {
                        Icon(Icons.Default.Menu, "菜单")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (recentBooks.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                        Text("还没有阅读记录", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("最近阅读", style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = { showDetail = true }) {
                            Text("查看全部")
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, null, modifier = Modifier.size(16.dp))
                        }
                    }
                }

                items(recentBooks.take(MAX_SUMMARY_BOOKS), key = { it.bookId }) { book ->
                    val dateStr = remember(book.lastReadAt) {
                        if (book.lastReadAt > 0)
                            SimpleDateFormat("MM月dd日 HH:mm", Locale.CHINA).format(Date(book.lastReadAt))
                        else ""
                    }
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { onBookClick(book.bookId) },
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Card(
                                modifier = Modifier.size(width = 44.dp, height = 60.dp),
                                elevation = CardDefaults.cardElevation(2.dp),
                            ) {
                                if (book.coverPath != null) {
                                    AsyncImage(
                                        model = coverModel(context, book.coverPath),
                                        contentDescription = null, contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize())
                                } else {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text(book.format.uppercase(), fontSize = 10.sp)
                                    }
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(book.title, maxLines = 1, style = MaterialTheme.typography.bodyMedium)
                                Text(book.author, maxLines = 1, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (dateStr.isNotEmpty()) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(dateStr, style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            FilledTonalButton(onClick = { onBookClick(book.bookId) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                                Text("继续", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(8.dp)) }

            item {
                EntryCard(
                    icon = Icons.Default.Bookmark,
                    title = "我的书签",
                    desc = "阅读时标记的位置，快速跳转",
                    onClick = onNavigateToBookmarks,
                )
            }

            item {
                EntryCard(
                    icon = Icons.Default.Edit,
                    title = "摘抄本",
                    desc = "标注、笔记和高亮记录",
                    onClick = onNavigateToNotes,
                )
            }

            item {
                EntryCard(
                    icon = Icons.Default.Star,
                    title = "我的收藏",
                    desc = "收藏的好书，快速访问",
                    onClick = onNavigateToFavorites,
                )
            }

            item {
                EntryCard(
                    icon = Icons.Default.BarChart,
                    title = "阅读统计",
                    desc = "累计阅读时长、已读书籍等数据",
                    onClick = onNavigateToStats,
                )
            }
        }
    }
}

@Composable
private fun EntryCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    desc: String,
    onClick: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(
            modifier = Modifier.padding(16.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(desc, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForward, null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecentDetailPage(
    books: List<com.booknext.app.data.local.db.BookEntity>,
    onBookClick: (String) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("最近阅读", style = MaterialTheme.typography.headlineLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                }
            )
        }
    ) { padding ->
        if (books.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("还没有阅读记录", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(books, key = { it.bookId }) { book ->
                    val dateStr = remember(book.lastReadAt) {
                        if (book.lastReadAt > 0)
                            SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.CHINA).format(Date(book.lastReadAt))
                        else ""
                    }
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { onBookClick(book.bookId) },
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Card(
                                modifier = Modifier.size(width = 44.dp, height = 60.dp),
                                elevation = CardDefaults.cardElevation(2.dp),
                            ) {
                                if (book.coverPath != null) {
                                    AsyncImage(
                                        model = coverModel(context, book.coverPath),
                                        contentDescription = null, contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize())
                                } else {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text(book.format.uppercase(), fontSize = 10.sp)
                                    }
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(book.title, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                                Text(book.author, maxLines = 1, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (dateStr.isNotEmpty()) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(dateStr, style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 封面路径可能是绝对路径，也可能是相对 App 私有目录的路径（如 covers/xxx.jpg） */
internal fun coverModel(context: android.content.Context, path: String): java.io.File =
    java.io.File(path).let { if (it.isAbsolute) it else java.io.File(context.filesDir, path) }
