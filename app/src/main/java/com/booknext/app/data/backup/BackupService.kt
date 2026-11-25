package com.booknext.app.data.backup

import android.content.Context
import android.net.Uri
import com.booknext.app.data.local.db.AnnotationDao
import com.booknext.app.data.local.db.AnnotationEntity
import com.booknext.app.data.local.db.BookDao
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.data.local.db.ReadingSessionDao
import com.booknext.app.data.local.db.ReadingSessionEntity
import com.booknext.app.data.local.prefs.UiPrefs
import com.booknext.app.ui.reader.HighlightStyles
import com.booknext.app.ui.reader.look.LookStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 备份与恢复（设计文档 §七-6）：一个 zip，里面是
 *   manifest.json（格式版本）、data.json（书目 / 进度 / 书签 / 划线 / 想法 / 分类 / 统计）、
 *   look.json（阅读设置）、fonts/（导入的字体）、books/ 和 covers/（可选：书文件和封面）
 * 不包含 AI 助手的设置和 API Key（SharedPreferences ai_assistant / ai_keys，Key 用本机 Keystore 加密，换机也解不开），
 * 也不包含 AI 结果缓存表 ai_cache。
 */
@Singleton
class BackupService @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val bookDao: BookDao,
    private val annotationDao: AnnotationDao,
    private val sessionDao: ReadingSessionDao,
    private val uiPrefs: UiPrefs,
    private val lookStore: LookStore,
) {
    companion object {
        const val FORMAT = 1
    }

    data class Summary(val books: Int, val notes: Int, val files: Int)

    suspend fun export(uri: Uri, withBooks: Boolean): Summary = withContext(Dispatchers.IO) {
        val books = bookDao.getAll()
        val anns = annotationDao.getAll()
        val sessions = sessionDao.getAll()
        val data = JSONObject()
        data.put("books", JSONArray(books.map { bookJson(it) }))
        data.put("annotations", JSONArray(anns.map { annJson(it) }))
        data.put("sessions", JSONArray(sessions.map { sesJson(it) }))
        val marks = JSONObject()
        for (b in books) {
            val m = uiPrefs.observeBookmarks(b.bookId).first()
            if (m.isNotEmpty()) marks.put(b.bookId, JSONArray(m))
        }
        data.put("bookmarks", marks)
        data.put("folders", JSONArray(uiPrefs.emptyFolders.first().toList()))
        var files = 0
        ctx.contentResolver.openOutputStream(uri)?.use { os ->
            ZipOutputStream(os.buffered()).use { z ->
                fun put(name: String, bytes: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() }
                put("manifest.json", JSONObject().put("app", "BookNext").put("format", FORMAT)
                    .put("created", System.currentTimeMillis()).put("withBooks", withBooks).toString(2).toByteArray())
                put("data.json", data.toString().toByteArray())
                put("look.json", lookStore.exportAll().toString().toByteArray())
                File(ctx.filesDir, "fonts").listFiles()?.filter { it.isFile }?.forEach { put("fonts/${it.name}", it.readBytes()); files++ }
                if (withBooks) {
                    for (b in books) {
                        b.filePath?.let { File(it) }?.takeIf { it.exists() }?.let { f ->
                            z.putNextEntry(ZipEntry("books/${f.name}")); f.inputStream().use { it.copyTo(z) }; z.closeEntry(); files++
                        }
                        b.coverPath?.let { File(it) }?.takeIf { it.exists() }?.let { f -> put("covers/${f.name}", f.readBytes()) }
                    }
                }
            }
        } ?: throw IllegalStateException("无法写入所选位置")
        Summary(books.size, anns.size, files)
    }

    /** [overwrite] = true：先清空现有书目和笔记再导入；false：合并（同一本书保留读得更新的那份） */
    suspend fun import(uri: Uri, overwrite: Boolean): Summary = withContext(Dispatchers.IO) {
        var manifest: JSONObject? = null
        var data: JSONObject? = null
        var look: JSONObject? = null
        val bookDir = File(ctx.filesDir, "local_books").apply { mkdirs() }
        val coverDir = File(ctx.filesDir, "covers").apply { mkdirs() }
        val fontDir = File(ctx.filesDir, "fonts").apply { mkdirs() }
        val restored = HashMap<String, File>()
        var files = 0
        ctx.contentResolver.openInputStream(uri)?.use { ins ->
            ZipInputStream(ins.buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val name = e.name
                    if (name.contains("..")) continue
                    when {
                        name == "manifest.json" -> manifest = JSONObject(z.readBytes().toString(Charsets.UTF_8))
                        name == "data.json" -> data = JSONObject(z.readBytes().toString(Charsets.UTF_8))
                        name == "look.json" -> look = JSONObject(z.readBytes().toString(Charsets.UTF_8))
                        name.startsWith("fonts/") -> { File(fontDir, File(name).name).outputStream().use { z.copyTo(it) }; files++ }
                        name.startsWith("books/") -> {
                            val f = File(bookDir, File(name).name)
                            f.outputStream().use { z.copyTo(it) }
                            restored[f.name] = f; files++
                        }
                        name.startsWith("covers/") -> File(coverDir, File(name).name).outputStream().use { z.copyTo(it) }
                    }
                }
            }
        } ?: throw IllegalStateException("无法读取所选文件")
        val m = manifest ?: throw IllegalStateException("这不是 BookNext 的备份文件")
        if (m.optString("app") != "BookNext") throw IllegalStateException("这不是 BookNext 的备份文件")
        if (m.optInt("format") > FORMAT) throw IllegalStateException("备份来自更新版本的 BookNext，请先升级 App")
        val d = data ?: throw IllegalStateException("备份里缺少数据")

        if (overwrite) {
            annotationDao.deleteAll(); sessionDao.deleteAll(); bookDao.deleteAll()
        }
        val existing = bookDao.getAll().associateBy { it.bookId }
        var nBooks = 0
        val ba = d.optJSONArray("books") ?: JSONArray()
        for (i in 0 until ba.length()) {
            var b = bookFrom(ba.getJSONObject(i))
            // 书文件：优先用备份里带的，否则用手机上原来的；都没有就跳过（避免书架上出现打不开的书）
            val fileName = b.filePath?.let { File(it).name }
            val file = fileName?.let { restored[it] } ?: b.filePath?.let { File(it) }?.takeIf { it.exists() }
                ?: existing[b.bookId]?.filePath?.let { File(it) }?.takeIf { it.exists() }
            if (file == null) continue
            val cover = b.coverPath?.let { File(coverDir, File(it).name) }?.takeIf { it.exists() }
            b = b.copy(filePath = file.absolutePath, coverPath = cover?.absolutePath ?: existing[b.bookId]?.coverPath)
            val old = existing[b.bookId]
            if (old == null || overwrite || b.lastReadAt >= old.lastReadAt) { bookDao.upsert(b); nBooks++ }
        }
        val aa = d.optJSONArray("annotations") ?: JSONArray()
        for (i in 0 until aa.length()) annotationDao.upsert(annFrom(aa.getJSONObject(i)))
        val sa = d.optJSONArray("sessions") ?: JSONArray()
        for (i in 0 until sa.length()) sessionDao.insert(sesFrom(sa.getJSONObject(i)))
        d.optJSONObject("bookmarks")?.let { mk ->
            mk.keys().forEach { id ->
                val arr = mk.getJSONArray(id)
                val list = (0 until arr.length()).map { arr.getInt(it) }
                val cur = if (overwrite) emptyList() else uiPrefs.observeBookmarks(id).first()
                uiPrefs.saveBookmarks(id, (cur + list).distinct())
            }
        }
        d.optJSONArray("folders")?.let { f -> for (i in 0 until f.length()) uiPrefs.addEmptyFolder(f.getString(i)) }
        look?.let { lookStore.importAll(it, overwrite) }
        Summary(nBooks, aa.length(), files)
    }

    /** 笔记导出为 Markdown（按书，含时间和划线类型），返回条数 */
    suspend fun exportNotesMarkdown(uri: Uri): Int = withContext(Dispatchers.IO) {
        val books = bookDao.getAll().associateBy { it.bookId }
        val anns = annotationDao.getAll().groupBy { it.bookId }
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
        val sb = StringBuilder("# BookNext 笔记\n\n导出时间：${fmt.format(Date())}\n\n")
        var n = 0
        for ((id, list) in anns) {
            val b = books[id]
            sb.append("## ").append(b?.title ?: "（已删除的书）").append('\n')
            if (!b?.author.isNullOrBlank()) sb.append("\n作者：").append(b?.author).append('\n')
            sb.append('\n')
            for (a in list.sortedBy { it.createdAt }) {
                if (a.selectedText.isNotBlank()) sb.append("> ").append(a.selectedText.replace("\n", "\n> ")).append("\n\n")
                if (a.note.isNotBlank()) sb.append(HighlightStyles.noteLabel(a)).append("：").append(a.note).append("\n\n")
                sb.append("— ").append(HighlightStyles.of(a).label).append(" · ").append(fmt.format(Date(a.createdAt))).append("\n\n")
                n++
            }
        }
        ctx.contentResolver.openOutputStream(uri)?.use { it.write(sb.toString().toByteArray()) } ?: throw IllegalStateException("无法写入所选位置")
        n
    }

    // ── JSON ──
    private fun bookJson(b: BookEntity) = JSONObject().apply {
        put("bookId", b.bookId); put("title", b.title); put("author", b.author); put("format", b.format)
        put("coverPath", b.coverPath ?: ""); put("filePath", b.filePath ?: ""); put("fileSize", b.fileSize)
        put("uploadTime", b.uploadTime); put("category", b.category); put("progress", b.progress)
        put("readingPercent", b.readingPercent.toDouble()); put("lastReadTime", b.lastReadTime); put("isFinished", b.isFinished)
        put("isFavorite", b.isFavorite); put("hasCover", b.hasCover); put("pageCount", b.pageCount ?: -1)
        put("lastReadAt", b.lastReadAt); put("totalReadingSeconds", b.totalReadingSeconds); put("sha256", b.sha256 ?: "")
    }

    private fun bookFrom(o: JSONObject) = BookEntity(
        bookId = o.getString("bookId"), title = o.optString("title"), author = o.optString("author"), format = o.optString("format"),
        coverPath = o.optString("coverPath").ifBlank { null }, filePath = o.optString("filePath").ifBlank { null },
        fileSize = o.optLong("fileSize"), uploadTime = o.optLong("uploadTime"), category = o.optString("category"),
        isDownloaded = true, progress = o.optString("progress"), readingPercent = o.optDouble("readingPercent", 0.0).toFloat(),
        lastReadTime = o.optLong("lastReadTime"), isFinished = o.optBoolean("isFinished"), isFavorite = o.optBoolean("isFavorite"),
        hasCover = o.optBoolean("hasCover"), pageCount = o.optInt("pageCount", -1).takeIf { it >= 0 },
        lastReadAt = o.optLong("lastReadAt"), totalReadingSeconds = o.optLong("totalReadingSeconds"),
        sha256 = o.optString("sha256").ifBlank { null },
    )

    private fun annJson(a: AnnotationEntity) = JSONObject().apply {
        put("id", a.id); put("bookId", a.bookId); put("locatorJson", a.locatorJson); put("type", a.type); put("color", a.color)
        put("note", a.note); put("selectedText", a.selectedText); put("createdAt", a.createdAt); put("source", a.source)
    }

    private fun annFrom(o: JSONObject) = AnnotationEntity(
        id = o.getString("id"), bookId = o.getString("bookId"), locatorJson = o.optString("locatorJson"), type = o.optString("type"),
        color = o.optInt("color"), note = o.optString("note"), selectedText = o.optString("selectedText"), createdAt = o.optLong("createdAt"),
        source = o.optString("source"),
    )

    private fun sesJson(s: ReadingSessionEntity) = JSONObject().apply {
        put("id", s.id); put("bookId", s.bookId); put("startTime", s.startTime); put("durationSeconds", s.durationSeconds)
        put("progressPercent", s.progressPercent.toDouble()); put("wordsPerMinute", s.wordsPerMinute); put("charsRead", s.charsRead)
    }

    private fun sesFrom(o: JSONObject) = ReadingSessionEntity(
        id = o.getString("id"), bookId = o.getString("bookId"), startTime = o.optLong("startTime"),
        durationSeconds = o.optLong("durationSeconds"), progressPercent = o.optDouble("progressPercent", 0.0).toFloat(),
        wordsPerMinute = o.optInt("wordsPerMinute"), charsRead = o.optLong("charsRead"),
    )
}
