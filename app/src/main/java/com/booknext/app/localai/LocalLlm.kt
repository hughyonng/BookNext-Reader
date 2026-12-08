package com.booknext.app.localai

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.util.Base64
import com.booknext.app.ai.AiChunk
import com.booknext.app.ai.AiSettings
import com.booknext.app.ai.ChatMessage
import com.booknext.app.ai.KnowledgeTuning
import com.booknext.app.ai.KnowledgeCallTrace
import com.booknext.app.ai.KnowledgeLiveStatus
import com.booknext.app.ai.TextGenerator
import com.booknext.app.offline.LlamaNative
import com.booknext.app.offline.ModelSizes
import com.booknext.app.offline.NativeStatus
import com.booknext.app.offline.SamplerDefaults
import com.booknext.app.offline.runNativeCancellable
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext
import javax.inject.Inject
import javax.inject.Singleton

/** 本机模型现在能不能用；不能用时 [reason] 是给用户看的中文原因 */
data class LocalAvailability(val ready: Boolean, val reason: String? = null)

/** 设置页显示用：模型加载情况和用的是显卡还是处理器 */
data class LocalStatus(
    val loadedId: String? = null,
    val loading: Boolean = false,
    val releasing: Boolean = false,
    /** true = 显卡，false = 处理器，null = 还没加载 */
    val onGpu: Boolean? = null,
    val note: String? = null,
)

/**
 * 本机 AI（第 3 轮第 8 项）：Gemma 4 走 LiteRT-LM，Qwen3.5 走已有的 llama.cpp，在手机上离线跑。
 * - 第一次用时在后台加载模型（几秒到几十秒），之后常驻；删模型、换模型时释放；空闲一段时间没人用也会自动释放（A7 第①项，见 [IdleRelease]）；
 * - 默认用显卡算；显卡加载失败、或第一次回答还没出字就出错（例如缺 OpenCL 驱动），自动改用处理器重来，并记住，之后直接用处理器；
 * - 内存不够只提示、不拦着；任何错误都转成中文提示，不让 App 闪退；
 * - 所有 LiteRT-LM 调用都在一个专用后台线程上（官方要求）；
 * - Qwen3.5 的多轮对话走 [LlamaNative.nativeGenerateChatStream]；2026-12-03 起已改为和混元翻译一样
 *   每次无条件清空上下文、整段重新 prefill（原来"复用上一轮上下文"的设计因为前缀对不上在"问这本书"
 *   这个场景形同虚设，详见该函数注释）；采样参数（温度等）A7 第③项开放成可传参，B3 起聊天/解读/
 *   章节提取等任务可以各自传不同的温度（不传就用各自后端原来的默认值）。
 */
