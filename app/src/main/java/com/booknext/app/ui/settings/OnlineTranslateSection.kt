package com.booknext.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.ai.AiSettings
import com.booknext.app.data.remote.OnlineService
import com.booknext.app.data.remote.OnlineTranslator
import com.booknext.app.data.remote.SpeedResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class OnlineTranslateViewModel @Inject constructor(
    private val settings: AiSettings,
    private val online: OnlineTranslator,
) : ViewModel() {
    private val _service = MutableStateFlow(OnlineService.of(settings.onlineService))
    val service: StateFlow<OnlineService> = _service
    fun choose(s: OnlineService) { settings.onlineService = s.key; _service.value = s }

    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing
    private val _results = MutableStateFlow<List<SpeedResult>>(emptyList())
    val results: StateFlow<List<SpeedResult>> = _results

    /** 测速：两家各请求一次（一家失败不影响另一家） */
    fun speedTest() {
        if (_testing.value) return
        _testing.value = true
        _results.value = emptyList()
        viewModelScope.launch {
            val out = ArrayList<SpeedResult>()
            for (s in OnlineService.entries) {
                val r = runCatching { online.speedTest(s) }.getOrElse { SpeedResult(s, null, it.message ?: "出错了") }
                out += r
                _results.value = out.toList()
                android.util.Log.i("BookNext", "在线翻译测速：${s.label} " + (r.millis?.let { "${it} 毫秒" } ?: "失败（${r.error}）"))
            }
            _testing.value = false
        }
    }
}

/** 我的 → 设置 → AI 助手 里的「通用翻译（微软 / 谷歌）」一节：选微软（默认）或谷歌，测速（第八批前叫「在线翻译」） */
@Composable
fun OnlineTranslateSection(vm: OnlineTranslateViewModel = hiltViewModel()) {
    val service by vm.service.collectAsState()
    val testing by vm.testing.collectAsState()
    val results by vm.results.collectAsState()

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "通用翻译",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f).semantics { contentDescription = "通用翻译设置" },
        )
        OutlinedButton(onClick = { vm.speedTest() }, enabled = !testing) {
            Text(if (testing) "测速中…" else "测速")
        }
    }
    Text(
        "免费，不要 Key。首选服务连不上时会自动改用另一家。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.selectableGroup()) {
            OnlineService.entries.forEachIndexed { index, s ->
                Row(
                    Modifier.fillMaxWidth()
                        .selectable(selected = service == s, onClick = { vm.choose(s) }, role = Role.RadioButton)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = service == s, onClick = null)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(s.label, style = MaterialTheme.typography.bodyLarge)
                            if (s == OnlineService.MICROSOFT) {
                                Spacer(Modifier.width(7.dp))
                                Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                                    Text(
                                        "默认",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                        Text(
                            if (s == OnlineService.MICROSOFT) "必应网页翻译，国内一般能直接连" else "国内要开代理才能用",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (index < OnlineService.entries.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 50.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
            }
        }
    }
    if (testing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
    results.forEach { r ->
        val ok = r.millis != null
        Text(
            if (ok) "${r.service.label}：${SpeedText.format(r.millis!!)}" else "${r.service.label}：失败（${r.error}）",
            style = MaterialTheme.typography.bodySmall,
            color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { contentDescription = "测速结果 ${r.service.label}" },
        )
    }
}

/** 测速用时的显示（纯计算，可单元测试） */
object SpeedText {
    /** 1 秒以内显示毫秒，否则显示 1 位小数的秒 */
    fun format(millis: Long): String = if (millis < 1000) "$millis 毫秒" else String.format(java.util.Locale.ROOT, "%.1f 秒", millis / 1000.0)
}
