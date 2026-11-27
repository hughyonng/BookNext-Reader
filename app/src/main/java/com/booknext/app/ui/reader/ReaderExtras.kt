package com.booknext.app.ui.reader

import android.content.ContentValues
import android.graphics.BitmapFactory
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.booknext.app.data.local.db.AnnotationEntity
import com.booknext.app.ui.reader.look.BookLook
import com.booknext.app.ui.reader.look.Look
import com.booknext.app.util.zh.ZhMode

/** PDF 顶栏「电子书 / 原版」切换按钮的状态 */
data class PdfSwitch(
    /** 当前是不是电子书（重排）形态 */
    val reflow: Boolean,
    val enabled: Boolean,
    /** 不能切换时的原因（扫描版等） */
    val reason: String? = null,
    /** 正在转换：0～1 */
    val progress: Float? = null,
    val onToggle: () -> Unit = {},
    /** 按钮上显示的字（扫描版还没识别完时是「识别文字」）；null 用默认的「电子书 / 原版」 */
    val label: String? = null,
)

/** 扫描版 PDF 的文字识别：进度和操作（阅读页、识别面板用） */
data class PdfOcrUi(
    /** 这本 PDF 需要识别（扫描版，或文字层是乱码） */
    val needed: Boolean,
    val done: Int,
    val total: Int,
    val running: Boolean,
    val error: String? = null,
    val start: () -> Unit = {},
    val pause: () -> Unit = {},
) {
    val complete: Boolean get() = total > 0 && done >= total
}

/**
 * 阅读页各部分共享的状态和操作（由 ReaderScreen 提供），
 * 工具栏、Aa 面板、EPUB / PDF 阅读器都从这里拿，避免层层传参数。
 */
class ReaderBridge(
    val bookId: String,
    val look: Look,
    val systemDark: Boolean,
    val bookLook: BookLook,
    val updateLook: ((Look) -> Look) -> Unit,
    val toggleScene: (String, Boolean) -> Unit,
    val updateBook: ((BookLook) -> BookLook) -> Unit,
    /** 当前格式：epub / txt / pdf（PDF 电子书形态算 epub） */
    val kind: String,
    /** 竖排（只对 EPUB 形态有效） */
    val vertical: Boolean,
    val zhMode: ZhMode,
    /** 繁简转换进行中 0～1 */
    val zhProgress: Float?,
    val pdfSwitch: PdfSwitch?,
    val annotations: List<AnnotationEntity>,
    val onDeleteAnnotation: (String) -> Unit,
    val accent: Color,
    /** 全书进度 0～1 */
    val onPercent: (Float) -> Unit,
    /** 每分钟读多少字（估算剩余时间用） */
    val charsPerMinute: Int,
    /** 搜索词的简繁两种写法 */
    val searchVariants: (String) -> List<String>,
    /** 长按菜单的动作（见 SelectionMenu.kt） */
    val selection: SelectionHandlers? = null,
    /** 听书：当前句、进度、高亮 / 跟随开关（EPUB 用来高亮和翻页跟随） */
    val tts: TtsBridge? = null,
    /**
     * 工具栏当前开着的面板（目录 / 听书 / Aa / 笔记）。放在阅读页外层保存：
     * 繁简转换完成、换成转换后的文件时阅读页会重建，面板仍然保持打开。
     */
    val panel: androidx.compose.runtime.MutableState<String?>? = null,
    /** PDF：电子书形态每一节在原版的起始页（从 0 开始），笔记按页分组时用 */
    val pdfStarts: List<Int> = emptyList(),
    /** 打开「AI 读书」面板（问这本书、本章要点、前情提要、人物关系）；为 null 时工具栏不显示 AI 按钮 */
    val openAiBook: (() -> Unit)? = null,
    /** 扫描版 PDF 的文字识别（不是 PDF 或不需要识别时为 null） */
    val pdfOcr: PdfOcrUi? = null,
    /** PDF：在当前形态（原版 / 电子书）里找不到原文的划线 id，笔记面板里标「未能定位」 */
    val unlocated: Set<String> = emptySet(),
    /** 阅读页算出哪些划线找不到原文后告诉外层 */
    val reportUnlocated: (Set<String>) -> Unit = {},
)

