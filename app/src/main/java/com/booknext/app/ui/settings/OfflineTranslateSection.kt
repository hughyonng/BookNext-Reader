package com.booknext.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.offline.ModelFormat
import dagger.hilt.android.qualifiers.ApplicationContext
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
    @ApplicationContext ctx: Context,
    private val manager: OfflineModelManager,
    private val settings: AiSettings,
) : ViewModel() {
    /** 自己下载模型后导入（只认 .gguf） */
    val importer = ModelImporter(ctx, manager, ModelFormat.GGUF, viewModelScope)

    fun state(m: OfflineModel): StateFlow<ModelState> = manager.state(m)
    fun start(m: OfflineModel) { settings.offlineModelId = m.id; _chosen.value = m.id; manager.start(m) }
    fun pause(m: OfflineModel) = manager.pause(m)
    fun cancel(m: OfflineModel) = manager.cancel(m)
    fun delete(m: OfflineModel) = manager.delete(m)

    /** 选用的版本：页面上选「混元翻译」时用它（第八批） */
    private val _chosen = MutableStateFlow(OfflineModels.chosen(settings.offlineModelId).id)
    val chosen: StateFlow<String> = _chosen
    fun choose(m: OfflineModel) { settings.offlineModelId = m.id; _chosen.value = m.id }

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

/**
 * 我的 → 设置 → AI 助手 里的「混元翻译（离线）」一节。
 * 第八批（11-27）去掉了「优先用离线翻译」开关：这里只管选哪个版本、下载和删除，用不用在翻译页的「AI 引擎」里选。
 */
@Composable
fun OfflineTranslateSection(vm: OfflineTranslateViewModel = hiltViewModel()) {
    val chosen by vm.chosen.collectAsState()
    val metered by vm.metered.collectAsState()
    var confirmDelete by remember { mutableStateOf<OfflineModel?>(null) }

    Text("混元翻译（离线）", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { contentDescription = "混元翻译设置" })
    Text(
        "下载 Hy-MT3 后，没网也能翻译 102 种语言，文字不离开手机。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    vm.engineNote?.let { note ->
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.WarningAmber, null, Modifier.size(17.dp))
                Text(note, style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    OfflineModels.ALL.forEach { m ->
        val st by vm.state(m).collectAsState()
        ModelCardView(
            m = m, st = st, descPrefix = "离线模型", usableHere = OfflineModels.usable(m),
            onStart = { vm.start(m) }, onPause = { vm.pause(m) }, onCancel = { vm.cancel(m) }, onDelete = { confirmDelete = m },
            chosen = chosen == m.id, onChoose = { vm.choose(m) },
        )
    }

    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("允许用移动数据下载", style = MaterialTheme.typography.bodyMedium)
                Text("默认只在 Wi-Fi 下载，模型有 1～2 GB", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = metered, onCheckedChange = { vm.setMetered(it) }, modifier = Modifier.semantics { contentDescription = "允许用移动数据下载" })
        }
    }

    ModelImportPanel(vm.importer, "混元翻译：自己下载模型")

    confirmDelete?.let { m ->
        AlertDialog(onDismissRequest = { confirmDelete = null },
            title = { Text("删除混元翻译模型？") },
            text = { Text("删除后混元翻译不能用，要用时再下载（${m.sizeText}）。") },
            confirmButton = { TextButton(onClick = { vm.delete(m); confirmDelete = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } })
    }
}
