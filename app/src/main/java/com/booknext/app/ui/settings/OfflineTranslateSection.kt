package com.booknext.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.booknext.app.ai.AiSettings
import com.booknext.app.offline.DownloadMath
import com.booknext.app.offline.LlamaNative
import com.booknext.app.offline.ModelState
import com.booknext.app.offline.NativeStatus
import com.booknext.app.offline.OfflineModel
import com.booknext.app.offline.OfflineModelManager
import com.booknext.app.offline.OfflineModels
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class OfflineTranslateViewModel @Inject constructor(
    private val manager: OfflineModelManager,
    private val settings: AiSettings,
) : ViewModel() {
    fun state(m: OfflineModel): StateFlow<ModelState> = manager.state(m)
    fun start(m: OfflineModel) { settings.offlineModelId = m.id; manager.start(m) }
    fun pause(m: OfflineModel) = manager.pause(m)
    fun cancel(m: OfflineModel) = manager.cancel(m)
    fun delete(m: OfflineModel) = manager.delete(m)

    private val _prefer = MutableStateFlow(settings.preferOffline)
    val prefer: StateFlow<Boolean> = _prefer
    fun setPrefer(v: Boolean) { settings.preferOffline = v; _prefer.value = v }

    private val _metered = MutableStateFlow(settings.offlineAllowMetered)
    val metered: StateFlow<Boolean> = _metered
    fun setMetered(v: Boolean) { settings.offlineAllowMetered = v; _metered.value = v }

    /** 引擎在这台手机上能不能用（不加载模型，只看安装包和处理器） */
    val engineNote: String? get() = when (LlamaNative.status) {
        NativeStatus.Ready -> null
        NativeStatus.MissingLibrary -> "这个版本的安装包里没有离线翻译引擎"
        NativeStatus.UnsupportedCpu -> "这台手机的处理器太旧（缺少点积 / 8 位矩阵乘指令），跑不了离线翻译"
    }
}

/** 我的 → 设置 → AI 助手 里的「离线翻译」一节 */
@Composable
fun OfflineTranslateSection(vm: OfflineTranslateViewModel = hiltViewModel()) {
    val prefer by vm.prefer.collectAsState()
    val metered by vm.metered.collectAsState()
    var confirmDelete by remember { mutableStateOf<OfflineModel?>(null) }

    Text("离线翻译", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { contentDescription = "离线翻译设置" })
    Text("下载腾讯混元 Hy-MT3 翻译模型后，没网也能翻译（支持 102 种语言），文字不离开手机。查词时只给译文，读音、例句仍要 AI 助手。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    vm.engineNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }

    OfflineModels.ALL.forEach { m -> ModelCard(m, vm, onDelete = { confirmDelete = m }) }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("优先用离线翻译", style = MaterialTheme.typography.bodyMedium)
            Text("顺序变成 离线翻译 → AI 助手 → 谷歌翻译", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = prefer, onCheckedChange = { vm.setPrefer(it) }, modifier = Modifier.semantics { contentDescription = "优先用离线翻译" })
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("允许用移动数据下载", style = MaterialTheme.typography.bodyMedium)
            Text("默认只在 Wi-Fi 下载，模型有 1～2 GB", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = metered, onCheckedChange = { vm.setMetered(it) }, modifier = Modifier.semantics { contentDescription = "允许用移动数据下载" })
    }

    confirmDelete?.let { m ->
        AlertDialog(onDismissRequest = { confirmDelete = null },
            title = { Text("删除离线翻译模型？") },
            text = { Text("删除后离线翻译不能用，要用时再下载（${m.sizeText}）。") },
            confirmButton = { TextButton(onClick = { vm.delete(m); confirmDelete = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } })
    }
}

@Composable
private fun ModelCard(m: OfflineModel, vm: OfflineTranslateViewModel, onDelete: () -> Unit) {
    val st by vm.state(m).collectAsState()
    OutlinedCard(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().semantics { contentDescription = "离线模型 ${m.label}" }) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${m.label}（${m.sizeText}）", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                if (st is ModelState.Ready) Text("已下载", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            Text(m.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!OfflineModels.usable(m)) {
                Text("暂不提供：${m.unavailableReason}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            when (val s = st) {
                is ModelState.Downloading -> {
                    LinearProgressIndicator(progress = { DownloadMath.fraction(s.done, s.total) }, modifier = Modifier.fillMaxWidth())
                    Text("正在从${s.source}下载 · ${DownloadMath.sizeLine(s.done, s.total)}" + (s.eta?.let { " · 还要$it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.pause(m) }) { Text("暂停") }
                        TextButton(onClick = { vm.cancel(m) }) { Text("取消") }
                    }
                }
                is ModelState.Paused -> {
                    LinearProgressIndicator(progress = { DownloadMath.fraction(s.done, s.total) }, modifier = Modifier.fillMaxWidth())
                    Text("已暂停 · ${DownloadMath.sizeLine(s.done, s.total)}", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.start(m) }) { Text("继续") }
                        TextButton(onClick = { vm.cancel(m) }) { Text("取消") }
                    }
                }
                ModelState.Verifying -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("正在校验文件…", style = MaterialTheme.typography.bodySmall)
                }
                ModelState.Ready -> OutlinedButton(onClick = onDelete) { Text("删除模型") }
                is ModelState.Failed -> {
                    Text(s.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    Button(onClick = { vm.start(m) }) { Text(if (s.done > 0) "继续下载" else "下载") }
                }
                ModelState.NotDownloaded -> {
                    Text("会占用${m.sizeText}，下载和校验时建议空出${OfflineModel.gbText(m.needSpaceBytes)}；默认只在 Wi-Fi 下载",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = { vm.start(m) }, modifier = Modifier.semantics { contentDescription = "下载${m.label}" }) { Text("下载（${m.sizeText}）") }
                }
            }
        }
    }
}
