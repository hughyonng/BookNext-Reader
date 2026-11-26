package com.booknext.app.pdf.textlayer

import android.content.Context
import android.util.LruCache
import com.booknext.app.pdf.PdfExtract
import com.booknext.app.pdf.ocr.PdfOcr
import com.booknext.app.pdf.reflow.OutlineItem
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File

/**
 * 原版 PDF 阅读页的文字来源：书签目录、每页的文字层（长按选词、划线、搜索、朗读都从这里取）。
 * - 文字版：PDFBox 读 PDF 自带的文字；
 * - 扫描版 / 文字层是乱码（[useOcr] 为 true）：读文字识别的结果，没识别的页返回 null。
 * 所有方法都可能比较慢，要在后台线程调用；用完调 [close]。
 */
class PdfTextSource(
    private val ctx: Context,
    private val file: File,
    private val bookId: String,
) {
    /** 用文字识别的结果代替 PDF 自带的文字 */
    @Volatile var useOcr: Boolean = false
        set(v) { if (field != v) { field = v; synchronized(lock) { cache.evictAll() } } }

    private val lock = Any()
    private var doc: PDDocument? = null
    private val cache = LruCache<Int, PageText>(48)

    private fun open(): PDDocument? = synchronized(lock) {
        if (doc == null) doc = try { PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()) } catch (_: Exception) { null }
        doc
    }

    fun pageCount(): Int = synchronized(lock) { open()?.numberOfPages ?: 0 }

    fun outline(): List<OutlineItem> = synchronized(lock) { open()?.let { PdfExtract.outline(it) } ?: emptyList() }

    /** 第 [i] 页（从 0 开始）的文字层；扫描版还没识别这一页时返回 null */
    fun layer(i: Int): PageText? {
        synchronized(lock) { cache.get(i) }?.let { return it }
        val pt = if (useOcr) PdfOcr.cached(ctx, bookId, i)
        else synchronized(lock) { open()?.let { d -> runCatching { PdfExtract.glyphs(d, i) }.getOrNull() } }
        if (pt != null) synchronized(lock) { cache.put(i, pt) }
        return pt
    }

    /** 第 [i] 页的纯文字（搜索、朗读用） */
    fun text(i: Int): String = layer(i)?.text ?: ""

    /** 抽几页看看有没有文字（判断「能不能搜索 / 朗读」） */
    fun hasText(): Boolean {
        val n = pageCount()
        if (n <= 0) return false
        val sample = listOf(0, n / 3, n / 2, (2 * n) / 3, n - 1).distinct().filter { it in 0 until n }
        return sample.any { text(it).count { c -> !c.isWhitespace() } >= 30 }
    }

    /** 识别结果更新了：丢掉缓存里的这几页（下次重新读） */
    fun invalidate() = synchronized(lock) { cache.evictAll() }

    fun close() = synchronized(lock) {
        try { doc?.close() } catch (_: Exception) {}
        doc = null
        cache.evictAll()
    }
}