@Singleton
class LocalLlm @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val models: LocalModelManager,
    private val settings: AiSettings,
    private val runtimes: LocalRuntimeCoordinator,
) {
    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "BookNext-LiteRT").apply { isDaemon = true } }
    private val dispatcher = thread.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Mutex()
    @Volatile private var runtime: LiteRtRuntime? = null
    @Volatile private var llamaHandle: Long = 0L
    @Volatile private var llamaPath: String? = null
    @Volatile private var llamaContextTokens: Int = 0
    @Volatile private var activeGenerationJob: Job? = null
    @Volatile private var lastAvail = Long.MAX_VALUE
    private val idleRelease = IdleRelease(scope) { release() }

    private val _status = MutableStateFlow(LocalStatus())
    val status: StateFlow<LocalStatus> = _status

    init {
        runtimes.register(
            LocalRuntimeOwner.LOCAL_AI,
            isLoaded = { runtime != null || llamaHandle != 0L },
            release = { releaseAndWait() },
        )
        models.onModelRemoved = { m ->
            val path = models.modelFile(m).absolutePath
            if (runtime?.modelPath == path || llamaPath == path) release()
        }
    }

    /** 用户选的本机模型 */
    val model: LocalModel get() = LocalModels.chosen(settings.localModelId)

    fun availability(modelId: String? = null): LocalAvailability {
        val m = LocalModels.byId(modelId)?.takeIf { it.available } ?: model
        if (!models.isReady(m)) {
            return LocalAvailability(false, "还没有下载本机模型「${m.label}」（设置 → AI 助手 → 本机模型：在 App 里下载，或自己下载后导入）")
        }
        LocalModels.deviceBlockReason(m, totalMemory())?.let { return LocalAvailability(false, it) }
        if (!LocalModels.usable(m)) {
            return LocalAvailability(false, "模型文件格式与运行后端不匹配：${m.fileName}")
        }
        if (m.backend == LocalBackend.LLAMA_CPP) {
            val free = availableMemory()
            if (m.id == LocalModels.QWEN4.id && !LocalModels.memoryEnough(free, m)) {
                Log.w(
                    "BookNext",
                    "Qwen3.5-4B：可用内存 ${ModelSizes.gbText(free)} 低于建议值 " +
                        "${ModelSizes.gbText(m.minRamBytes)}，仍会尝试加载",
                )
            }
            if (m.id != LocalModels.QWEN4.id && !LocalModels.memoryEnough(free, m)) {
                return LocalAvailability(
                    false,
                    "${m.label}需要约 ${ModelSizes.gbText(m.minRamBytes)} 可用内存，现在只有 ${ModelSizes.gbText(free)}。请关闭其他应用后再试",
                )
            }
            return when (LlamaNative.status) {
                NativeStatus.Ready -> LocalAvailability(true)
                NativeStatus.MissingLibrary -> LocalAvailability(false, "这个版本不含 llama.cpp 本机推理引擎")
                NativeStatus.UnsupportedCpu -> LocalAvailability(false, "这台手机的处理器不支持 ${m.label}")
            }
        }
        return LocalAvailability(true)
    }

    /** 解读 / 问书 / 章节工具 / 追问 / 查词用的生成器 */
    fun generator(modelId: String? = null): TextGenerator {
        val chosen = model
        val m = LocalModels.byId(modelId)?.takeIf { it.available } ?: chosen
        val contextTokens = LocalModels.effectiveContextTokens(m, settings.qwenContextMode)
        val tuning = if (m.id == chosen.id) {
            settings.config.value.localKnowledgeTuning
        } else {
            KnowledgeTuning.defaultsForLocal(contextTokens)
        }
        return LocalGenerator(
            this,
            label = "本机模型 · ${m.label}",
            cacheTag = "local/" + m.id,
            knowledgeTuning = tuning.normalizedForLocal(contextTokens),
            modelId = m.id,
        )
    }

    /**
     * 预热（A7 第①项）：进入阅读页时，如果当前页面选的是离线 AI，提前把模型加载到内存，
     * 不等用户真正提问才加载。失败只记日志，不打断、不提示用户——预热本来就是「做了更好，
     * 不做也不影响正常使用」，真正提问时 [stream] 还会再走一遍正常的加载流程。
     */
    fun warmUp() {
        scope.launch {
            idleRelease.touch()
            runtimes.acquire(LocalRuntimeOwner.LOCAL_AI)
            val av = availability()
            if (!av.ready) return@launch
            val m = model
            try {
                lock.withLock {
                    if (m.backend == LocalBackend.LLAMA_CPP) {
                        ensureLlamaLoaded(m)
                    } else {
                        val preferGpu = settings.localComputeMode.useGpu(m) && !settings.localGpuBroken
                        ensureLoaded(m, preferGpu = preferGpu)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("BookNext", "本机模型预热失败（不影响正常使用，真正提问时还会再试一次）", e)
            } finally {
                idleRelease.idle()
            }
        }
    }

    /** 释放模型（删除、换模型、用户关掉本机模型时）；正在生成的回答会先停下 */
    fun release() {
        idleRelease.cancelPending()
        cancelActiveImmediately()
        scope.launch { closeNow() }
    }

    private suspend fun releaseAndWait() {
        idleRelease.cancelPending()
        val job = activeGenerationJob
        cancelActiveImmediately()
        if (job != null && job !== coroutineContext[Job]) job.join()
        closeNow()
    }

    private fun cancelActiveImmediately() {
        activeGenerationJob?.cancel()
        val cancelling = llamaHandle
        if (cancelling != 0L) runCatching { LlamaNative.nativeCancel(cancelling) }
        _status.value = LocalStatus(releasing = true, note = _status.value.note)
    }

    private suspend fun closeNow() {
        withContext(dispatcher) {
            lock.withLock {
                runtime?.close()
                runtime = null
                if (llamaHandle != 0L) LlamaNative.nativeFree(llamaHandle)
                llamaHandle = 0L
                llamaPath = null
                llamaContextTokens = 0
                _status.value = LocalStatus(note = _status.value.note)
            }
        }
    }

    /** 设置页「再试显卡」：清掉「显卡不可用」的记录，下次加载先试显卡 */
    fun retryGpu() {
        settings.localComputeMode = LocalComputeMode.FAST
        settings.localGpuBroken = false
        _status.value = _status.value.copy(note = null)
        release()
    }

    /**
     * [temperature]（B3 新增）：不传就用各自后端原来的默认值（Gemma 0.8 / Qwen 0.7，和以前完全一样）；
     * 像章节提取这种结构化任务需要更低的温度时，[com.booknext.app.ai.AiEngine.chat] 会把调用方传来的值
     * 一路带到这里。只打通这一个参数——topK/topP 这轮不动，真正要不要按任务也调它们，留给以后再看。
     */
    internal fun stream(
        modelId: String?,
        messages: List<ChatMessage>,
        maxTokens: Int?,
        temperature: Double? = null,
    ): Flow<AiChunk> = flow {
        val knowledgeTrace = currentCoroutineContext()[KnowledgeCallTrace]
        val requestStart = SystemClock.elapsedRealtime()
        val generationJob = coroutineContext[Job]
        activeGenerationJob = generationJob
        generationJob?.invokeOnCompletion {
            if (activeGenerationJob === generationJob) activeGenerationJob = null
        }
        runtimes.acquire(LocalRuntimeOwner.LOCAL_AI)
        val chosen = model
        val m = LocalModels.byId(modelId)?.takeIf { it.available } ?: chosen
        val av = availability(m.id)
        if (!av.ready) { emit(AiChunk.Failed(av.reason ?: "本机模型还不能用", false)); return@flow }
        // A0 第②步：Qwen（llama.cpp）按设置里选的上下文大小覆盖（默认标准 4096，可选大上下文 8192）；
        // Gemma（LiteRT-LM）固定用模型自带的 8192，不受这个设置影响。
        val effectiveContext = LocalModels.effectiveContextTokens(m, settings.qwenContextMode)
        Log.i("BookNext", "本机生成：开始，模型=${m.label}，上下文=$effectiveContext，复用=${isModelLoaded(m, effectiveContext)}")
        val maxOut = (maxTokens ?: LocalPrompt.DEFAULT_MAX_OUTPUT).coerceIn(64, effectiveContext / 2)
        val parts = LocalPrompt.fit(LocalPrompt.split(messages), effectiveContext, maxOut)
        val imageBytes = messages.lastOrNull()?.attachments
            ?.mapNotNull { it.dataUrl }
            ?.mapNotNull { url ->
                runCatching {
                    Base64.decode(url.substringAfter(',', ""), Base64.DEFAULT)
                }.getOrNull()
            }
            ?.filter { it.isNotEmpty() }
            ?.take(10)
            .orEmpty()
        val temp = temperature ?: (if (m.backend == LocalBackend.LLAMA_CPP) SamplerDefaults.TEMPERATURE.toDouble() else LiteRtRuntime.DEFAULT_TEMPERATURE)
        // A0：诊断日志——这次实际送进模型的材料量和采样参数，摸底阶段用来核对"材料量/温度是否合适"
        Log.i(
            "BookNext",
            "本机生成：材料约 ${LocalPrompt.materialTokens(parts)} 词元，最多输出 $maxOut 词元，采样 " +
                if (m.backend == LocalBackend.LLAMA_CPP)
                    "温度=$temp topK=${SamplerDefaults.TOP_K} topP=${SamplerDefaults.TOP_P}"
                else
                    "温度=$temp topK=${LiteRtRuntime.DEFAULT_TOP_K} topP=${LiteRtRuntime.DEFAULT_TOP_P}",
        )
        if (parts.last.isBlank()) { emit(AiChunk.Failed("没有要问的内容", false)); return@flow }
        if (m.backend == LocalBackend.LLAMA_CPP) {
            emitAll(llamaStream(m, parts, maxOut, temp.toFloat(), knowledgeTrace))
            return@flow
        }
        lock.withLock {
            var retried = false
            var fellBack = false
            var preferGpu = settings.localComputeMode.useGpu(m) && !settings.localGpuBroken
            while (true) {
                val loadStart = SystemClock.elapsedRealtime()
                val rt = try {
                    ensureLoaded(m, preferGpu = preferGpu)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w("BookNext", "本机模型加载失败（${if (preferGpu) "显卡" else "处理器"}）", e)
                    if (preferGpu && !retried) {
                        // 显卡加载不了：记住，改用处理器再加载一次
                        settings.localGpuBroken = true; retried = true; fellBack = true
                        preferGpu = false
                        continue
                    }
                    emit(AiChunk.Failed(LocalPrompt.friendly(e, m, lastAvail), false))
                    return@withLock
                }
                var gotText = false
                var firstTextAt: Long? = null
                var error: Throwable? = null
                val full = StringBuilder()
                val answer = try {
                    rt.answer(
                        parts, maxOut,
                        imageBytes = imageBytes,
                        temperature = temp,
                        topK = LiteRtRuntime.DEFAULT_TOP_K,
                        topP = LiteRtRuntime.DEFAULT_TOP_P,
                    )
                } catch (e: Throwable) { error = e; null }
                if (answer != null) {
                    try {
                        answer.stream().collect { s ->
                            if (s.isNotEmpty() && firstTextAt == null) {
                                val first = SystemClock.elapsedRealtime()
                                firstTextAt = first
                                knowledgeTrace?.let(KnowledgeLiveStatus::firstToken)
                                Log.i(
                                    "BookNext",
                                    "本机生成：Gemma 第一块文字到达，准备=${first - loadStart} ms，" +
                                        "请求总计=${first - requestStart} ms，已出字=${s.length} 字",
                                )
                            }
                            gotText = true
                            full.append(s)
                            emit(AiChunk.Text(s))
                        }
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
                    Log.i(
                        "BookNext",
                        "本机生成：Gemma 完成，首字=${firstTextAt?.minus(requestStart) ?: -1} ms，" +
                            "总计=${SystemClock.elapsedRealtime() - requestStart} ms",
                    )
                    // A0：轻量复读检测，只记日志不改行为（见 RepeatDetector 注释）
                    RepeatDetector.summarize(full.toString())?.let { Log.w("BookNext", "本机生成：疑似复读 $it") }
                    emit(AiChunk.Done)
                    return@withLock
                }
                Log.w("BookNext", "本机模型回答出错（${if (rt.onGpu) "显卡" else "处理器"}，已出字=$gotText）", err)
                if (LocalPrompt.shouldRetryOnCpu(rt.onGpu, gotText, retried)) {
                    // 显卡能加载但算不了（常见是缺 OpenCL）：释放，记住，改用处理器重来一次
                    runtime?.close(); runtime = null
                    settings.localGpuBroken = true; retried = true; fellBack = true
                    preferGpu = false
                    continue
                }
                emit(AiChunk.Failed(LocalPrompt.friendly(err, m, lastAvail), gotText))
                return@withLock
            }
        }
    }.onStart { idleRelease.touch() }.onCompletion { idleRelease.idle() }.flowOn(dispatcher)

    private fun llamaStream(
        m: LocalModel,
        parts: LocalPrompt.Parts,
        maxOut: Int,
        temperature: Float,
        knowledgeTrace: KnowledgeCallTrace?,
    ): Flow<AiChunk> = channelFlow {
        val requestStart = SystemClock.elapsedRealtime()
        val raw = StringBuilder()
        var emitted = 0
        var firstTextAt: Long? = null
        fun emitStable(force: Boolean = false) {
            val clean = QwenChatPrompt.visiblePrefix(raw.toString(), force = force)
            if (clean.length > emitted) {
                if (trySend(AiChunk.Text(clean.substring(emitted))).isSuccess) {
                    emitted = clean.length
                    if (firstTextAt == null) {
                        val first = SystemClock.elapsedRealtime()
                        firstTextAt = first
                        knowledgeTrace?.let(KnowledgeLiveStatus::firstToken)
                        Log.i(
                            "BookNext",
                            "本机生成：Qwen 第一块文字到达，请求总计=${first - requestStart} ms，" +
                                "已出字=${emitted} 字",
                        )
                    }
                }
            }
        }
        try {
            // 外层 flowOn(BookNext-LiteRT) 的单线程负责 LiteRT。Qwen 原生生成如果也阻塞在这里，
            // channelFlow 的收集协程就没有线程可运行，所有文字会等到生成结束后才一起到达界面。
            withContext(Dispatchers.Default) {
                lock.withLock {
                    val h = ensureLlamaLoaded(m)
                    runNativeCancellable({ LlamaNative.nativeCancel(h) }) {
                        LlamaNative.nativeGenerateChatStream(
                            h,
                            QwenChatPrompt.fullPrompt(parts),
                            maxOut,
                            temperature,
                            SamplerDefaults.TOP_K,
                            SamplerDefaults.TOP_P,
                            SamplerDefaults.REPEAT_PENALTY,
                            LlamaNative.TokenSink { bytes ->
                                raw.append(String(bytes, Charsets.UTF_8))
                                emitStable()
                            },
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            send(AiChunk.Failed(LocalPrompt.friendly(e, m, lastAvail), false))
            return@channelFlow
        }
        emitStable(force = true)
        val out = QwenChatPrompt.visiblePrefix(raw.toString(), force = true)
        if (out.length > emitted) send(AiChunk.Text(out.substring(emitted)))
        if (out.isBlank()) send(AiChunk.Failed("${m.label}没有返回内容", false))
        else {
            Log.i(
                "BookNext",
                "本机生成：Qwen 完成，首字=${firstTextAt?.minus(requestStart) ?: -1} ms，" +
                    "总计=${SystemClock.elapsedRealtime() - requestStart} ms",
            )
            // A0：轻量复读检测，只记日志不改行为（见 RepeatDetector 注释）
            RepeatDetector.summarize(out)?.let { Log.w("BookNext", "本机生成：疑似复读 $it") }
            send(AiChunk.Done)
        }
    }

    /** 在专用线程上调用：模型没加载、或加载的不是这个模型 / 这种算法时重新加载 */
    private fun ensureLoaded(m: LocalModel, preferGpu: Boolean): LiteRtRuntime {
        val path = models.modelFile(m).absolutePath
        runtime?.let {
            if (it.modelPath == path && it.onGpu == preferGpu) {
                Log.i("BookNext", "本机模型复用：${m.fileName}，${if (preferGpu) "显卡" else "处理器"}")
                return it
            }
        }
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
                note = when {
                    preferGpu -> null
                    settings.localComputeMode == LocalComputeMode.STABLE -> "稳定模式：使用处理器，界面更流畅"
                    settings.localGpuBroken -> "高速模式显卡失败，已自动改用处理器"
                    else -> null
                })
            return rt
        } catch (e: Throwable) {
            _status.value = LocalStatus(note = LocalPrompt.friendly(e, m, lastAvail))
            throw e
        }
    }

    private fun ensureLlamaLoaded(m: LocalModel): Long {
        val path = models.modelFile(m).absolutePath
        val tokens = LocalModels.effectiveContextTokens(m, settings.qwenContextMode)
        if (!path.endsWith(m.format.ext, ignoreCase = true)) {
            throw IllegalStateException("模型格式与 llama.cpp 后端不匹配：${m.fileName}")
        }
        if (llamaHandle != 0L && llamaPath == path && llamaContextTokens == tokens) {
            Log.i("BookNext", "本机 GGUF 复用：${m.fileName}")
            return llamaHandle
        }
        runtime?.close()
        runtime = null
        if (llamaHandle != 0L) {
            runCatching { LlamaNative.nativeCancel(llamaHandle) }
            LlamaNative.nativeFree(llamaHandle)
        }
        llamaHandle = 0L
        llamaPath = null
        llamaContextTokens = 0
        lastAvail = availableMemory()
        if (!LocalModels.memoryEnough(lastAvail, m)) {
            Log.w("BookNext", "本机 GGUF：可用内存 ${ModelSizes.gbText(lastAvail)} 低于建议值，照样尝试加载")
        }
        _status.value = LocalStatus(loading = true, note = _status.value.note)
        val threads = LocalModels.llamaThreads(Runtime.getRuntime().availableProcessors())
        val t0 = System.currentTimeMillis()
        try {
            llamaHandle = LlamaNative.nativeLoad(path, threads, tokens)
            llamaPath = path
            llamaContextTokens = tokens
            Log.i("BookNext", "本机 GGUF 已加载：${m.fileName}，线程 $threads，上下文 $tokens，用时 ${System.currentTimeMillis() - t0} ms")
            _status.value = LocalStatus(loadedId = m.id, onGpu = false, note = "llama.cpp · 处理器")
            return llamaHandle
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

    private fun totalMemory(): Long = runCatching {
        val mi = ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        mi.totalMem
    }.getOrDefault(Long.MAX_VALUE)

    private fun isModelLoaded(m: LocalModel, contextTokens: Int): Boolean = when (m.backend) {
        LocalBackend.LITERT_LM -> runtime?.modelPath == models.modelFile(m).absolutePath
        LocalBackend.LLAMA_CPP -> llamaHandle != 0L && llamaPath == models.modelFile(m).absolutePath && llamaContextTokens == contextTokens
    }
}

/** 本机模型的生成器：和云端 [com.booknext.app.ai.CloudGenerator] 一样实现 [TextGenerator]，各处功能不用改 */
class LocalGenerator(
    private val llm: LocalLlm,
    override val label: String,
    override val cacheTag: String,
    private val knowledgeTuning: KnowledgeTuning,
    private val modelId: String,
) : TextGenerator {
    override val isLocal: Boolean = true
    override val inputCharLimit: Int get() = knowledgeTuning.inputCharLimit
    override val outputTokenLimit: Int get() = knowledgeTuning.outputTokenLimit
    override val knowledgeBlockChapters: Int get() = knowledgeTuning.blockChapters
    override val knowledgeBatchSize: Int get() = knowledgeTuning.batchChapters
    override val knowledgeConcurrency: Int get() = knowledgeTuning.concurrency
    override val knowledgeOutputTokensPerChapter: Int get() =
        knowledgeTuning.outputTokensPerChapter

    override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> =
        llm.stream(modelId, messages, maxTokens, temperature)
}
