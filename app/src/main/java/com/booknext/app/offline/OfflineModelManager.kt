package com.booknext.app.offline

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import com.booknext.app.ai.AiSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/** 一个离线模型在手机上的状态 */
sealed class ModelState {
    object NotDownloaded : ModelState()
    data class Downloading(val done: Long, val total: Long, val source: String, val eta: String?) : ModelState()
    data class Paused(val done: Long, val total: Long) : ModelState()
    object Verifying : ModelState()
    object Ready : ModelState()
    data class Failed(val message: String, val done: Long) : ModelState()
}

/**
 * 离线翻译模型的下载管理（App 级，离开设置页也接着下）：
 * 只在 Wi-Fi 下载（可在设置里允许流量）、下载前查剩余空间、断点续传、魔搭失败自动换 Hugging Face、
 * 下完校验 sha256、可暂停 / 取消、一键删除。
 * 文件放在 App 私有目录 files/offline_mt/，不进备份。
 */
@Singleton
class OfflineModelManager @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val settings: AiSettings,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dir: File get() = File(ctx.filesDir, "offline_mt").apply { mkdirs() }
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val states = OfflineModels.ALL.associate { it.id to MutableStateFlow(initialState(it)) }
    private val jobs = HashMap<String, Job>()

    /** 开始下载时剩余空间低于建议值（下载失败时用来给更具体的说明） */
    @Volatile private var lowSpace = false

    /** 删除模型时通知翻译引擎先释放（由 OfflineTranslator 注册，避免互相注入） */
    @Volatile var onModelRemoved: ((OfflineModel) -> Unit)? = null

    fun state(model: OfflineModel): StateFlow<ModelState> = states.getValue(model.id)

    fun modelFile(model: OfflineModel) = File(dir, model.fileName)
    private fun partFile(model: OfflineModel) = File(dir, model.fileName + ".part")
    private fun okMarker(model: OfflineModel) = File(dir, model.fileName + ".ok")

    /** 已下完、校验过、文件头改好 */
    fun isReady(model: OfflineModel): Boolean =
        modelFile(model).length() == model.sizeBytes && okMarker(model).readTextOrNull()?.trim() == model.sha256

    private fun initialState(model: OfflineModel): ModelState = when {
        isReady(model) -> ModelState.Ready
        partFile(model).length() > 0 -> ModelState.Paused(partFile(model).length(), model.sizeBytes)
        else -> ModelState.NotDownloaded
    }

    /** 手机现在用的是不是按流量计费的网络（移动数据、热点） */
    private fun isMetered(): Boolean = runCatching {
        (ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
    }.getOrDefault(true)

    /** 开始或继续下载 */
    fun start(model: OfflineModel) {
        if (!OfflineModels.usable(model)) { setState(model, ModelState.Failed(model.unavailableReason.ifBlank { "这个安装包不支持这个模型" }, 0)); return }
        if (jobs[model.id]?.isActive == true || isReady(model)) return
        // 空间只做友好提示、不拦截：真不够时下载会报「存储空间不够」（见 friendly）
        val free = runCatching { android.os.StatFs(dir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
        lowSpace = !OfflineModels.spaceEnough(free, model, partFile(model).length())
        if (lowSpace) Log.w("BookNext", "离线模型：剩余空间 ${OfflineModel.gbText(free)} 可能不够（建议 ${OfflineModel.gbText(model.needSpaceBytes)}）")
        if (isMetered() && !settings.offlineAllowMetered) {
            setState(model, ModelState.Failed("现在用的是移动数据。模型有 ${model.sizeText}，请连上 Wi-Fi 再下载（或在下面打开「允许用移动数据下载」）", partFile(model).length()))
            return
        }
        jobs[model.id] = scope.launch {
            try {
                download(model)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("BookNext", "离线模型下载失败", e)
                setState(model, ModelState.Failed(friendly(e), partFile(model).length()))
            }
        }
    }

    /** 暂停：留着已下的部分，下次接着下 */
    fun pause(model: OfflineModel) {
        jobs.remove(model.id)?.cancel()
        setState(model, ModelState.Paused(partFile(model).length(), model.sizeBytes))
    }

    /** 取消：停下并删掉已下的部分 */
    fun cancel(model: OfflineModel) {
        jobs.remove(model.id)?.cancel()
        partFile(model).delete()
        setState(model, ModelState.NotDownloaded)
    }

    /** 删除已下好的模型（先让翻译引擎释放） */
    fun delete(model: OfflineModel) {
        jobs.remove(model.id)?.cancel()
        onModelRemoved?.invoke(model)
        modelFile(model).delete(); partFile(model).delete(); okMarker(model).delete()
        setState(model, ModelState.NotDownloaded)
    }

    /** 已占用的空间（字节） */
    fun usedBytes(model: OfflineModel): Long = modelFile(model).length() + partFile(model).length()

    private fun setState(model: OfflineModel, s: ModelState) { states.getValue(model.id).value = s }

    private suspend fun download(model: OfflineModel) {
        val part = partFile(model)
        var src = 0
        var lastError: Exception? = null
        while (true) {
            coroutineContext.ensureActive()
            val source = model.sources[src]
            try {
                fetch(model, source, part)
                lastError = null
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                Log.w("BookNext", "从${source.name}下载失败，准备换源", e)
                src = DownloadMath.nextSource(model.sources.size, src) ?: break
            }
        }
        lastError?.let { throw it }
        verifyAndInstall(model, part)
    }

    /** 从一个源下载到 .part（能续传就续传） */
    private suspend fun fetch(model: OfflineModel, source: ModelSource, part: File) {
        var offset = DownloadMath.resumeOffset(part.length(), model.sizeBytes)
        if (offset == 0L) part.delete()
        if (offset == model.sizeBytes) return
        val req = Request.Builder().url(source.url).header("User-Agent", "BookNext-Reader")
            .apply { DownloadMath.rangeHeader(offset)?.let { header("Range", it) } }.build()
        client.newCall(req).execute().use { resp ->
            when (DownloadMath.classify(resp.code, offset)) {
                DownloadMath.Reply.DONE -> return
                DownloadMath.Reply.FAIL -> throw IOException("${source.name}返回 ${resp.code}")
                DownloadMath.Reply.RESTART -> { part.delete(); offset = 0 }
                DownloadMath.Reply.APPEND -> Unit
            }
            val body = resp.body ?: throw IOException("${source.name}没有返回内容")
            FileOutputStream(part, offset > 0).use { out ->
                val input = body.byteStream()
                val buf = ByteArray(256 * 1024)
                var done = offset
                var lastEmit = 0L
                var speedT = System.nanoTime(); var speedB = done; var bps = 0.0
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (done > model.sizeBytes) throw IOException("下载的文件比预期大，可能下错了")
                    val now = System.nanoTime()
                    if (now - speedT > 2_000_000_000L) { bps = (done - speedB) * 1e9 / (now - speedT); speedT = now; speedB = done }
                    if (now - lastEmit > 300_000_000L) {
                        lastEmit = now
                        setState(model, ModelState.Downloading(done, model.sizeBytes, source.name, DownloadMath.etaText(model.sizeBytes - done, bps)))
                    }
                }
                if (done < model.sizeBytes) throw IOException("网络中断，已下 ${DownloadMath.sizeLine(done, model.sizeBytes)}")
            }
        }
    }

    /** 校验 sha256 → 改名 → 写完成标记 */
    private suspend fun verifyAndInstall(model: OfflineModel, part: File) {
        setState(model, ModelState.Verifying)
        if (part.length() != model.sizeBytes) throw IOException("文件大小不对（${part.length()} 字节），请重新下载")
        val sha = sha256(part)
        if (!sha.equals(model.sha256, ignoreCase = true)) {
            part.delete()
            throw IOException("文件校验没通过（可能下载时出错），已删除，请重新下载")
        }
        Log.i("BookNext", "离线模型校验通过：${model.fileName}")
        val target = modelFile(model)
        target.delete()
        if (!part.renameTo(target)) throw IOException("保存模型文件失败")
        okMarker(model).writeText(model.sha256)
        setState(model, ModelState.Ready)
    }

    private suspend fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().buffered(1 shl 20).use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                coroutineContext.ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun friendly(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            e is java.net.UnknownHostException -> "连不上下载服务器，请检查网络（魔搭和 Hugging Face 都试过了）"
            e is java.net.SocketTimeoutException -> "网络太慢，下载超时了，点「继续」接着下"
            m.contains("No space", ignoreCase = true) || m.contains("ENOSPC") -> "手机存储空间不够，清理一些空间后点「继续下载」（已下的部分会保留）"
            lowSpace && e is IOException -> "下载失败：手机剩余空间可能不够（模型约 1～2 GB，下载和校验时要多留一点），清理后点「继续下载」"
            m.isNotBlank() -> m
            else -> "下载失败，点「继续」重试"
        }
    }
}

private fun File.readTextOrNull(): String? = runCatching { if (exists()) readText() else null }.getOrNull()
