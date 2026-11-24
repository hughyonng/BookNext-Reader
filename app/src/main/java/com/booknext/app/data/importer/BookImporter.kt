package com.booknext.app.data.importer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.booknext.app.data.local.db.BookDao
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.data.service.CoverService
import com.booknext.app.util.BookFormat
import com.booknext.app.util.BookName
import com.booknext.app.util.MobiBook
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

/** 打开某本书的请求（nonce 让同一本书连着打开两次也能生效） */
data class OpenBookRequest(val bookId: String, val nonce: Long = System.nanoTime())

/**
 * 把一本书导入本地书库：
 * 1. 边复制到 App 私有目录（files/local_books/）边算 SHA-256（content:// 的读取权限只在这次打开期间有效，所以必须复制）
 * 2. 按文件头判断真实格式
 * 3. 书库里已经有同一个文件（SHA-256 相同）就不重复导入，直接用已有的那本（阅读进度接着上次）
 * 4. 书名 / 作者：BookNext Cloud 传来的 → 书里自带的 → 文件名；再提取封面，写进数据库
 */
@Singleton
class BookImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val bookDao: BookDao,
    private val coverService: CoverService,
) {
    sealed class Result {
        abstract val bookId: String?

        data class Imported(override val bookId: String, val title: String) : Result()
        data class Existing(override val bookId: String, val title: String) : Result()
        data class Failed(val message: String) : Result() {
            override val bookId: String? get() = null
        }
    }

    private val booksDir: File get() = File(context.filesDir, "local_books").apply { mkdirs() }

    // ── 「用其他应用打开」的后台队列 ────────────────────────────────
    // 导入放在 App 级别的协程里跑，不跟界面走：导入途中转屏、界面重建都不会中断，
    // 新界面起来后照样能拿到「打开这本书」的请求。
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private val _openRequest = MutableStateFlow<OpenBookRequest?>(null)
    val openRequest: StateFlow<OpenBookRequest?> = _openRequest
    fun consumeOpenRequest() { _openRequest.value = null }
    /** 列出一个文件夹（SAF 目录）里所有支持格式的书，最多往下找 3 层 */
    fun listTree(tree: Uri): List<Uri> {
        val out = ArrayList<Uri>()
        val exts = setOf("epub", "pdf", "txt", "mobi", "azw3", "azw", "docx", "md", "html", "htm")
        val resolver = context.contentResolver
        fun walk(docId: String, depth: Int) {
            val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            resolver.query(children, arrayOf(
                android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,
            ), null, null, null)?.use { c ->
                while (c.moveToNext() && out.size < 500) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: ""
                    val mime = c.getString(2) ?: ""
                    if (mime == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth < 3) walk(id, depth + 1)
                    } else if (name.substringAfterLast('.', "").lowercase() in exts) {
                        out += android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    }
                }
            }
        }
        try { walk(android.provider.DocumentsContract.getTreeDocumentId(tree), 0) } catch (e: Exception) {
            android.util.Log.w("BookImporter", "扫描文件夹失败: ${e.message}")
        }
        return out
    }

    /** 桌面快捷方式 / 小部件「继续阅读」：直接打开这本书 */
    fun requestOpen(bookId: String) { _openRequest.value = OpenBookRequest(bookId) }

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    fun consumeMessage() { _message.value = null }

    /** 外部打开的书：导入后只有一本就直接打开，多本只提示数量 */
    fun enqueue(uris: List<Uri>, debugFile: File?, title: String?, author: String?) {
        val single = uris.size + (if (debugFile != null) 1 else 0) == 1
        android.util.Log.i("BookImporter", "收到打开请求：${uris.size} 个文件，测试文件=${debugFile?.name}")
        _busy.value = true
        scope.launch {
            val results = mutableListOf<Result>()
            try {
                if (debugFile != null) {
                    results += if (debugFile.exists()) importFile(debugFile, title, author)
                    else Result.Failed("测试文件不存在：${debugFile.name}")
                }
                for (u in uris) {
                    results += importUri(u, if (single) title else null, if (single) author else null)
                }
            } finally {
                _busy.value = false
            }
            results.forEach { android.util.Log.i("BookImporter", "导入结果：$it") }
            val opened = results.mapNotNull { it.bookId }
            val failed = results.filterIsInstance<Result.Failed>()
            if (single) {
                when (val r = results.firstOrNull()) {
                    is Result.Existing -> _message.value = "这本书已在书架上，接着上次的进度读"
                    is Result.Failed -> _message.value = r.message
                    else -> Unit
                }
                opened.firstOrNull()?.let { _openRequest.value = OpenBookRequest(it) }
            } else {
                _message.value = buildString {
                    append("已加入书架 ${opened.size} 本")
                    if (failed.isNotEmpty()) append("，${failed.size} 本失败：${failed.first().message}")
                }
            }
        }
    }

    suspend fun importUri(uri: Uri, title: String? = null, author: String? = null): Result =
        withContext(Dispatchers.IO) {
            val name = displayName(uri)
                ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: "book"
            importStream(name, title, author) { context.contentResolver.openInputStream(uri) }
        }

    suspend fun importFile(file: File, title: String? = null, author: String? = null): Result =
        withContext(Dispatchers.IO) {
            importStream(file.name, title, author) { file.inputStream() }
        }

    private suspend fun importStream(
        name: String,
        hintTitle: String?,
        hintAuthor: String?,
        open: () -> InputStream?,
    ): Result {
        val tmp = File(booksDir, ".import-${System.nanoTime()}.part")
        try {
            val md = MessageDigest.getInstance("SHA-256")
            var size = 0L
            val input = try { open() } catch (_: Exception) { null }
                ?: return Result.Failed("无法读取这个文件")
            input.use { inp ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)
                        size += n
                    }
                }
            }
            if (size == 0L) return Result.Failed("文件是空的：$name")
            val format = BookFormat.detect(name, tmp) ?: return Result.Failed("不支持这种文件：$name")
            val sha = md.digest().joinToString("") { "%02x".format(it) }
            val key = sha.take(16)
            val bookId = "local_$key"
            val dest = File(booksDir, "$key.$format")

            val existing = bookDao.getBySha(sha) ?: bookDao.getById(bookId)
            if (existing != null) {
                val path = existing.filePath
                if (!path.isNullOrBlank() && File(path).exists()) {
                    if (existing.sha256 == null) bookDao.upsert(existing.copy(sha256 = sha))
                    return Result.Existing(existing.bookId, existing.title)
                }
                // 记录还在但文件不见了：把文件补回去，进度、批注都保留
                moveInto(tmp, dest)
                bookDao.upsert(
                    existing.copy(
                        filePath = dest.absolutePath, fileSize = size, isDownloaded = true,
                        sha256 = sha, format = format,
                    )
                )
                return Result.Existing(existing.bookId, existing.title)
            }

            moveInto(tmp, dest)
            val (title, author) = resolveMeta(dest, format, name, hintTitle, hintAuthor)
            var coverPath: String? = null
            try {
                val bytes = coverService.extractCoverFromFile(dest.absolutePath, format)
                if (bytes != null && bytes.isNotEmpty()) coverPath = coverService.saveCoverBytes(bookId, bytes)
            } catch (e: Exception) {
                android.util.Log.w("BookImporter", "提取封面失败: ${e.message}")
            }
            val now = System.currentTimeMillis()
            bookDao.upsert(
                BookEntity(
                    bookId = bookId, title = title, author = author, format = format,
                    coverPath = coverPath, filePath = dest.absolutePath, fileSize = size,
                    uploadTime = now, isDownloaded = true, hasCover = coverPath != null,
                    lastReadTime = now, sha256 = sha,
                )
            )
            return Result.Imported(bookId, title)
        } catch (e: Exception) {
            android.util.Log.w("BookImporter", "导入失败", e)
            return Result.Failed("导入失败：${e.message ?: e.javaClass.simpleName}")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun moveInto(tmp: File, dest: File) {
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
    }

    private fun resolveMeta(
        file: File, format: String, fileName: String, hintTitle: String?, hintAuthor: String?,
    ): Pair<String, String> {
        val (fnTitle, fnAuthor) = BookName.parse(fileName)
        var title = hintTitle?.trim()?.takeIf { it.isNotEmpty() }
        var author = hintAuthor?.trim()?.takeIf { it.isNotEmpty() }
        if (title == null || author == null) {
            val meta: Pair<String?, String?>? = when (format) {
                "epub" -> readEpubMeta(file)
                "mobi", "azw3", "azw" -> MobiBook.readMeta(file)
                else -> null
            }
            if (title == null) title = BookName.cleanMetaTitle(meta?.first, fileName)
            if (author == null) author = BookName.cleanMetaAuthor(meta?.second)
        }
        val finalTitle = title ?: fnTitle.ifBlank { fileName.substringBeforeLast('.') }
        return finalTitle to (author ?: fnAuthor)
    }

    /** EPUB 的书名、作者：container.xml → OPF 里的 dc:title / dc:creator */
    private fun readEpubMeta(file: File): Pair<String?, String?>? = try {
        ZipFile(file).use { z ->
            val container = z.getEntry("META-INF/container.xml")?.let { e ->
                z.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) }
            } ?: return null
            val opfPath = Regex("full-path\\s*=\\s*\"([^\"]+)\"").find(container)?.groupValues?.get(1) ?: return null
            val opf = z.getEntry(opfPath)?.let { e ->
                z.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) }
            } ?: return null
            fun tag(name: String) = Regex("<(?:dc:)?$name\\b[^>]*>(.*?)</(?:dc:)?$name>", RegexOption.DOT_MATCHES_ALL)
                .find(opf)?.groupValues?.get(1)
                ?.replace(Regex("<[^>]+>"), "")
                ?.let { com.booknext.app.util.HtmlToXhtml.decodeEntities(it) }
                ?.trim()?.takeIf { it.isNotEmpty() }
            tag("title") to tag("creator")
        }
    } catch (_: Exception) {
        null
    }

    private fun displayName(uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    } catch (_: Exception) {
        null
    }
}
