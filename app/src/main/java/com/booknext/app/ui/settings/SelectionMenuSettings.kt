package com.booknext.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.booknext.app.ui.reader.MenuAction
import com.booknext.app.ui.reader.SelectionMenuPrefs
import kotlin.math.roundToInt

/** 拖动排序的计算（纯 Kotlin，可单元测试） */
object Reorder {
    /** 把 [from] 位置的一项挪到 [to]；位置越界时原样返回 */
    fun <T> move(list: List<T>, from: Int, to: Int): List<T> {
        if (from !in list.indices || to !in list.indices || from == to) return list
        val l = list.toMutableList()
        val item = l.removeAt(from)
        l.add(to, item)
        return l
    }

    /** 拖动了 [offsetPx] 像素（往下为正），每一行高 [itemHeightPx]，应该落到第几行 */
    fun targetIndex(from: Int, offsetPx: Float, itemHeightPx: Float, size: Int): Int {
        if (size <= 0) return 0
        if (itemHeightPx <= 0f || offsetPx.isNaN()) return from.coerceIn(0, size - 1)
        return (from + (offsetPx / itemHeightPx).roundToInt()).coerceIn(0, size - 1)
    }
}

/**
 * 设置 → 阅读 → 长按菜单：按住一行（或右边的拖动把手）上下拖，调整第二行功能的顺序；关掉开关就不在菜单里显示。
 * 读屏（TalkBack）用户可以用「上移 / 下移」自定义操作调整顺序。还有：金句卡片是否同时存划线。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionMenuSettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { SelectionMenuPrefs(ctx) }
    var order by remember { mutableStateOf(prefs.order) }
    var hidden by remember { mutableStateOf(prefs.hidden) }
    var quoteMark by remember { mutableStateOf(prefs.quoteSavesMark) }
    // 拖动中：哪一项、手指已经挪了多少像素、每行多高
    var dragging by remember { mutableStateOf<MenuAction?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var rowHeight by remember { mutableFloatStateOf(0f) }

    fun moveBy(a: MenuAction, d: Int) {
        val i = order.indexOf(a)
        val l = Reorder.move(order, i, i + d)
        if (l !== order) { order = l; prefs.order = l }
    }
    fun startDrag(a: MenuAction) { dragging = a; dragOffset = 0f }
    fun dragBy(dy: Float) {
        val a = dragging ?: return
        dragOffset += dy
        val from = order.indexOf(a)
        if (from < 0) return
        val to = Reorder.targetIndex(from, dragOffset, rowHeight, order.size)
        if (to != from) {
            order = Reorder.move(order, from, to)
            // 这一行换了位置：偏移量减掉挪过的行数，手指下面始终是它
            dragOffset -= (to - from) * rowHeight
        }
    }
    fun endDrag() {
        if (dragging != null) prefs.order = order
        dragging = null
        dragOffset = 0f
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("长按菜单") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
        })
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState(), enabled = dragging == null)
            .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("第一行是划线（样式 + 4 种颜色），第二行是下面这些功能。按住一行上下拖动调整顺序，关掉开关就不在菜单里显示。",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(vertical = 4.dp)) {
                    order.forEach { a ->
                        key(a) {
                            val isDragging = dragging == a
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                    .onSizeChanged { if (it.height > 0) rowHeight = it.height.toFloat() }
                                    .zIndex(if (isDragging) 1f else 0f)
                                    .graphicsLayer {
                                        translationY = if (isDragging) dragOffset else 0f
                                        shadowElevation = if (isDragging) 8.dp.toPx() else 0f
                                    }
                                    .background(if (isDragging) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent, RoundedCornerShape(12.dp))
                                    .pointerInput(a) {
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = { startDrag(a) },
                                            onDrag = { change, amount -> change.consume(); dragBy(amount.y) },
                                            onDragEnd = { endDrag() },
                                            onDragCancel = { endDrag() },
                                        )
                                    }
                                    .semantics {
                                        customActions = listOf(
                                            CustomAccessibilityAction("${a.label}上移") { moveBy(a, -1); true },
                                            CustomAccessibilityAction("${a.label}下移") { moveBy(a, 1); true },
                                        )
                                    }
                                    .padding(start = 4.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // 拖动把手：按住马上就能拖（整行要长按一下才开始拖，免得和上下滚动冲突）
                                Box(
                                    Modifier.size(48.dp)
                                        .pointerInput(a) {
                                            detectDragGestures(
                                                onDragStart = { startDrag(a) },
                                                onDrag = { change, amount -> change.consume(); dragBy(amount.y) },
                                                onDragEnd = { endDrag() },
                                                onDragCancel = { endDrag() },
                                            )
                                        }
                                        .semantics { contentDescription = "按住拖动调整「${a.label}」的位置" },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Default.DragHandle, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Icon(a.icon, null, Modifier.size(22.dp))
                                Spacer(Modifier.width(12.dp))
                                Text(a.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                                Switch(checked = a !in hidden, onCheckedChange = { on ->
                                    hidden = if (on) hidden - a else hidden + a
                                    prefs.hidden = hidden
                                })
                            }
                        }
                    }
                }
            }
            TextButton(onClick = {
                order = MenuAction.defaultOrder; hidden = MenuAction.defaultHidden
                prefs.order = order; prefs.hidden = hidden
            }) { Text("恢复默认顺序") }
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("做金句卡片时同时存一条划线", style = MaterialTheme.typography.bodyLarge)
                        Text("卡片里的文字会出现在笔记里", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = quoteMark, onCheckedChange = { quoteMark = it; prefs.quoteSavesMark = it })
                }
            }
        }
    }
}
