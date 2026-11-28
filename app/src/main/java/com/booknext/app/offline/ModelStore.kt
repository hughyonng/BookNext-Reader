package com.booknext.app.offline

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** 一个模型在手机上的状态 */
sealed class ModelState {
    object NotDownloaded : ModelState()
    data class Downloading(val done: Long, val total: Long, val source: String, val eta: String?) : ModelState()
    data class Paused(val done: Long, val total: Long) : ModelState()
    object Verifying : ModelState()

    /** 正在从用户自己下载的文件导入（边复制边校验） */
    data class Importing(val done: Long, val total: Long, val fileName: String) : ModelState()
    object Ready : ModelState()
    data class Failed(val message: String, val done: Long) : ModelState()
}

/**
 * 模型文件管理（离线翻译和本机 AI 共用，App 级，离开设置页也接着下）：
 * - App 内下载：默认只在 Wi-Fi 下载（可在设置里允许流量）、断点续传、魔搭失败自动换 Hugging Face、下完校验 sha256、可暂停 / 取消；
 * - 自己下载后导入：从用户授权的文件夹或选的文件复制到 App 私有目录，边复制边算 sha256，对上才启用；
 * - 一键删除。文件放在 App 私有目录 files/<dirName>/，不进备份。
 */
abstract class ModelStore<M : ModelSpec>(
    protected val ctx: Context,
    private val dirName: String,
    val models: List<M>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    protected val dir: File get() = File(ctx.filesDir, dirName).apply { mkdirs() }
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val states by lazy { models.associate { it.id to MutableStateFlow(initialState(it)) } }
    private val jobs = HashMap<String, Job>()

    /** 开始下载时剩余空间低于建议值（下载失败时用来给更具体的说明） */
    @Volatile private var lowSpace = false

    /** 删除模型时通知推理引擎先释放（由引擎注册，避免互相注入） */
    @Volatile var onModelRemoved: ((M) -> Unit)? = null

    /** 允许用移动数据下载吗（各自的设置项） */
    protected abstract fun allowMetered(): Boolean

    /** 这个安装包能不能用这个模型（例如离线翻译要求 llama.cpp 版本对得上） */
    protected open fun canUse(model: M): Boolean = model.available

    /** 模型变成「可用 / 不可用」时调用（本机 AI 用它更新 AI 设置） */
    protected open fun onReadyChanged(model: M, ready: Boolean) {}

    fun state(model: M): StateFlow<ModelState> = states.getValue(model.id)

    fun modelFile(model: M) = File(dir, model.fileName)
    private fun partFile(model: M) = File(dir, model.fileName + ".part")
    private fun importFile(model: M) = File(dir, model.fileName + ".import")
    private fun okMarker(model: M) = File(dir, model.fileName + ".ok")

    /** 已下完（或导入完）、校验过 */
    fun isReady(model: M): Boolean =
        modelFile(model).length() == model.sizeBytes && okMarker(model).readTextOrNull()?.trim() == model.sha256

    private fun initialState(model: M): ModelState = when {
        isReady(model) -> ModelState.Ready
        partFile(model).length() > 0 -> ModelState.Paused(partFile(model).length(), model.sizeBytes)
        else -> ModelState.NotDownloaded
    }

    /** 手机现在用的是不是按流量计费的网络（移动数据、热点） */
    private fun isMetered(): Boolean = runCatching {
        (ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
    }.getOrDefault(true)

    private fun freeBytes(): Long = runCatching { android.os.StatFs(dir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)

    /** 开始或继续下载 */
    fun start(model: M) {
        if (!canUse(model)) { setState(model, ModelState.Failed(model.unavailableReason.ifBlank { "这个安装包不支持这个模型" }, 0)); return }
        if (jobs[model.id]?.isActive == true || isReady(model)) return
        // 空间只做友好提示、不拦截：真不够时下载会报「存储空间不够」（见 friendly）
        val free = freeBytes()
        lowSpace = free < model.needSpaceBytes - partFile(model).length().coerceIn(0, model.sizeBytes)
        if (lowSpace) Log.w("BookNext", "模型下载：剩余空间 ${ModelSizes.gbText(free)} 可能不够（建议 ${ModelSizes.gbText(model.needSpaceBytes)}）")
        if (isMetered() && !allowMetered()) {
            setState(model, ModelState.Failed("现在用的是移动数据。模型有 ${model.sizeText}，请连上 Wi-Fi 再下载（或在下面打开「允许用移动数据下载」）", partFile(model).length()))
            return
        }
        jobs[model.id] = scope.launch {
            try {
                download(model)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("BookNext", "模型下载失败：${model.fileName}", e)
                setState(model, ModelState.Failed(friendly(e, model), partFile(model).length()))
            }
        }
    }

    /** 暂停：留着已下的部分，下次接着下 */
    fun pause(model: M) {
        jobs.remove(model.id)?.cancel()
        setState(model, ModelState.Paused(partFile(model).length(), model.sizeBytes))
    }

    /** 取消：停下并删掉已下的部分（导入到一半的也删） */
    fun cancel(model: M) {
        jobs.remove(model.id)?.cancel()
        partFile(model).delete(); importFile(model).delete()
        setState(model, if (isReady(model)) ModelState.Ready else ModelState.NotDownloaded)
    }

    /** 删除已下好的模型（先让推理引擎释放） */
    fun delete(model: M) {
        jobs.remove(model.id)?.cancel()
        onModelRemoved?.invoke(model)
        modelFile(model).delete(); partFile(model).delete(); importFile(model).delete(); okMarker(model).delete()
        setState(model, ModelState.NotDownloaded)
        onReadyChanged(model, false)
    }

    /** 已占用的空间（字节） */
    fun usedBytes(model: M): Long = modelFile(model).length() + partFile(model).length() + importFile(model).length()

    protected fun setState(model: M, s: ModelState) { states.getValue(model.id).value = s }

    // ── 自己下载后导入 ──

    /**
     * 从用户授权的文件夹或选的文件导入 [model]：复制到 App 私有目录，边复制边算 sha256；
     * 大小和 sha256 都对上才启用，对不上删掉复制品并提示「文件不完整或版本不同」。
     */
    fun import(file: FoundFile, model: M) {
        if (!canUse(model)) { setState(model, ModelState.Failed(model.unavailableReason.ifBlank { "这个安装包不支持这个模型" }, 0)); return }
        if (jobs[model.id]?.isActive == true) return
        jobs[model.id] = scope.launch {
            val tmp = importFile(model)
            try {
                doImport(file, model, tmp)
            } catch (e: CancellationException) {
                tmp.delete()
                throw e
            } catch (e: InterruptedException) {
                // 用户点了「取消」：状态已经由 cancel() 设好，这里只清掉复制到一半的文件
                tmp.delete()
            } catch (e: Throwable) {
                tmp.delete()
                Log.w("BookNext", "模型导入失败：${file.name}", e)
                val msg = when {
                    e is ImportRejected -> e.message.orEmpty()
                    e.message.orEmpty().contains("No space", true) || e.message.orEmpty().contains("ENOSPC") ->
                        "手机存储空间不够：导入要先复制一份（${model.sizeText}），清理一些空间后再试"
                    e is SecurityException -> "没有读取这个文件的权限了：请在「自己下载模型」里重新授权文件夹，或用「选择文件导入」"
                    else -> "导入失败：${e.message ?: e.javaClass.simpleName}"
                }
                setState(model, ModelState.Failed(msg, 0))
            }
        }
    }

    private class ImportRejected(message: String) : IOException(message)

    private suspend fun doImport(file: FoundFile, model: M, tmp: File) {
        if (file.size >= 0 && file.size != model.sizeBytes) {
            throw ImportRejected(ModelImport.verify(file.size, "", model) ?: "文件大小不对")
        }
        val free = freeBytes()
        val need = (model.sizeBytes + model.sizeBytes / 2).coerceAtLeast(model.sizeBytes)
        if (free < need) {
            throw ImportRejected(
                "剩余空间不足：导入 ${model.label} 建议至少留 ${ModelSizes.gbText(need)}，现在只有 ${ModelSizes.gbText(free)}。没有开始复制。",
            )
        }
        setState(model, ModelState.Importing(0, model.sizeBytes, file.name))
        tmp.delete()
        val input = ctx.contentResolver.openInputStream(Uri.parse(file.uri)) ?: throw IOException("打不开这个文件")
        val ctxJob = coroutineContext
        var lastEmit = 0L
        val (size, sha) = input.use { inp ->
            FileOutputStream(tmp).use { out ->
                ModelImport.copyAndHash(inp, out,
                    onProgress = { done ->
                        val now = System.nanoTime()
                        if (now - lastEmit > 300_000_000L) {
                            lastEmit = now
                            setState(model, ModelState.Importing(done, model.sizeBytes, file.name))
                        }
                        if (done > model.sizeBytes) throw ImportRejected(ModelImport.verify(done, "", model) ?: "文件比预期大")
                    },
                    isActive = { ctxJob.isActive },
                )
            }
        }
        setState(model, ModelState.Verifying)
        ModelImport.verify(size, sha, model)?.let { throw ImportRejected(it) }
        install(model, tmp)
        Log.i("BookNext", "模型导入成功：${file.name} → ${model.fileName}")
    }

    // ── App 内下载 ──

    private suspend fun download(model: M) {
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
    private suspend fun fetch(model: M, source: ModelSource, part: File) {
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
    private suspend fun verifyAndInstall(model: M, part: File) {
        setState(model, ModelState.Verifying)
        if (part.length() != model.sizeBytes) throw IOException("文件大小不对（${part.length()} 字节），请重新下载")
        val ctxJob = coroutineContext
        val (_, sha) = part.inputStream().buffered(1 shl 20).use { ModelImport.copyAndHash(it, null, isActive = { ctxJob.isActive }) }
        if (!sha.equals(model.sha256, ignoreCase = true)) {
            part.delete()
            throw IOException("文件校验没通过（可能下载时出错），已删除，请重新下载")
        }
        install(model, part)
    }

    /** 校验过的文件改成正式文件名，写完成标记 */
    private fun install(model: M, verified: File) {
        Log.i("BookNext", "模型校验通过：${model.fileName}")
        val target = modelFile(model)
        target.delete()
        if (!verified.renameTo(target)) throw IOException("保存模型文件失败")
        okMarker(model).writeText(model.sha256)
        setState(model, ModelState.Ready)
        onReadyChanged(model, true)
    }

    private fun friendly(e: Exception, model: M): String {
        val m = e.message.orEmpty()
        return when {
            e is java.net.UnknownHostException -> "连不上下载服务器，请检查网络（魔搭和 Hugging Face 都试过了）；也可以用「自己下载模型」导入"
            e is java.net.SocketTimeoutException -> "网络太慢，下载超时了，点「继续」接着下"
            m.contains("No space", ignoreCase = true) || m.contains("ENOSPC") -> "手机存储空间不够，清理一些空间后点「继续下载」（已下的部分会保留）"
            lowSpace && e is IOException -> "下载失败：手机剩余空间可能不够（模型${model.sizeText}，下载和校验时要多留一点），清理后点「继续下载」"
            m.isNotBlank() -> m
            else -> "下载失败，点「继续」重试"
        }
    }
}

private fun File.readTextOrNull(): String? = runCatching { if (exists()) readText() else null }.getOrNull()
