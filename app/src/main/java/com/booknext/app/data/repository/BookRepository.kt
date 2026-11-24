package com.booknext.app.data.repository

import android.content.Context
import android.net.Uri
import com.booknext.app.data.local.db.BookDao
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.data.service.BookFileService
import com.booknext.app.data.service.CoverService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class PreparedBook(
    val book: BookEntity,
    val file: File,
    val format: String,
)

/** 本地书库：书都存在手机上（App 私有目录 files/local_books/），不再连接任何服务器 */
@Singleton
class BookRepository @Inject constructor(
    private val bookDao: BookDao,
    private val bookFileService: BookFileService,
    private val coverService: CoverService,
    @ApplicationContext private val context: Context,
) {
    // ── Observables ────────────────────────────────────
    fun observeAll(): Flow<List<BookEntity>> = bookDao.observeAll()
    fun observeRecentlyRead(): Flow<List<BookEntity>> = bookDao.observeRecentlyRead()
    fun observeFinished(): Flow<List<BookEntity>> = bookDao.observeFinished()
    fun search(query: String): Flow<List<BookEntity>> = bookDao.search(query)
    fun observeByCategory(cat: String): Flow<List<BookEntity>> = bookDao.observeByCategory(cat)

    // ── Single CRUD ────────────────────────────────────
    suspend fun getById(id: String): BookEntity? = bookDao.getById(id)
    suspend fun upsert(book: BookEntity) = bookDao.upsert(book)
    suspend fun deleteById(bookId: String) = bookDao.deleteById(bookId)
    suspend fun toggleFavorite(bookId: String) = bookDao.toggleFavorite(bookId)
    suspend fun updateCategory(bookId: String, category: String) = bookDao.updateCategory(bookId, category)
    suspend fun getByCategory(category: String): List<BookEntity> = bookDao.getByCategory(category)
    suspend fun updateCoverPath(bookId: String, path: String) = bookDao.updateCoverPath(bookId, path)

    /** 删除书：数据库记录 + App 私有目录里的书文件和封面（批注保留在批注表里，不影响别的书） */
    suspend fun deleteBook(bookId: String) = withContext(Dispatchers.IO) {
        val entity = bookDao.getById(bookId)
        val privateRoot = context.filesDir.canonicalPath
        entity?.filePath?.let { path ->
            val f = File(path)
            if (f.exists() && f.canonicalPath.startsWith(privateRoot)) f.delete()
        }
        entity?.coverPath?.let { path ->
            val f = if (File(path).isAbsolute) File(path) else File(context.filesDir, path)
            if (f.exists() && f.canonicalPath.startsWith(privateRoot)) f.delete()
        }
        bookDao.deleteById(bookId)
    }

    // ── Progress ───────────────────────────────────────
    suspend fun updateProgress(id: String, progress: String, percent: Float, time: Long) =
        bookDao.updateProgress(id, progress, percent, time)
    suspend fun updateProgressNumeric(bookId: String, progress: String, time: Long) =
        bookDao.updateProgressNumeric(bookId, progress, time)
    suspend fun updateLastReadAt(bookId: String, ts: Long) = bookDao.updateLastReadAt(bookId, ts)
    suspend fun addReadingTime(bookId: String, seconds: Long) = bookDao.addReadingTime(bookId, seconds)
    suspend fun getTotalReadingSeconds(): Long? = bookDao.getTotalReadingSeconds()

    // ── 打开书（只读本地文件，必要时在本地转换格式） ────
    suspend fun loadBook(bookId: String): PreparedBook = withContext(Dispatchers.IO) {
        val entity = bookDao.getById(bookId)
            ?: throw IllegalStateException("书籍信息不存在")
        val path = entity.filePath
        if (path.isNullOrBlank() || !File(path).exists()) {
            throw IllegalStateException("找不到这本书的文件，请重新导入（可以在 BookNext Cloud 里选「用 BookNext 打开」）")
        }
        prepareFile(entity, File(path))
    }

    suspend fun prepareFile(entity: BookEntity, file: File): PreparedBook {
        bookDao.updateLastReadAt(entity.bookId, System.currentTimeMillis())
        val format = resolveFormat(entity, file) ?: return PreparedBook(entity, file, entity.format)
        return PreparedBook(entity, format.first, format.second)
    }

    private fun resolveFormat(entity: BookEntity, file: File): Pair<File, String>? {
        return when (entity.format.lowercase()) {
            "mobi", "azw3", "azw" ->
                throw IllegalStateException("暂时还不能直接打开 MOBI / AZW3，本地转换功能会在后续版本加入")
            "doc", "docx" -> {
                val extracted = bookFileService.convertDocToTxt(file)
                (extracted ?: file) to "txt"
            }
            "txt" -> {
                val epubFile = bookFileService.convertTxtToEpub(
                    txtFile = file, bookId = entity.bookId,
                    title = entity.title.ifEmpty { file.nameWithoutExtension },
                )
                if (epubFile != null) epubFile to "epub" else file to "txt"
            }
            else -> null
        }
    }

    // ── Covers ─────────────────────────────────────────
    suspend fun saveCoverFromUri(bookId: String, uri: Uri) = withContext(Dispatchers.IO) {
        coverService.saveCoverFromUri(bookId, uri)
        bookDao.updateCoverPath(bookId, File(context.filesDir, "covers/$bookId.jpg").absolutePath)
    }

    suspend fun extractCoverFromFile(bookId: String, filePath: String, format: String) = withContext(Dispatchers.IO) {
        val bytes = coverService.extractCoverFromFile(filePath, format)
        if (bytes != null) {
            val path = coverService.saveCoverBytes(bookId, bytes)
            bookDao.updateCoverPath(bookId, path)
        }
    }
}
