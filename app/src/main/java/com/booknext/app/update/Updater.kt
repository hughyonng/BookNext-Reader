package com.booknext.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.booknext.app.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** 服务器上阅读器的最新版本（GitHub 打完正式版、虚拟手机测试通过后自动上传） */
data class ReaderRelease(val versionCode: Int, val versionName: String, val size: Long, val sha256: String, val notes: String)

/**
 * 在线更新（和 BookNext Cloud 分开，不需要登录）：
 *  - GET https://api.smarthugh.ccwu.cc/api/reader/latest 查最新版本
 *  - GET https://api.smarthugh.ccwu.cc/api/reader/apk    下载安装包（校验 SHA-256）后交给系统安装
 * 正式版打开时自动查一次；有新版本弹窗，点「以后再说」的版本不再自动弹。「我的」里可以手动检查。
 * 同一个签名，覆盖安装，书和笔记都保留。
 */
object Updater {
    const val SERVER = "https://api.smarthugh.ccwu.cc"

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val release: ReaderRelease) : State
        data class Downloading(val release: ReaderRelease, val done: Long) : State
        data class Ready(val release: ReaderRelease, val file: File) : State
        data class Failed(val message: String, val release: ReaderRelease?) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val state = MutableStateFlow<State>(State.Idle)
    val current: StateFlow<State> = state.asStateFlow()

    private val visible = MutableStateFlow(false)
    val dialogVisible: StateFlow<Boolean> = visible.asStateFlow()

    private var autoChecked = false
    private var job: Job? = null

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("booknext_update", Context.MODE_PRIVATE)

    fun dismiss(ctx: Context) {
        visible.value = false
        when (val s = state.value) {
            is State.Available -> prefs(ctx).edit().putInt("skip_update", s.release.versionCode).apply()
            is State.Failed, State.UpToDate -> state.value = State.Idle
            else -> {}
        }
    }

    /** manual = 用户点了「检查更新」：已是最新也提示，并且忽略「以后再说」 */
    fun check(ctx: Context, manual: Boolean) {
        val app = ctx.applicationContext
        if (!manual && autoChecked) return
        autoChecked = true
        if (state.value is State.Downloading || state.value is State.Checking) {
            if (manual) visible.value = true
            return
        }
        job?.cancel()
        job = scope.launch {
            state.value = State.Checking
            if (manual) visible.value = true
            try {
                val o = withContext(Dispatchers.IO) {
                    val req = Request.Builder().url("$SERVER/api/reader/latest").get().build()
                    http.newCall(req).execute().use { r ->
                        if (!r.isSuccessful) throw IOException("服务器返回 ${r.code}")
                        JSONObject(r.body?.string() ?: "{}")
                    }
                }
                if (!o.optBoolean("available")) {
                    state.value = State.UpToDate
                    return@launch
                }
                val rel = ReaderRelease(
                    versionCode = o.optInt("versionCode"),
                    versionName = o.optString("versionName"),
                    size = o.optLong("size"),
                    sha256 = o.optString("sha256"),
                    notes = o.optString("notes"),
                )
                if (rel.versionCode <= BuildConfig.VERSION_CODE) {
                    state.value = State.UpToDate
                    withContext(Dispatchers.IO) { cleanup(app) }
                    return@launch
                }
                val ready = apkFile(app, rel)
                val ok = withContext(Dispatchers.IO) { ready.exists() && ready.length() == rel.size && sha256(ready) == rel.sha256 }
                state.value = if (ok) State.Ready(rel, ready) else State.Available(rel)
                if (manual || prefs(app).getInt("skip_update", 0) != rel.versionCode) visible.value = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                state.value = if (manual) State.Failed(describe(e), null) else State.Idle
            }
        }
    }

    private fun dir(ctx: Context): File = File(ctx.cacheDir, "updates").also { it.mkdirs() }

    private fun apkFile(ctx: Context, rel: ReaderRelease): File = File(dir(ctx), "BookNext-${rel.versionCode}.apk")

    /** 删掉已经装过的旧安装包 */
    private fun cleanup(ctx: Context) {
        dir(ctx).listFiles()?.forEach { f ->
            val code = f.name.removePrefix("BookNext-").removeSuffix(".part").removeSuffix(".apk").toIntOrNull()
            if (code == null || code <= BuildConfig.VERSION_CODE) f.delete()
        }
    }

    fun download(ctx: Context, rel: ReaderRelease) {
        val app = ctx.applicationContext
        if (state.value is State.Downloading) return
        visible.value = true
        job?.cancel()
        job = scope.launch {
            state.value = State.Downloading(rel, 0)
            val dst = apkFile(app, rel)
            val part = File(dst.path + ".part")
            try {
                withContext(Dispatchers.IO) {
                    val req = Request.Builder().url("$SERVER/api/reader/apk").get().build()
                    http.newCall(req).execute().use { r ->
                        if (!r.isSuccessful) throw IOException("服务器返回 ${r.code}")
                        val body = r.body ?: throw IOException("服务器没有返回内容")
                        part.outputStream().use { out ->
                            body.byteStream().use { ins ->
                                val buf = ByteArray(128 * 1024)
                                var done = 0L
                                var last = 0L
                                while (true) {
                                    val n = ins.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    done += n
                                    val now = System.currentTimeMillis()
                                    if (now - last > 200) {
                                        last = now
                                        state.value = State.Downloading(rel, done)
                                    }
                                }
                            }
                        }
                    }
                    if (rel.sha256.isNotBlank() && sha256(part) != rel.sha256) {
                        part.delete()
                        throw IOException("安装包校验失败，请重试")
                    }
                    dst.delete()
                    if (!part.renameTo(dst)) throw IOException("无法保存安装包")
                }
                state.value = State.Ready(rel, dst)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                part.delete()
                state.value = State.Failed(describe(e), rel)
            }
        }
    }

    /** Android 8 以上要先允许「安装未知应用」 */
    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(ctx: Context) {
        val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(i) }
    }

    /** 交给系统安装器；返回 null 表示已打开，否则是错误说明 */
    fun install(ctx: Context, file: File): String? {
        if (!file.exists()) return "安装包不见了，请重新下载"
        return try {
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", file)
            val i = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            null
        } catch (e: Exception) {
            "无法打开系统安装器：${e.message}"
        }
    }

    private fun describe(e: Exception): String = when (e) {
        is UnknownHostException -> "连不上服务器，请检查网络"
        is SocketTimeoutException -> "网络超时，请稍后再试"
        is IOException -> e.message ?: "网络出错"
        else -> e.message ?: "检查更新失败"
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }
}
