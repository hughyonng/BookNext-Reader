package com.booknext.app.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.booknext.app.ACTION_CONTINUE
import com.booknext.app.EXTRA_BOOK_ID
import com.booknext.app.MainActivity
import com.booknext.app.data.local.db.BookDao
import com.booknext.app.data.local.db.BookEntity
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntry {
    fun bookDao(): BookDao
}

/** 桌面小部件（Jetpack Glance）：最近读的书的封面、书名、进度，点一下继续阅读 */
class BookGlanceWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val dao = EntryPointAccessors.fromApplication(context, WidgetEntry::class.java).bookDao()
        val book = dao.getAll().filter { it.lastReadAt > 0 }.maxByOrNull { it.lastReadAt }
        val cover = book?.coverPath?.let { p ->
            runCatching { BitmapFactory.decodeFile(p, BitmapFactory.Options().apply { inSampleSize = 4 }) }.getOrNull()
        }
        provideContent { Content(context, book, cover) }
    }

    @androidx.compose.runtime.Composable
    private fun Content(context: Context, book: BookEntity?, cover: Bitmap?) {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = ACTION_CONTINUE
            book?.let { putExtra(EXTRA_BOOK_ID, it.bookId) }
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val ink = ColorProvider(Color(0xFF1C1B19))
        val sub = ColorProvider(Color(0xFF5D5A54))
        Row(
            GlanceModifier.fillMaxSize().background(Color(0xFFF6F5F2)).cornerRadius(20.dp).padding(12.dp).clickable(actionStartActivity(intent)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (cover != null) {
                Image(ImageProvider(cover), contentDescription = book?.title, modifier = GlanceModifier.size(width = 56.dp, height = 78.dp).cornerRadius(6.dp))
                Spacer(GlanceModifier.width(12.dp))
            }
            Column(GlanceModifier.fillMaxWidth()) {
                Text(if (book != null) "继续阅读" else "BookNext Reader", style = TextStyle(color = ColorProvider(Color(0xFFB3422E)), fontSize = 12.sp))
                Text(book?.title ?: "还没有读过的书，点这里打开书架", maxLines = 2,
                    style = TextStyle(color = ink, fontSize = 15.sp, fontWeight = FontWeight.Bold))
                if (book != null) {
                    Spacer(GlanceModifier.height(6.dp))
                    LinearProgressIndicator(progress = book.readingPercent.coerceIn(0f, 1f), modifier = GlanceModifier.fillMaxWidth().height(4.dp),
                        color = ColorProvider(Color(0xFFB3422E)), backgroundColor = ColorProvider(Color(0xFFDAD6CE)))
                    Text("已读 ${(book.readingPercent * 100).toInt()}%", style = TextStyle(color = sub, fontSize = 11.sp))
                }
            }
        }
    }

    companion object {
        /** 进度变化后刷新桌面小部件 */
        fun refresh(context: Context) {
            CoroutineScope(Dispatchers.Default).launch { runCatching { BookGlanceWidget().updateAll(context) } }
        }
    }
}

class BookWidget : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = BookGlanceWidget()
}
