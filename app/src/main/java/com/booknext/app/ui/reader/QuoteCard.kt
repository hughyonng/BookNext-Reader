package com.booknext.app.ui.reader

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 金句卡片的内容 */
data class QuoteData(
    val text: String,
    val title: String,
    val author: String,
    val chapter: String,
    /** 底色（本书封面色） */
    val color: Int,
    val coverPath: String?,
    val thought: String = "",
)

/** 3 种版式：简洁（大字居中）、书页（模仿纸张，衬线字体）、封面（左侧放本书封面） */
enum class QuoteLayout(val key: String, val label: String) { SIMPLE("simple", "简洁"), PAGE("page", "书页"), COVER("cover", "封面") }

/** 卡片比例：宽都是 1080 像素，高按比例 */
enum class QuoteRatio(val key: String, val label: String, val h: Int) {
    PORTRAIT("3:4", "3:4", 1440), SQUARE("1:1", "1:1", 1080), STORY("9:16", "9:16", 1920);

    companion object {
        fun byKey(k: String?): QuoteRatio = entries.firstOrNull { it.key == k } ?: PORTRAIT
    }
}

/** 卡片字体：跟随版式（简洁用黑体、书页和封面用宋体），或统一用黑体 / 宋体（都是手机系统字体） */
enum class QuoteFont(val key: String, val label: String) {
    AUTO("auto", "随版式"), SANS("sans", "黑体"), SERIF("serif", "宋体");

    companion object {
        fun byKey(k: String?): QuoteFont = entries.firstOrNull { it.key == k } ?: AUTO
    }
}

/** 卡片选项：比例、字体、是否在角落显示日期 */
data class QuoteOptions(
    val ratio: QuoteRatio = QuoteRatio.PORTRAIT,
    val font: QuoteFont = QuoteFont.AUTO,
    val showDate: Boolean = false,
    /** 显示的日期，例如 2026.11.26 */
    val date: String = "",
)

object QuoteCards {
    const val W = 1080
    const val H = 1440

    /** 卡片角落的日期：2026.11.26（month、day 从 1 开始） */
    fun dateLabel(year: Int, month: Int, day: Int): String = "%d.%02d.%02d".format(year, month.coerceIn(1, 12), day.coerceIn(1, 31))