/** 听书相关的状态和操作（来自 TtsController） */
class TtsBridge(
    val current: TtsCurrent?,
    val finished: TtsFinished?,
    val stats: TtsStats?,
    val highlight: Boolean,
    val follow: Boolean,
    val setHighlight: (Boolean) -> Unit,
    val setFollow: (Boolean) -> Unit,
    /** 开始朗读：文字、是否「从这里朗读」、在章 / 书里的位置、发起方标记 */
    val start: (text: String, fromHere: Boolean, scope: TtsScope?, tag: String) -> Unit,
)

val LocalReaderBridge = compositionLocalOf<ReaderBridge?> { null }

/** 注释（脚注）半屏卡片：不跳走，看完关掉接着读 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FootnoteSheet(html: String, onDismiss: () -> Unit) {
    val text = remember(html) {
        androidx.core.text.HtmlCompat.fromHtml(html, androidx.core.text.HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim()
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp)) {
            Text("注释", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            Text(text.ifBlank { "（这条注释没有内容）" }, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(32.dp))
        }
    }
}

/** 全屏看大图：双指缩放、双击放大，可保存到相册 */
@Composable
fun ImageViewer(bytes: ByteArray, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val bmp = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (bmp != null) {
                Image(
                    bitmap = bmp, contentDescription = "插图",
                    modifier = Modifier.fillMaxSize()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 6f)
                                offset = if (scale <= 1f) Offset.Zero else offset + pan
                            }
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f })
                        }
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                )
            }
            Row(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(8.dp)) {
                IconButton(onClick = {
                    val ok = saveToGallery(ctx, bytes)
                    Toast.makeText(ctx, if (ok) "已保存到相册" else "保存失败", Toast.LENGTH_SHORT).show()
                }, modifier = Modifier.size(48.dp)) { Icon(Icons.Default.Download, contentDescription = "保存到相册", tint = Color.White) }
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) { Icon(Icons.Default.Close, contentDescription = "关闭", tint = Color.White) }
            }
        }
    }
}

private fun saveToGallery(ctx: android.content.Context, bytes: ByteArray): Boolean = try {
    val png = bytes.size > 8 && bytes[1] == 'P'.code.toByte() && bytes[2] == 'N'.code.toByte()
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "BookNext_${System.currentTimeMillis()}." + if (png) "png" else "jpg")
        put(MediaStore.Images.Media.MIME_TYPE, if (png) "image/png" else "image/jpeg")
        if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/BookNext")
    }
    val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
    if (uri != null) { ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }; true } else false
} catch (_: Exception) { false }

/** 正文边缘的淡色小字：章节 / 时间 / 电量 / 进度 */
@Composable
fun EdgeInfo(chapter: String, progress: String, color: Color, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var now by remember { mutableStateOf(java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA).format(java.util.Date())) }
    var battery by remember { mutableIntStateOf(-1) }
    LaunchedEffect(Unit) {
        while (true) {
            now = java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA).format(java.util.Date())
            battery = (ctx.getSystemService(android.content.Context.BATTERY_SERVICE) as? android.os.BatteryManager)
                ?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            kotlinx.coroutines.delay(30_000)
        }
    }
    val st = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum", color = color)
    Box(modifier.fillMaxSize()) {
        Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp, vertical = 4.dp)) {
            Text(chapter, style = st, maxLines = 1, modifier = Modifier.weight(1f))
            Text(now, style = st)
        }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 4.dp)) {
            Text(if (battery >= 0) "电量 $battery%" else "", style = st, modifier = Modifier.weight(1f))
            Text(progress, style = st)
        }
    }
}
