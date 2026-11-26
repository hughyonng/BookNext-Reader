package com.booknext.app.ui.reader.pdf

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.booknext.app.pdf.textlayer.NRect
import com.booknext.app.pdf.textlayer.PageText
import com.booknext.app.ui.reader.MarkKind
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** 原版 PDF 上要画的一条划线：在第 [page] 页（从 0 开始）的这些矩形里（页面归一化坐标） */
data class PdfDrawMark(val id: String, val page: Int, val rects: List<NRect>, val kind: MarkKind, val color: Int)

/** 原版 PDF 上的当前选区：第 [page] 页文字层里的 [start, end) */
data class PdfSel(val page: Int, val start: Int, val end: Int, val layer: PageText) {
    val text: String get() = layer.text.substring(start.coerceIn(0, layer.text.length), end.coerceIn(start, layer.text.length))
}

/**
 * 一页在阅读区里的位置：页面图片实际画出来的区域（阅读区坐标，像素；已经算上缩放和滚动）。
 * 用来把手指位置换成页面坐标，以及把选区画到屏幕上。
 */
data class PageGeom(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    /** 阅读区里的点 → 页面归一化坐标；不在这一页上返回 null */
    fun toPage(x: Float, y: Float): Pair<Float, Float>? =
        com.booknext.app.pdf.textlayer.TextLayerOps.toPage(x - left, y - top, width, height)

    /** 页面归一化矩形 → 阅读区里的矩形 */
    fun toScreen(r: NRect): Rect = Rect(left + r.x0 * width, top + r.y0 * height, left + r.x1 * width, top + r.y1 * height)

    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom
}

/** 在一页图片上画划线和正在朗读的那一句。[content] 是图片在方框里实际画的区域（像素） */
@Composable
fun PageMarksCanvas(
    marks: List<PdfDrawMark>,
    ttsRects: List<NRect>,
    content: NRect,
    night: Boolean,
    ttsTint: Color,
    modifier: Modifier = Modifier,
) {
    if (marks.isEmpty() && ttsRects.isEmpty()) return
    val density = LocalDensity.current
    val line = with(density) { 1.6.dp.toPx() }
    val alpha = com.booknext.app.ui.reader.HighlightStyles.alpha(night)
    Canvas(modifier.fillMaxSize()) {
        fun map(r: NRect) = Rect(
            content.x0 + r.x0 * content.width, content.y0 + r.y0 * content.height,
            content.x0 + r.x1 * content.width, content.y0 + r.y1 * content.height,
        )
        for (r in ttsRects) {
            val m = map(r)
            drawRect(ttsTint.copy(alpha = 0.22f), topLeft = m.topLeft, size = m.size)
        }
        for (mk in marks) {
            val c = Color(mk.color)
            for (r in mk.rects) {
                val m = map(r)
                when (mk.kind) {
                    MarkKind.HIGHLIGHT -> drawRect(c.copy(alpha = alpha), topLeft = m.topLeft, size = m.size)
                    MarkKind.UNDERLINE -> drawLine(c, Offset(m.left, m.bottom), Offset(m.right, m.bottom), strokeWidth = line)
                    MarkKind.WAVY -> drawWavy(c, m, line)
                }
            }
        }
    }
}

/** 波浪线：沿矩形底边画正弦线 */
private fun DrawScope.drawWavy(c: Color, r: Rect, stroke: Float) {
    if (r.width <= 1f) return
    val amp = (r.height * 0.08f).coerceIn(1.2f, 3.5f)
    val wave = (amp * 4f).coerceAtLeast(6f)
    val y0 = r.bottom - amp
    val p = Path()
    var x = r.left
    p.moveTo(x, y0)
    while (x <= r.right) {
        p.lineTo(x, y0 + amp * sin((x - r.left) / wave * 2 * PI).toFloat())
        x += 1.5f
    }
    drawPath(p, c, style = Stroke(width = stroke))
}

/** 阅读区里画选区（每行一块淡色） */
@Composable
fun SelectionCanvas(rects: List<Rect>, tint: Color, modifier: Modifier = Modifier) {
    if (rects.isEmpty()) return
    Canvas(modifier.fillMaxSize()) {
        for (r in rects) drawRect(tint.copy(alpha = 0.28f), topLeft = r.topLeft, size = Size(r.width, r.height))
    }
}

/**
 * 选区两头的把手：画在 [at]（阅读区坐标，像素：起点把手在第一行左下角，终点把手在最后一行右下角），
 * 拖动时回调手指在阅读区里的位置（从按下时把手的位置开始累加，把手跟着选区移动也不会乱）。
 */
@Composable
fun SelectionHandle(at: Offset, isStart: Boolean, tint: Color, onDrag: (Offset) -> Unit, onDragEnd: () -> Unit) {
    val density = LocalDensity.current
    val sizePx = with(density) { 22.dp.toPx() }
    val atNow = rememberUpdatedState(at)
    val dragNow = rememberUpdatedState(onDrag)
    val endNow = rememberUpdatedState(onDragEnd)
    val pos = remember { floatArrayOf(0f, 0f) }
    Box(
        Modifier
            .offset { IntOffset((at.x - sizePx / 2f).roundToInt(), at.y.roundToInt()) }
            .size(22.dp)
            .clip(CircleShape)
            .background(tint)
            .semantics { contentDescription = if (isStart) "选区起点把手" else "选区终点把手" }
            .pointerInput(isStart) {
                detectDragGestures(
                    onDragStart = { pos[0] = atNow.value.x; pos[1] = atNow.value.y },
                    onDragEnd = { endNow.value() },
                    onDragCancel = { endNow.value() },
                ) { change, drag ->
                    change.consume()
                    pos[0] += drag.x
                    pos[1] += drag.y
                    // 手指按在把手上，把手在字的下方：往上偏半个把手，落点对准文字
                    dragNow.value(Offset(pos[0], pos[1] - sizePx / 2f))
                }
            },
    )
}
