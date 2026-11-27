package com.booknext.app.update

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.booknext.app.BuildConfig
import java.util.Locale

private fun mb(b: Long): String = String.format(Locale.US, "%.1f MB", b / 1024.0 / 1024.0)

/** 更新弹窗（放在最外层，任何页面都能显示） */
@Composable
fun UpdateDialog() {
    val ctx = LocalContext.current
    val visible by Updater.dialogVisible.collectAsState()
    val s by Updater.current.collectAsState()
    if (!visible) return
    val close = { Updater.dismiss(ctx) }
    val current = "当前版本 ${BuildConfig.VERSION_NAME}"
    val small = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    when (val st = s) {
        Updater.State.Idle -> {}
        Updater.State.Checking -> AlertDialog(
            onDismissRequest = close,
            title = { Text("检查更新") },
            text = {
                Column {
                    Text("正在检查…")
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = close) { Text("关闭") } },
        )
        Updater.State.UpToDate -> AlertDialog(
            onDismissRequest = close,
            title = { Text("已经是最新版本") },
            text = { Text(current) },
            confirmButton = { TextButton(onClick = close) { Text("好") } },
        )
        is Updater.State.Available -> AlertDialog(
            onDismissRequest = close,
            title = { Text("有新版本 ${st.release.versionName}") },
            text = { ReleaseText(st.release, current) },
            confirmButton = { TextButton(onClick = { Updater.download(ctx, st.release) }) { Text("更新（${mb(st.release.size)}）") } },
            dismissButton = { TextButton(onClick = close) { Text("以后再说") } },
        )
        is Updater.State.Downloading -> AlertDialog(
            onDismissRequest = close,
            title = { Text("正在下载 ${st.release.versionName}") },
            text = {
                Column {
                    val total = st.release.size.coerceAtLeast(1)
                    Text("${mb(st.done)} / ${mb(total)}")
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { (st.done.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    Text("可以先关掉这个窗口，下载会在后台继续。", style = small, color = muted)
                }
            },
            confirmButton = { TextButton(onClick = close) { Text("后台下载") } },
        )
        is Updater.State.Ready -> AlertDialog(
            onDismissRequest = close,
            title = { Text("新版本 ${st.release.versionName} 已下载") },
            text = {
                Column {
                    ReleaseText(st.release, current)
                    if (!Updater.canInstall(ctx)) {
                        Spacer(Modifier.height(8.dp))
                        Text("第一次更新需要允许 BookNext Reader「安装未知应用」：点「安装」会打开设置，打开开关后返回这里再点一次「安装」。", style = small, color = muted)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (!Updater.canInstall(ctx)) {
                        Updater.openInstallPermission(ctx)
                    } else {
                        Updater.install(ctx, st.file)?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show() }
                    }
                }) { Text("安装") }
            },
            dismissButton = { TextButton(onClick = close) { Text("稍后") } },
        )
        is Updater.State.Failed -> AlertDialog(
            onDismissRequest = close,
            title = { Text("检查更新失败") },
            text = { Text(st.message) },
            confirmButton = {
                val rel = st.release
                if (rel != null) TextButton(onClick = { Updater.download(ctx, rel) }) { Text("重试") }
                else TextButton(onClick = { Updater.check(ctx, manual = true) }) { Text("重试") }
            },
            dismissButton = { TextButton(onClick = close) { Text("关闭") } },
        )
    }
}

@Composable
private fun ReleaseText(r: ReaderRelease, current: String) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
        Text("$current → ${r.versionName}", style = MaterialTheme.typography.bodySmall, color = muted)
        if (r.notes.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(r.notes.trim(), style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(8.dp))
        Text("覆盖安装，书、进度、笔记和设置都会保留。", style = MaterialTheme.typography.bodySmall, color = muted)
    }
}
