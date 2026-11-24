package com.booknext.app.data.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.palette.graphics.Palette
import com.booknext.app.ui.reader.look.ReadThemes
import java.io.File

/** 封面：没有封面时自动生成；按封面取主色（继续阅读卡片、阅读页强调色用） */
object CoverWork {

    /** 6 个低饱和底色，按书名哈希固定选一个 */
    private val BASES = intArrayOf(
        0xFF8C6E5D.toInt(), 0xFF5F7468.toInt(), 0xFF56677D.toInt(),
        0xFF7D6A84.toInt(), 0xFFB6A27E.toInt(), 0xFF4E5552.toInt(),
    )

    fun generate(ctx: Context, bookId: String, title: String, author: String): String {
        val w = 600
        val h = 840
        val bg = BASES[((title.hashCode() % BASES.size) + BASES.size) % BASES.size]
        val light = ReadThemes.contrast(bg, 0xFFFFFFFF.toInt()) >= ReadThemes.contrast(bg, 0xFF1C1B19.toInt())
        val fg = if (light) 0xFFFFFFFF.toInt() else 0xFF1C1B19.toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(bg)
        // 书脊处一道浅色竖线、底部一道细线，像书
        val deco = Paint().apply { color = fg; alpha = 40 }
        c.drawRect(36f, 0f, 44f, h.toFloat(), deco)
        c.drawRect(80f, h - 120f, w - 60f, h - 116f, deco)
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fg
            textSize = if (title.length <= 8) 64f else if (title.length <= 16) 52f else 42f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        }
        val t = title.ifBlank { "未命名" }.take(60)
        val tl = StaticLayout.Builder.obtain(t, 0, t.length, tp, w - 160)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(8f, 1f).setMaxLines(6).build()
        c.save(); c.translate(80f, 150f); tl.draw(c); c.restore()
        if (author.isNotBlank()) {
            val ap = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = fg; alpha = 200; textSize = 30f; typeface = Typeface.SANS_SERIF }
            val a = author.take(40)
            val al = StaticLayout.Builder.obtain(a, 0, a.length, ap, w - 160).setMaxLines(2).build()
            c.save(); c.translate(80f, h - 100f); al.draw(c); c.restore()
        }
        val f = File(ctx.filesDir, "covers/${bookId}_gen.png")
        f.parentFile?.mkdirs()
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return f.absolutePath
    }

    /** 封面主色；取不到返回 0（界面退回朱砂） */
    fun color(path: String): Int {
        val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
        val bmp = BitmapFactory.decodeFile(path, opts) ?: return 0
        return try {
            val p = Palette.from(bmp).maximumColorCount(16).generate()
            val sw = p.vibrantSwatch ?: p.darkVibrantSwatch ?: p.mutedSwatch ?: p.dominantSwatch
            sw?.rgb ?: 0
        } finally {
            bmp.recycle()
        }
    }
}
