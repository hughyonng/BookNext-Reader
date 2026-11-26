package com.booknext.app.localai

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import com.booknext.app.ai.AiChunk
import com.booknext.app.ai.AiSettings
import com.booknext.app.ai.ChatMessage
import com.booknext.app.ai.TextGenerator
import com.booknext.app.offline.ModelSizes
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/** 本机模型现在能不能用；不能用时 [reason] 是给用户看的中文原因 */
data class LocalAvailability(val ready: Boolean, val reason: String? = null)

/** 设置页显示用：模型加载情况和用的是显卡还是处理器 */
data class LocalStatus(
    val loadedId: String? = null,
    val loading: Boolean = false,
    /** true = 显卡，false = 处理器，null = 还没加载 */
    val onGpu: Boolean? = null,
    val note: String? = null,
)

/**
 * 本机 AI（第 3 轮第 8 项）：谷歌 LiteRT-LM + Gemma 4，在手机上离线跑。
 * - 第一次用时在后台加载模型（几秒到十几秒），之后常驻；删模型、换模型时释放；
 * - 默认用显卡算；显卡加载失败、或第一次回答还没出字就出错（例如缺 OpenCL 驱动），自动改用处理器重来，并记住，之后直接用处理器；
 * - 内存不够只提示、不拦着；任何错误都转成中文提示，不让 App 闪退；
 * - 所有 LiteRT-LM 调用都在一个专用后台线程上（官方要求）。
 */
