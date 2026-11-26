package com.booknext.app.pdf.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.booknext.app.pdf.textlayer.PageText
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.yield
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 扫描版 PDF 的文字识别（在手机上离线进行）。
 *
 * - 用 ML Kit 中文文字识别的**内置模型版**（模型打包在 App 里，不需要谷歌服务，国行手机也能用），能认简繁中文和英文。
 * - App 级的后台队列：离开阅读页也接着识别（App 被系统关掉后，下次打开这本书再点「继续」，已识别的页不会重做）。
 * - 一页一页来：渲染成图片 → 识别 → 存成 `files/ocr/<书 id>/p<页>.json`（[OcrLayer] 的格式）。
 * - 可以暂停 / 继续；进度就是已经识别好的页数。
 */
object PdfOcr {

    /** 一本书的识别进度 */
    data class State(
        val done: Int,
        val total: Int,
        val running: Boolean,
        val error: String? = null,
    ) {
        val complete: Boolean get() = total > 0 && done >= total
    }

    private val _states = MutableStateFlow<Map<String, State>>(emptyMap())
    /** 书 id → 识别进度 */
    val states: StateFlow<Map<String, State>> = _states

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = HashMap<String, Job>()

    /** 送去识别的图片宽度：页面宽（点）的 2.5 倍，限制在 1200～2400 像素（字太小认不准，图太大占内存） */
    internal fun renderWidth(pageWidthPt: Int): Int = (pageWidthPt * 2.5f).toInt().coerceIn(1200, 2400)

    fun dir(ctx: Context, bookId: String): File = File(ctx.filesDir, "ocr/$bookId")
    private fun pageFile(ctx: Context, bookId: String, page: Int) = File(dir(ctx, bookId), "p$page.json")

    /** 某一页的识别结果；还没识别时返回 null */
    fun cached(ctx: Context, bookId: String, page: Int): PageText? =
        runCatching { pageFile(ctx, bookId, page).takeIf { it.exists() }?.readText() }.getOrNull()?.let { OcrLayer.decode(it) }

    /** 已经识别了几页 */
    fun doneCount(ctx: Context, bookId: String, total: Int): Int =
        (0 until total).count { pageFile(ctx, bookId, it).exists() }

    /** 从磁盘读一遍进度（打开书时调用；正在识别时不覆盖） */
    fun refresh(ctx: Context, bookId: String, total: Int): State {
        val cur = _states.value[bookId]
        if (cur?.running == true) return cur
        val s = State(doneCount(ctx, bookId, total), total, running = false, error = cur?.error)
        update(bookId, s)
        return s
    }

    private fun update(bookId: String, s: State) {
        _states.value = _states.value + (bookId to s)
    }

    /** 开始 / 继续识别。已经在识别时什么都不做 */
    fun start(ctx: Context, bookId: String, pdf: File) {
        val app = ctx.applicationContext
        synchronized(jobs) {
            if (jobs[bookId]?.isActive == true) return
            jobs[bookId] = scope.launch { runAll(app, bookId, pdf) }
        }
    }

    /** 暂停（已识别的页保留，下次从没识别的页接着来） */
    fun pause(bookId: String) {
        synchronized(jobs) { jobs.remove(bookId)?.cancel() }
        _states.value[bookId]?.let { update(bookId, it.copy(running = false)) }
    }

    /** 删掉这本书的识别结果 */
    fun clear(ctx: Context, bookId: String) {
        pause(bookId)
        runCatching { dir(ctx, bookId).deleteRecursively() }
        _states.value = _states.value - bookId
    }

    private suspend fun runAll(ctx: Context, bookId: String, pdf: File) {
        var recognizer: TextRecognizer? = null
        try {
            ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { renderer ->
                    val total = renderer.pageCount
                    dir(ctx, bookId).mkdirs()
                    var done = doneCount(ctx, bookId, total)
                    update(bookId, State(done, total, running = true))
                    recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
                    for (i in 0 until total) {
                        currentCoroutineContext().ensureActive()
                        if (pageFile(ctx, bookId, i).exists()) continue
                        val pt = recognizePage(renderer, i, recognizer!!)
                        // 先写临时文件再改名，识别到一半被打断不会留下坏文件
                        val f = pageFile(ctx, bookId, i)
                        val tmp = File(f.path + ".tmp")
                        tmp.writeText(OcrLayer.encode(pt))
                        if (!tmp.renameTo(f)) { f.writeText(OcrLayer.encode(pt)); tmp.delete() }
                        done++
                        update(bookId, State(done, total, running = true))
                        yield()
                    }
                    update(bookId, State(doneCount(ctx, bookId, total), total, running = false))
                }
            }
        } catch (e: CancellationException) {
            _states.value[bookId]?.let { update(bookId, it.copy(running = false)) }
            throw e
        } catch (e: Throwable) {
            android.util.Log.w("BookNext", "文字识别失败", e)
            val cur = _states.value[bookId]
            update(bookId, (cur ?: State(0, 0, false)).copy(running = false, error = e.message ?: e.javaClass.simpleName))
        } finally {
            runCatching { recognizer?.close() }
            synchronized(jobs) { jobs.remove(bookId) }
        }
    }

    /** 识别一页：渲染成图片、送 ML Kit、转成文字层；页面上没有字时得到空的文字层（也会存下来，不再重复识别） */
    private suspend fun recognizePage(renderer: PdfRenderer, index: Int, recognizer: TextRecognizer): PageText {
        val page = renderer.openPage(index)
        // 先渲染成图片就关掉页面（PdfRenderer 同时只能开一页），再慢慢识别
        val rendered: Triple<Bitmap, Int, Int> = try {
            val pw = page.width
            val ph = page.height
            val w = renderWidth(pw)
            val h = (w.toFloat() * ph / pw.coerceAtLeast(1)).toInt().coerceAtLeast(1)
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            b.eraseColor(Color.WHITE)
            page.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            Triple(b, pw, ph)
        } finally {
            page.close()
        }
        val (bmp, pageW, pageH) = rendered
        try {
            val result = process(recognizer, InputImage.fromBitmap(bmp, 0))
            val lines = result.textBlocks.flatMap { b -> b.lines.map { l -> toLine(l) } }
            return OcrLayer.fromLines(index, lines, bmp.width, bmp.height, pageW.toFloat(), pageH.toFloat())
        } finally {
            bmp.recycle()
        }
    }

    private fun toLine(l: Text.Line): OcrLayer.Line = OcrLayer.Line(
        l.elements.mapNotNull { e ->
            val r = e.boundingBox ?: return@mapNotNull null
            OcrLayer.Element(e.text, r.left, r.top, r.right, r.bottom)
        },
    )

    private suspend fun process(recognizer: TextRecognizer, image: InputImage): Text =
        suspendCancellableCoroutine { cont ->
            recognizer.process(image)
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resumeWithException(it) }
        }
}