    fun today(): String {
        val c = java.util.Calendar.getInstance()
        return dateLabel(c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH))
    }

    /** 字体：AUTO 用版式自己的字体，否则换成选的那种，粗细保持版式原样 */
    private fun face(layoutDefault: Typeface, style: Int, font: QuoteFont): Typeface = when (font) {
        QuoteFont.AUTO -> Typeface.create(layoutDefault, style)
        QuoteFont.SANS -> Typeface.create(Typeface.SANS_SERIF, style)
        QuoteFont.SERIF -> Typeface.create(Typeface.SERIF, style)
    }
    /** 超过这么多字就提示「建议少选一点」 */
    const val LONG = 300

    private fun luminance(c: Int): Double =
        (0.299 * android.graphics.Color.red(c) + 0.587 * android.graphics.Color.green(c) + 0.114 * android.graphics.Color.blue(c)) / 255.0

    /** 字号：从大往小试，直到放得下 */
    fun fitLayout(text: String, paint: TextPaint, width: Int, maxHeight: Int, maxSize: Float, minSize: Float, spacing: Float): StaticLayout {
        var size = maxSize
        while (true) {
            paint.textSize = size
            val l = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, spacing).setIncludePad(false).build()
            if (l.height <= maxHeight || size <= minSize) {
                if (l.height <= maxHeight) return l
                // 最小字号还放不下：截断
                return StaticLayout.Builder.obtain(text, 0, text.length, paint, width).setLineSpacing(0f, spacing)
                    .setMaxLines((maxHeight / (l.height / l.lineCount.coerceAtLeast(1))).coerceAtLeast(1))
                    .setEllipsize(android.text.TextUtils.TruncateAt.END).setIncludePad(false).build()
            }
            size -= 3f
        }
    }

    private fun staticText(text: String, paint: TextPaint, width: Int, align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL, maxLines: Int = 3) =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width).setAlignment(align).setMaxLines(maxLines)
            .setEllipsize(android.text.TextUtils.TruncateAt.END).setIncludePad(false).build()

    fun render(d: QuoteData, layout: QuoteLayout, opts: QuoteOptions = QuoteOptions()): Bitmap {
        // 高度随比例变；下面的排版都按这个高度算
        @Suppress("LocalVariableName") val H = opts.ratio.h
        val f = opts.font
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val base = d.color or (0xFF shl 24)
        val dark = luminance(base) < 0.55
        val quote = "\u201C" + d.text.trim() + "\u201D"
        val source = Excerpts.source(d.title, d.author, d.chapter)
        when (layout) {
            QuoteLayout.SIMPLE -> {
                c.drawColor(base)
                val fg = if (dark) 0xFFFFFFFF.toInt() else 0xFF231F1A.toInt()
                val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = fg; typeface = face(Typeface.SANS_SERIF, Typeface.BOLD, f) }
                val area = W - 200
                val thoughtH = if (d.thought.isNotBlank()) 260 else 0
                val l = fitLayout(quote, tp, area, H - 520 - thoughtH, 76f, 34f, 1.35f)
                val top = ((H - 220 - thoughtH) - l.height) / 2f
                c.save(); c.translate(100f, top.coerceAtLeast(140f)); l.draw(c); c.restore()
                val sp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = (fg and 0x00FFFFFF) or (0xC0 shl 24); textSize = 34f }
                val s = staticText(source, sp, area, Layout.Alignment.ALIGN_OPPOSITE, 2)
                c.save(); c.translate(100f, H - 180f - thoughtH - s.height); s.draw(c); c.restore()
                drawThought(c, d.thought, fg, 100f, H - 80f - thoughtH, area, thoughtH)
            }
            QuoteLayout.PAGE -> {
                c.drawColor(0xFFF6F0E3.toInt())
                val stripe = Paint().apply { color = base }
                c.drawRect(0f, 0f, 28f, H.toFloat(), stripe)
                val fg = 0xFF2B2520.toInt()
                val mark = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = base; textSize = 220f; typeface = Typeface.SERIF }
                c.drawText("\u201C", 90f, 260f, mark)
                val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = fg; typeface = face(Typeface.SERIF, Typeface.NORMAL, f) }
                val area = W - 220
                val thoughtH = if (d.thought.isNotBlank()) 260 else 0
                val l = fitLayout(d.text.trim(), tp, area, H - 600 - thoughtH, 64f, 30f, 1.55f)
                c.save(); c.translate(120f, 300f); l.draw(c); c.restore()
                val line = Paint().apply { color = 0x33000000; strokeWidth = 2f }
                val y = (300f + l.height + 60f).coerceAtMost(H - 220f - thoughtH)
                c.drawLine(120f, y, W - 100f, y, line)
                val sp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF6B6157.toInt(); textSize = 32f; typeface = face(Typeface.SERIF, Typeface.NORMAL, f) }
                val s = staticText(source, sp, area, Layout.Alignment.ALIGN_OPPOSITE, 2)
                c.save(); c.translate(120f, y + 30f); s.draw(c); c.restore()
                drawThought(c, d.thought, fg, 120f, H - 80f - thoughtH, area, thoughtH)
            }
            QuoteLayout.COVER -> {
                c.drawColor(0xFFFFFCF7.toInt())
                val panelW = 380f
                c.drawRect(0f, 0f, panelW, H.toFloat(), Paint().apply { color = base })
                val cover = d.coverPath?.let { p -> runCatching { BitmapFactory.decodeFile(p) }.getOrNull() }
                val cr = RectF(60f, 120f, panelW - 60f, 120f + (panelW - 120f) * 1.42f)
                if (cover != null) {
                    c.drawBitmap(cover, null, cr, Paint(Paint.FILTER_BITMAP_FLAG))
                } else {
                    c.drawRect(cr, Paint().apply { color = (base and 0x00FFFFFF) or (0x66 shl 24) })
                    val tt = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = if (dark) 0xFFFFFFFF.toInt() else 0xFF231F1A.toInt(); textSize = 40f; typeface = Typeface.DEFAULT_BOLD }
                    val tl = staticText(d.title, tt, (cr.width() - 40f).toInt(), Layout.Alignment.ALIGN_CENTER, 4)
                    c.save(); c.translate(cr.left + 20f, cr.centerY() - tl.height / 2f); tl.draw(c); c.restore()
                }
                val side = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = if (dark) 0xFFFFFFFF.toInt() else 0xFF231F1A.toInt(); textSize = 34f }
                val st = staticText(d.title + if (d.author.isNotBlank()) "\n" + d.author else "", side, (panelW - 120f).toInt(), Layout.Alignment.ALIGN_NORMAL, 5)
                c.save(); c.translate(60f, cr.bottom + 50f); st.draw(c); c.restore()
                val fg = 0xFF231F1A.toInt()
                val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = fg; typeface = face(Typeface.SERIF, Typeface.NORMAL, f) }
                val area = (W - panelW - 140f).toInt()
                val thoughtH = if (d.thought.isNotBlank()) 300 else 0
                val l = fitLayout(quote, tp, area, H - 420 - thoughtH, 58f, 28f, 1.5f)
                val top = ((H - thoughtH) - l.height) / 2f - 60f
                c.save(); c.translate(panelW + 70f, top.coerceAtLeast(120f)); l.draw(c); c.restore()
                if (d.chapter.isNotBlank()) {
                    val cp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8A8076.toInt(); textSize = 30f }
                    val cl = staticText(d.chapter, cp, area, Layout.Alignment.ALIGN_OPPOSITE, 2)
                    c.save(); c.translate(panelW + 70f, H - 140f - thoughtH - cl.height); cl.draw(c); c.restore()
                }
                drawThought(c, d.thought, fg, panelW + 70f, H - 80f - thoughtH, area, thoughtH)
            }
        }
        // 角落小字：BookNext
        val brand = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000; textSize = 24f }
        c.drawText("BookNext", W - 170f, H - 30f, brand)
        // 左下角日期（可选）
        if (opts.showDate && opts.date.isNotBlank()) c.drawText(opts.date, 60f, H - 30f, brand)
        return bmp
    }

    private fun drawThought(c: Canvas, thought: String, fg: Int, x: Float, y: Float, width: Int, h: Int) {
        if (thought.isBlank() || h <= 0) return
        val bg = Paint().apply { color = (fg and 0x00FFFFFF) or (0x14 shl 24) }
        c.drawRoundRect(RectF(x - 24f, y, x + width + 24f, y + h - 40f), 24f, 24f, bg)
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = fg; textSize = 32f }
        val l = staticText("想法：" + thought.trim(), tp, width, Layout.Alignment.ALIGN_NORMAL, 5)
        c.save(); c.translate(x, y + 24f); l.draw(c); c.restore()
    }

    fun fileName(): String = "BookNext_${System.currentTimeMillis()}.png"

    /** 保存到相册（Android 10 及以上用 MediaStore，不需要权限；以下写到「图片/BookNext」并通知相册） */
    fun saveToGallery(ctx: Context, bmp: Bitmap): Boolean = runCatching {
        val name = fileName()
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/BookNext")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: error("无法创建图片")
            ctx.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } ?: error("无法写入")
            cv.clear(); cv.put(MediaStore.Images.Media.IS_PENDING, 0)
            ctx.contentResolver.update(uri, cv, null, null)
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "BookNext").apply { mkdirs() }
            val f = File(dir, name)
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            android.media.MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), arrayOf("image/png"), null)
        }
        true
    }.getOrElse { android.util.Log.w("BookNext", "保存金句卡片失败", it); false }

    fun share(ctx: Context, bmp: Bitmap) {
        val dir = File(ctx.cacheDir, "quotes").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = File(dir, fileName())
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
        val i = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(i, "分享金句卡片").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** 金句卡片：从底部弹出预览，3 种版式左右滑，可以加一句想法，保存、分享或收藏到笔记 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun QuoteCardSheet(
    data: QuoteData,
    onDismiss: () -> Unit,
    onMade: (thought: String) -> Unit,
    onCollect: (thought: String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // 从 AI 解读「做金句卡片」进来时，一句话结论预先填进想法（可以改或关掉）
    var thought by remember { mutableStateOf(data.thought) }
    var withThought by remember { mutableStateOf(data.thought.isNotBlank()) }
    val pager = rememberPagerState { QuoteLayout.entries.size }
    val d = data.copy(thought = if (withThought) thought else "")
    // 比例、字体、日期：记住上次的选择
    val prefs = remember { SelectionMenuPrefs(ctx) }
    var ratio by remember { mutableStateOf(QuoteRatio.byKey(prefs.quoteRatio)) }
    var font by remember { mutableStateOf(QuoteFont.byKey(prefs.quoteFont)) }
    var showDate by remember { mutableStateOf(prefs.quoteDate) }
    val today = remember { QuoteCards.today() }
    val opts = QuoteOptions(ratio, font, showDate, today)
    var busy by remember { mutableStateOf(false) }
    var pendingSave by remember { mutableStateOf<Bitmap?>(null) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val b = pendingSave
        pendingSave = null
        if (ok && b != null) {
            val saved = QuoteCards.saveToGallery(ctx, b)
            Toast.makeText(ctx, if (saved) "已保存到相册（图片/BookNext）" else "保存失败", Toast.LENGTH_SHORT).show()
            if (saved) onMade(thought.takeIf { withThought } ?: "")
        } else if (!ok) Toast.makeText(ctx, "没有存储权限，可以改用「分享」", Toast.LENGTH_SHORT).show()
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp).semantics { contentDescription = "金句卡片" }) {
            Text("金句卡片", style = MaterialTheme.typography.titleMedium)
            if (data.text.length > QuoteCards.LONG) {
                Text("文字有点长（${data.text.length} 字），建议少选一点，卡片会更好看", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(8.dp))
            HorizontalPager(state = pager, modifier = Modifier.fillMaxWidth().height(380.dp), contentPadding = PaddingValues(horizontal = 48.dp),
                pageSpacing = 12.dp) { page ->
                val layout = QuoteLayout.entries[page]
                val bmp by produceState<Bitmap?>(null, d, layout, opts) { value = withContext(Dispatchers.Default) { QuoteCards.render(d, layout, opts) } }
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    val b = bmp
                    if (b != null) Image(b.asImageBitmap(), contentDescription = "版式：${layout.label}",
                        modifier = Modifier.heightIn(max = 340.dp).aspectRatio(QuoteCards.W / ratio.h.toFloat()).clip(RoundedCornerShape(10.dp)))
                    else Box(Modifier.height(340.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    Text(layout.label, style = MaterialTheme.typography.labelMedium)
                }
            }
            OptionChips("比例", QuoteRatio.entries, ratio, { it.label }) { ratio = it; prefs.quoteRatio = it.key }
            OptionChips("字体", QuoteFont.entries, font, { it.label }) { font = it; prefs.quoteFont = it.key }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = showDate, onCheckedChange = { showDate = it; prefs.quoteDate = it })
                Text("显示日期（$today）", style = MaterialTheme.typography.bodyMedium)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = withThought, onCheckedChange = { withThought = it })
                Text("加一句自己的想法", style = MaterialTheme.typography.bodyMedium)
            }
            if (withThought) OutlinedTextField(value = thought, onValueChange = { thought = it.take(120) }, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("显示在卡片底部") }, maxLines = 3)
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    onClick = {
                    busy = true
                    scope.launch {
                        val b = withContext(Dispatchers.Default) { QuoteCards.render(d, QuoteLayout.entries[pager.currentPage], opts) }
                        busy = false
                        if (Build.VERSION.SDK_INT < 29 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                            pendingSave = b; perm.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE); return@launch
                        }
                        val ok = withContext(Dispatchers.IO) { QuoteCards.saveToGallery(ctx, b) }
                        Toast.makeText(ctx, if (ok) "已保存到相册（图片/BookNext）" else "保存失败", Toast.LENGTH_SHORT).show()
                        if (ok) onMade(if (withThought) thought else "")
                    }
                }) { Icon(Icons.Default.Download, null); Spacer(Modifier.width(4.dp)); Text("保存") }
                OutlinedButton(
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    onClick = {
                    busy = true
                    scope.launch {
                        val b = withContext(Dispatchers.Default) { QuoteCards.render(d, QuoteLayout.entries[pager.currentPage], opts) }
                        busy = false
                        runCatching { QuoteCards.share(ctx, b) }.onFailure { Toast.makeText(ctx, "分享失败：${it.message}", Toast.LENGTH_SHORT).show() }
                        onMade(if (withThought) thought else "")
                    }
                }) { Icon(Icons.Default.Share, null); Spacer(Modifier.width(4.dp)); Text("分享") }
                FilledTonalButton(
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val note = thought.takeIf { withThought }.orEmpty()
                        onCollect(note)
                        Toast.makeText(ctx, "已收藏到笔记", Toast.LENGTH_SHORT).show()
                        onDismiss()
                    },
                ) {
                    Icon(Icons.Default.Star, null)
                    Spacer(Modifier.width(4.dp))
                    Text("收藏")
                }
            }
        }
    }
}

/** 一行选项小标签（比例、字体） */
@Composable
private fun <T> OptionChips(label: String, options: List<T>, selected: T, name: (T) -> String, onPick: (T) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(40.dp))
        options.forEach { o ->
            FilterChip(selected = o == selected, onClick = { onPick(o) }, label = { Text(name(o)) },
                modifier = Modifier.semantics { contentDescription = "$label：${name(o)}" + if (o == selected) "（当前）" else "" })
        }
    }
}