@Singleton
class LocalLlm @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val models: LocalModelManager,
    private val settings: AiSettings,
) {
    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "BookNext-LiteRT").apply { isDaemon = true } }
    private val dispatcher = thread.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Mutex()
    private var runtime: LiteRtRuntime? = null
    @Volatile private var lastAvail = Long.MAX_VALUE

    private val _status = MutableStateFlow(LocalStatus())
    val status: StateFlow<LocalStatus> = _status

    init {
        models.onModelRemoved = { m -> if (runtime?.modelPath == models.modelFile(m).absolutePath) release() }
    }

    /** 用户选的本机模型 */
    val model: LocalModel get() = LocalModels.chosen(settings.localModelId)

    fun availability(): LocalAvailability {
        val m = model
        return if (models.isReady(m)) LocalAvailability(true)
        else LocalAvailability(false, "还没有下载本机模型「${m.label}」（设置 → AI 助手 → 本机模型：在 App 里下载，或自己下载后导入）")
    }

    /** 解读 / 问书 / 章节工具 / 追问 / 查词用的生成器 */
    fun generator(): TextGenerator {
        val m = model
        return LocalGenerator(this, label = "本机模型 · ${m.label}", cacheTag = "local/" + m.id)
    }

    /** 释放模型（删除、换模型、用户关掉本机模型时）；正在生成的回答会先停下 */
    fun release() {
        scope.launch {
            lock.withLock {
                runtime?.close()
                runtime = null
                _status.value = LocalStatus(note = _status.value.note)
            }
        }
    }

    /** 设置页「再试显卡」：清掉「显卡不可用」的记录，下次加载先试显卡 */
    fun retryGpu() {
        settings.localGpuBroken = false
        _status.value = _status.value.copy(note = null)
        release()
    }

    internal fun stream(messages: List<ChatMessage>, maxTokens: Int?): Flow<AiChunk> = flow {
        val av = availability()
        if (!av.ready) { emit(AiChunk.Failed(av.reason ?: "本机模型还不能用", false)); return@flow }
        val m = model
        val maxOut = (maxTokens ?: LocalPrompt.DEFAULT_MAX_OUTPUT).coerceIn(64, m.contextTokens / 2)
        val parts = LocalPrompt.fit(LocalPrompt.split(messages), m.contextTokens, maxOut)
        if (parts.last.isBlank()) { emit(AiChunk.Failed("没有要问的内容", false)); return@flow }
        lock.withLock {
            var retried = false
            var fellBack = false
            while (true) {
                val rt = try {
                    ensureLoaded(m, preferGpu = !settings.localGpuBroken)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w("BookNext", "本机模型加载失败（${if (settings.localGpuBroken) "处理器" else "显卡"}）", e)
                    if (!settings.localGpuBroken && !retried) {
                        // 显卡加载不了：记住，改用处理器再加载一次
                        settings.localGpuBroken = true; retried = true; fellBack = true
                        continue
                    }
                    emit(AiChunk.Failed(LocalPrompt.friendly(e, m, lastAvail), false))
                    return@withLock
                }
                var gotText = false
                var error: Throwable? = null
                val answer = try { rt.answer(parts, maxOut) } catch (e: Throwable) { error = e; null }
                if (answer != null) {
                    try {
                        answer.stream().collect { s -> gotText = true; emit(AiChunk.Text(s)) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        error = e
                    } finally {
                        answer.close()
                    }
                }
                val err = error
                if (err == null) {
                    if (fellBack) emit(AiChunk.Text("\n\n（这台手机的显卡跑不了本机模型，已改用处理器，会慢一些）"))
                    emit(AiChunk.Done)
                    return@withLock
                }
                Log.w("BookNext", "本机模型回答出错（${if (rt.onGpu) "显卡" else "处理器"}，已出字=$gotText）", err)
                if (LocalPrompt.shouldRetryOnCpu(rt.onGpu, gotText, retried)) {
                    // 显卡能加载但算不了（常见是缺 OpenCL）：释放，记住，改用处理器重来一次
                    runtime?.close(); runtime = null
                    settings.localGpuBroken = true; retried = true; fellBack = true
                    continue
                }
                emit(AiChunk.Failed(LocalPrompt.friendly(err, m, lastAvail), gotText))
                return@withLock
            }
        }
    }.flowOn(dispatcher)

    /** 在专用线程上调用：模型没加载、或加载的不是这个模型 / 这种算法时重新加载 */
    private fun ensureLoaded(m: LocalModel, preferGpu: Boolean): LiteRtRuntime {
        val path = models.modelFile(m).absolutePath
        runtime?.let { if (it.modelPath == path && it.onGpu == preferGpu) return it }
        runtime?.close(); runtime = null
        lastAvail = availableMemory()
        if (!LocalModels.memoryEnough(lastAvail, m)) {
            Log.w("BookNext", "本机模型：可用内存 ${ModelSizes.gbText(lastAvail)} 低于建议值，照样尝试加载")
        }
        _status.value = LocalStatus(loading = true, note = _status.value.note)
        val t0 = System.currentTimeMillis()
        try {
            val rt = LiteRtRuntime.load(path, preferGpu, m.contextTokens, java.io.File(ctx.cacheDir, "litertlm").apply { mkdirs() }.absolutePath)
            runtime = rt
            Log.i("BookNext", "本机模型已加载：${m.fileName}，${if (preferGpu) "显卡" else "处理器"}，用时 ${System.currentTimeMillis() - t0} ms")
            _status.value = LocalStatus(loadedId = m.id, onGpu = preferGpu,
                note = if (!preferGpu && settings.localGpuBroken) "这台手机的显卡跑不了，正在用处理器（会慢一些）" else null)
            return rt
        } catch (e: Throwable) {
            _status.value = LocalStatus(note = LocalPrompt.friendly(e, m, lastAvail))
            throw e
        }
    }

    private fun availableMemory(): Long = runCatching {
        val mi = ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        mi.availMem
    }.getOrDefault(Long.MAX_VALUE)
}

/** 本机模型的生成器：和云端 [com.booknext.app.ai.CloudGenerator] 一样实现 [TextGenerator]，各处功能不用改 */
class LocalGenerator(
    private val llm: LocalLlm,
    override val label: String,
    override val cacheTag: String,
) : TextGenerator {
    override fun stream(messages: List<ChatMessage>, maxTokens: Int?): Flow<AiChunk> = llm.stream(messages, maxTokens)
}
