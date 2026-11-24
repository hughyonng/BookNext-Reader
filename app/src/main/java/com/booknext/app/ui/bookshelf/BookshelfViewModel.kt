package com.booknext.app.ui.bookshelf

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.data.importer.BookImporter
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.data.local.prefs.UiPrefs
import com.booknext.app.data.repository.BookRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class BookshelfViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val uiPrefs: UiPrefs,
    private val bookImporter: BookImporter,
) : ViewModel() {

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing

    /** 导入结果提示（显示一次后清掉） */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    fun clearMessage() { _message.value = null }

    /** 书架上「导入书籍」选的文件：可以一次选多本 */
    fun importUris(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _importing.value = true
            var added = 0
            var existed = 0
            var failed = 0
            var firstError: String? = null
            for (u in uris) {
                when (val r = bookImporter.importUri(u)) {
                    is BookImporter.Result.Imported -> added++
                    is BookImporter.Result.Existing -> existed++
                    is BookImporter.Result.Failed -> { failed++; if (firstError == null) firstError = r.message }
                }
            }
            _importing.value = false
            _message.value = buildList {
                if (added > 0) add("已导入 $added 本")
                if (existed > 0) add("$existed 本已在书架上")
                if (failed > 0) add("$failed 本失败（${firstError}）")
            }.joinToString("，")
        }
    }

    val books: StateFlow<List<BookEntity>> = bookRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        // 在后台补齐封面（没有的自动生成）和封面取色
        viewModelScope.launch {
            bookRepository.observeAll().collect { list ->
                val todo = list.filter { it.coverColor == null || it.coverPath.isNullOrBlank() }
                if (todo.isNotEmpty()) bookRepository.ensureCovers(todo)
            }
        }
    }

    /** 扫描一个文件夹（系统目录选择器选的），把支持的书全部导入 */
    fun importTree(tree: android.net.Uri) {
        viewModelScope.launch {
            val uris = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { bookImporter.listTree(tree) }
            if (uris.isEmpty()) { _message.value = "这个文件夹里没有找到支持的书"; return@launch }
            importUris(uris)
        }
    }

    private val _selectedFolder = MutableStateFlow<String?>(null)
    val selectedFolder: StateFlow<String?> = _selectedFolder

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    val folders: StateFlow<List<String>> = combine(
        books,
        uiPrefs.emptyFolders,
    ) { books, emptyFolders ->
        val fromBooks = books
            .mapNotNull { it.category.ifEmpty { null } }
            .filter { it != "__ocr__" }
            .toSet()
        (fromBooks + emptyFolders).sorted()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val filteredBooks: StateFlow<List<BookEntity>> = combine(
        books, _selectedFolder, _searchQuery
    ) { books, folder, query ->
        books.filter { book ->
            val matchFolder = folder == null || book.category == folder
            val matchQuery = query.isEmpty() ||
                book.title.contains(query, ignoreCase = true) ||
                book.author.contains(query, ignoreCase = true)
            matchFolder && matchQuery
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentBooks: StateFlow<List<BookEntity>> = bookRepository.observeRecentlyRead()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun selectFolder(folder: String?) { _selectedFolder.value = folder }
    fun onSearch(query: String) { _searchQuery.value = query }

    fun createFolder(name: String) {
        viewModelScope.launch { uiPrefs.addEmptyFolder(name) }
    }

    fun deleteFolder(name: String) {
        viewModelScope.launch {
            val booksInFolder = bookRepository.getByCategory(name)
            booksInFolder.forEach { book ->
                bookRepository.updateCategory(book.bookId, "")
            }
            uiPrefs.removeEmptyFolder(name)
        }
    }

    fun addBookToFolder(bookId: String, folderName: String) {
        viewModelScope.launch {
            bookRepository.updateCategory(bookId, folderName)
        }
    }

    fun deleteBook(bookId: String) {
        viewModelScope.launch {
            bookRepository.deleteBook(bookId)
        }
    }

    fun toggleFavorite(bookId: String) {
        viewModelScope.launch { bookRepository.toggleFavorite(bookId) }
    }

    fun saveCoverFromUri(bookId: String, uri: android.net.Uri) {
        viewModelScope.launch {
            bookRepository.saveCoverFromUri(bookId, uri)
        }
    }

    fun extractCoverFromFile(bookId: String, filePath: String, format: String) {
        viewModelScope.launch {
            bookRepository.extractCoverFromFile(bookId, filePath, format)
        }
    }
}
