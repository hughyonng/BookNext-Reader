package com.booknext.app.data.repository

import android.content.Context
import android.net.Uri
import com.booknext.app.data.local.db.BookDao
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.data.service.BookFileService
import com.booknext.app.data.service.CoverService
import com.booknext.app.util.MobiException
import com.booknext.app.util.MobiToEpub
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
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
    private val knowledgePassageStore: KnowledgePassageStore,
    private val knowledgeSearchIndexer: KnowledgeSearchIndexer,
    private val knowledgeVectorStore: KnowledgeVectorStore,
) {
    // ── Observables ────────────────────────────────────
    fun observeAll(): Flow<List<BookEntity>> = bookDao.observeAll()
    fun observeRecentlyRead(): Flow<List<BookEntity>> = bookDao.observeRecentlyRead()
    fun observeFinished(): Flow<List<BookEntity>> = bookDao.observeFinished()
    fun search(query: String): Flow<List<BookEntity>> = bookDao.search(query)
    fun observeByCategory(cat: String): Flow<List<BookEntity>> = bookDao.observeByCategory(cat)

    /** 最近读的一本（桌面快捷方式「继续阅读」用） */
    suspend fun recentBookId(): String? = bookDao.getAll().filter { it.lastReadAt > 0 }.maxByOrNull { it.lastReadAt }?.bookId

    // ── Single CRUD ────────────────────────────────────
    suspend fun getById(id: String): BookEntity? = bookDao.getById(id)
    suspend fun upsert(book: BookEntity) = bookDao.upsert(book)
    suspend fun deleteById(bookId: String) {
        bookDao.deleteById(bookId)
        deleteKnowledgeIndex(bookId)
    }
    suspend fun toggleFavorite(bookId: String) = bookDao.toggleFavorite(bookId)
    suspend fun setFavorite(bookId: String, favorite: Boolean) = bookDao.setFavorite(bookId, favorite)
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
        File(context.filesDir, "books").listFiles()
            ?.filter { it.name.startsWith("${bookId}_") }
            ?.forEach { it.delete() }
        bookDao.deleteById(bookId)
        deleteKnowledgeIndex(bookId)
    }

    /**
     * 一次性清理：删掉手机上已经没有文件的书（旧版 2.1 从云盘同步来、从没下载过的书目）。
     * 只删书目记录，批注表不动。返回删掉的数量。
     */
    suspend fun removeBooksWithoutFiles(): Int = withContext(Dispatchers.IO) {
        val gone = bookDao.getAll().filter { b ->
            val p = b.filePath
            p.isNullOrBlank() || !File(p).exists()
        }
        gone.forEach {
            bookDao.deleteById(it.bookId)
            deleteKnowledgeIndex(it.bookId)
        }
        gone.size
    }

    private suspend fun deleteKnowledgeIndex(bookId: String) {
        if (bookId.isBlank()) return
        try {
            knowledgePassageStore.deleteBook(bookId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            android.util.Log.w("BookNext", "清理段落检索索引失败：$bookId", e)
        }
        try {
            knowledgeVectorStore.deleteBook(bookId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            android.util.Log.w("BookNext", "清理向量索引失败：$bookId", e)
        }
        knowledgeSearchIndexer.deleteBook(bookId)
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
    suspend fun loadBook(bookId: String): PreparedBook = loadBook(bookId, updateLastRead = true)

    /** 知识库中心按需读取正文时不改动“最近阅读”和上次阅读时间。 */
    suspend fun loadBookForKnowledge(bookId: String): PreparedBook =
        loadBook(bookId, updateLastRead = false)

    private suspend fun loadBook(bookId: String, updateLastRead: Boolean): PreparedBook = withContext(Dispatchers.IO) {
        val entity = bookDao.getById(bookId)
            ?: throw IllegalStateException("书籍信息不存在")
        val path = entity.filePath
        if (path.isNullOrBlank() || !File(path).exists()) {
            throw IllegalStateException("找不到这本书的文件，请重新导入（可以在 BookNext Cloud 里选「用 BookNext Reader 打开」）")
        }
        prepareFile(entity, File(path), updateLastRead)
    }

    suspend fun prepareFile(entity: BookEntity, file: File): PreparedBook =
        prepareFile(entity, file, updateLastRead = true)

    private suspend fun prepareFile(
        entity: BookEntity,
        file: File,
        updateLastRead: Boolean,
    ): PreparedBook {
        if (updateLastRead) bookDao.updateLastReadAt(entity.bookId, System.currentTimeMillis())
        val format = resolveFormat(entity, file) ?: return PreparedBook(entity, file, entity.format)
        return PreparedBook(entity, format.first, format.second)
    }

    private fun resolveFormat(entity: BookEntity, file: File): Pair<File, String>? {
        return when (entity.format.lowercase()) {
            "mobi", "azw3", "azw" -> {
                // 第一次打开时在手机上转成 EPUB 并缓存；转换规则改了就换文件名（_mobi_v1）让旧缓存失效
                val out = File(context.filesDir, "books/${entity.bookId}_mobi_v1.epub")
                if (!(out.exists() && out.length() > 0)) {
                    try {
                        MobiToEpub.convert(file, out, entity.title, entity.author)
                    } catch (e: MobiException) {
                        out.delete()
                        throw IllegalStateException(e.message)
                    } catch (e: Exception) {
                        out.delete()
                        throw IllegalStateException("MOBI 转换失败：${e.message ?: e.javaClass.simpleName}")
                    }
                }
                out to "epub"
            }
            "doc" -> throw IllegalStateException("暂不支持旧版 Word（.doc）文件，请用 Word 另存为 .docx 再导入")
            "docx" -> {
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
    suspend fun updatePercent(bookId: String, percent: Float) = bookDao.updatePercent(bookId, percent)

    /**
     * 书架打开时在后台补齐：没有封面的书生成一张（书名 + 作者），没算过封面色的算一次。
     * 用户自己设置过的封面（hasCover = 1）不会被覆盖。
     */
    suspend fun ensureCovers(books: List<BookEntity>) = withContext(Dispatchers.IO) {
        for (b in books) {
            try {
                var path = b.coverPath
                val missing = path.isNullOrBlank() || !File(path).exists()
                if (missing) {
                    val fromFile = b.filePath?.takeIf { File(it).exists() }?.let { coverService.extractCoverFromFile(it, b.format) }
                    path = if (fromFile != null) {
                        coverService.saveCoverBytes(b.bookId, fromFile).also { bookDao.updateCoverPath(b.bookId, it) }
                    } else {
                        com.booknext.app.data.service.CoverWork.generate(context, b.bookId, b.title, b.author)
                            .also { bookDao.setGeneratedCover(b.bookId, it) }
                    }
                }
                if (missing || b.coverColor == null) {
                    val c = path?.let { com.booknext.app.data.service.CoverWork.color(it) } ?: 0
                    bookDao.updateCoverColor(b.bookId, c)
                }
            } catch (e: Exception) {
                android.util.Log.w("BookRepository", "封面处理失败 ${b.bookId}: ${e.message}")
            }
        }
    }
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
