package com.booknext.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.booknext.app.ui.reader.MenuAction
import com.booknext.app.ui.reader.SelectionMenuPrefs

/** 设置 → 阅读 → 长按菜单：调整第二行功能的顺序、隐藏不用的；金句卡片是否同时存划线 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionMenuSettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { SelectionMenuPrefs(ctx) }
    var order by remember { mutableStateOf(prefs.order) }
    var hidden by remember { mutableStateOf(prefs.hidden) }
    var quoteMark by remember { mutableStateOf(prefs.quoteSavesMark) }
    fun move(i: Int, d: Int) {
        val j = i + d
        if (j !in order.indices) return
        val l = order.toMutableList(); val t = l[i]; l[i] = l[j]; l[j] = t
        order = l; prefs.order = l
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text("长按菜单") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
        })
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("第一行是划线（样式 + 4 种颜色），第二行是下面这些功能。用箭头调整顺序，关掉开关就不在菜单里显示。",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(vertical = 4.dp)) {
                    order.forEachIndexed { i, a ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(a.icon, null, Modifier.size(22.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(a.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            IconButton(onClick = { move(i, -1) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, contentDescription = "${a.label}上移") }
                            IconButton(onClick = { move(i, 1) }, enabled = i < order.size - 1) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = "${a.label}下移") }
                            Switch(checked = a !in hidden, onCheckedChange = { on ->
                                hidden = if (on) hidden - a else hidden + a
                                prefs.hidden = hidden
                            })
                        }
                    }
                }
            }
            TextButton(onClick = {
                order = MenuAction.entries.toList(); hidden = emptySet(); prefs.order = order; prefs.hidden = hidden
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
