package com.booknext.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.booknext.app.pdf.reflow.Block
import com.booknext.app.pdf.reflow.BlockKind
import com.booknext.app.pdf.reflow.PdfKind
import com.booknext.app.pdf.reflow.RawPage
import com.booknext.app.pdf.reflow.ReflowClassify
import com.booknext.app.pdf.reflow.ReflowLayout
import com.booknext.app.util.EpubWriter
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * PDF 重排：PDF → 带标题、段落、图片的 EPUB，交给现有的 EPUB 阅读器显示。
 * 全部在手机上离线完成；结果按「书 id（文件 SHA-256 前 16 位）+ 规则版本号」缓存，规则改了就把 VERSION 加 1。
 */
object PdfReflow {

    const val VERSION = 3  // 2：右边不对齐的段落不再被拆开；3：西文行内补空格、脚注上标、两端对齐和英文断词

    private fun dir(ctx: Context) = File(ctx.filesDir, "reflow").apply { mkdirs() }
    fun epubFile(ctx: Context, bookId: String) = File(dir(ctx), "${bookId}_r$VERSION.epub")
    private fun pagesFile(ctx: Context, bookId: String) = File(dir(ctx), "${bookId}_r$VERSION.pages")

    /** 已经转好的电子书和每个文件对应的起始页；没有就返回 null */
    fun cached(ctx: Context, bookId: String): Pair<File, List<Int>>? {
        val f = epubFile(ctx, bookId)
        val p = pagesFile(ctx, bookId)
        if (!f.exists() || !p.exists()) return null
        val starts = p.readText().split(',').mapNotNull { it.trim().toIntOrNull() }
        if (starts.isEmpty()) return null
        return f to starts
    }

    fun clear(ctx: Context, bookId: String) {
        dir(ctx).listFiles()?.filter { it.name.startsWith(bookId + "_") }?.forEach { it.delete() }
    }

    private fun open(pdf: File): PDDocument =
        PDDocument.load(pdf, MemoryUsageSetting.setupMixed(32L * 1024 * 1024))

    /** 抽样几页判断是文字版还是扫描版（很快，一般不到 1 秒） */
    fun classify(pdf: File): ReflowClassify.Result = try {
        open(pdf).use { doc ->
            val n = doc.numberOfPages
            val pages = ReflowClassify.samplePages(n).map { PdfExtract.page(doc, it) }
            ReflowClassify.classify(pages)
        }
    } catch (e: Exception) {
        ReflowClassify.Result(PdfKind.SCAN, "无法读取文字层：${e.message}")
    }

    /** 当成背景的整页大图（文字压在图上）不裁成插图 */
    private fun dropBackground(p: RawPage): RawPage {
        val area = p.width * p.height
        val chars = ReflowClassify.visibleChars(p)
        if (chars < 30) return p
        return p.copy(images = p.images.filter { it.area < area * 0.7f })
    }

    /**
     * 转换。[onProgress] 0～1。返回电子书文件和每个文件的起始页（原版页码，从 0 开始）。
     */
    fun build(
        ctx: Context,
        pdf: File,
        bookId: String,
        title: String,
        author: String,
        /** 扫描版 / 文字层乱码的 PDF：按页给出文字识别的结果，用它代替 PDF 自带的文字（图片位置仍从 PDF 里取） */
        ocr: ((Int) -> com.booknext.app.pdf.textlayer.PageText?)? = null,
        onProgress: (Float) -> Unit = {},
    ): Pair<File, List<Int>> {
        val raw = ArrayList<RawPage>()
        val outline = open(pdf).use { doc ->
            val n = doc.numberOfPages
            for (i in 0 until n) {
                val base = PdfExtract.page(doc, i)
                val page = if (ocr != null) com.booknext.app.pdf.ocr.OcrLayer.toRawPage(ocr(i), base) else base
                raw += dropBackground(page)
                if (i % 3 == 0) onProgress(0.75f * (i + 1) / n)
            }
            PdfExtract.outline(doc)
        }
        val pages = ReflowLayout.stripRunning(raw)
        val metrics = ReflowLayout.metrics(pages)
        val blocks = ReflowLayout.blocks(pages, metrics)
        val chapters = ReflowLayout.chapters(blocks, outline, title)
        val sections = ReflowLayout.sections(chapters)
        onProgress(0.8f)

        // 裁图：用系统 PdfRenderer 按需渲染有图的页（单独开一份，不和原版阅读页抢锁）
        val images = ArrayList<EpubWriter.Image>()
        val hrefOf = HashMap<Block, String>()
        val figs = sections.flatMap { s -> s.blocks.filter { it.kind == BlockKind.FIGURE && it.rect != null } }
        var cover: ByteArray? = null
        ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                fun render(index: Int, maxW: Int): Bitmap? {
                    if (index !in 0 until r.pageCount) return null
                    val page = r.openPage(index)
                    try {
                        val scale = (maxW.toFloat() / page.width).coerceIn(0.5f, 2.5f)
                        val bmp = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        return bmp
                    } finally {
                        page.close()
                    }
                }
                render(0, 600)?.let { b -> cover = jpeg(b, 80); b.recycle() }
                val byPage = figs.groupBy { it.page }
                var done = 0
                for ((pg, list) in byPage) {
                    val bmp = render(pg, 1400) ?: continue
                    val rp = pages.getOrNull(pg)
                    val sx = bmp.width / (rp?.width ?: bmp.width.toFloat())
                    val sy = bmp.height / (rp?.height ?: bmp.height.toFloat())
                    list.forEachIndexed { k, b ->
                        val rc = b.rect ?: return@forEachIndexed
                        val box = Rect(
                            (rc.x0 * sx).toInt().coerceIn(0, bmp.width - 1),
                            (rc.y0 * sy).toInt().coerceIn(0, bmp.height - 1),
                            (rc.x1 * sx).toInt().coerceIn(1, bmp.width),
                            (rc.y1 * sy).toInt().coerceIn(1, bmp.height),
                        )
                        if (box.width() < 8 || box.height() < 8) return@forEachIndexed
                        val crop = Bitmap.createBitmap(bmp, box.left, box.top, box.width(), box.height())
                        val href = "img/p${pg + 1}_${k + 1}.jpg"
                        images += EpubWriter.Image(href, "image/jpeg", jpeg(crop, 85))
                        hrefOf[b] = href
                        crop.recycle()
                    }
                    bmp.recycle()
                    done++
                    onProgress(0.8f + 0.15f * done / byPage.size.coerceAtLeast(1))
                }
            }
        }
        cover?.let { images += EpubWriter.Image("cover.jpg", "image/jpeg", it, isCover = true) }

        val chs = sections.map { s ->
            EpubWriter.Chapter(s.title, ReflowLayout.html(s) { hrefOf[it] }, inToc = s.inToc)
        }.ifEmpty { listOf(EpubWriter.Chapter(title, "<p>这本 PDF 里没有取到文字。</p>")) }
        val out = epubFile(ctx, bookId)
        val lang = ReflowLayout.guessLang(chs.take(5).joinToString("\n") { it.body })
        EpubWriter.write(out, "reflow-$bookId", title, author, chs, images, lang = lang, extraCss = ReflowLayout.CSS)
        val starts = sections.map { it.startPage }.ifEmpty { listOf(0) }
        pagesFile(ctx, bookId).writeText(starts.joinToString(","))
        onProgress(1f)
        return out to starts
    }

    private fun jpeg(b: Bitmap, q: Int): ByteArray =
        ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, q, it) }.toByteArray()
}
