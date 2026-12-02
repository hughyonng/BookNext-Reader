package com.booknext.app.offline

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import com.booknext.app.ai.AiSettings
import com.booknext.app.ai.Prompts
import com.booknext.app.localai.IdleRelease
import com.booknext.app.localai.LocalModels
import com.booknext.app.ai.RequestLog
import com.booknext.app.localai.LocalRuntimeCoordinator
import com.booknext.app.localai.LocalRuntimeOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/** 离线翻译现在能不能用；不能用时 [reason] 是给用户看的中文原因 */
data class OfflineAvailability(val ready: Boolean, val reason: String? = null)

/**
 * 离线翻译引擎：腾讯混元 Hy-MT3 + llama.cpp（libbnmt.so）。
 * 第一次翻译时才加载模型（约几秒），之后常驻；删除模型时释放；空闲一段时间没人用也会自动释放
 * （A7 第①项，见 [IdleRelease]）。长文自动分段，一段一段翻。
 * 在后台线程跑，协程取消时让原生代码尽快停下；任何错误都转成中文提示，不让 App 闪退。
 * 每次翻译都独立、互不相关（场景本身要求如此，和 Qwen 聊天场景不一样，见 A7 第②项的设计说明），
 * 原生层每次都会清空上下文，这里不做改动。
 */
@Singleton
class OfflineTranslator @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val models: OfflineModelManager,
    private val settings: AiSettings,
    private val runtimes: LocalRuntimeCoordinator,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    @Volatile private var handle = 0L
    @Volatile private var loadedId: String? = null
    @Volatile private var activeJob: Job? = null
    private val idleRelease = IdleRelease(scope) { release() }

    init {
        runtimes.register(
            LocalRuntimeOwner.OFFLINE_TRANSLATION,
            isLoaded = { handle != 0L },
            release = { releaseAndWait() },
        )
        models.onModelRemoved = { m -> if (m.id == loadedId) release() }
    }

    /** 用户选的离线模型 */
    val model: OfflineModel get() = OfflineModels.chosen(settings.offlineModelId)

    fun availability(): OfflineAvailability = when (LlamaNative.status) {
        NativeStatus.MissingLibrary -> OfflineAvailability(false, "这个版本不含混元翻译引擎")
        NativeStatus.UnsupportedCpu -> OfflineAvailability(false, "这台手机的处理器太旧，跑不了混元翻译")
        NativeStatus.Ready -> if (models.isReady(model)) OfflineAvailability(true)
            else OfflineAvailability(false, "还没有下载混元翻译模型（设置 → AI 助手 → 混元翻译）")
    }

    /**
     * 预热（A7 第①项）：进入阅读页时，如果翻译 / 双语当前选的是混元翻译，提前把模型加载到内存。
     * 失败只记日志，不提示用户——真正翻译时 [translate] 还会再走一遍正常的加载流程。
     */
    fun warmUp() {
        scope.launch {
            idleRelease.touch()
            runtimes.acquire(LocalRuntimeOwner.OFFLINE_TRANSLATION)
            val av = availability()
            if (!av.ready) { idleRelease.idle(); return@launch }
            try {
                lock.withLock { ensureLoaded() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("BookNext", "混元翻译预热失败（不影响正常使用，真正翻译时还会再试一次）", e)
            } finally {
                idleRelease.idle()
            }
        }
    }

    /**
     * 翻译；[onPartial] 不为空时，生成过程中持续回调当前累计译文。
     * 失败返回带中文原因的 Result.failure（取消照常抛 CancellationException）。
     * [feature]/[bookKey]（A1 统一请求网关用）：标识这次是翻译页还是双语对照；不传时网关记录里这两列是空的，
     * 不影响翻译本身的行为。
     */
    suspend fun translate(
        text: String,
        target: String,
        feature: String = "",
        bookKey: String = "",
        onPartial: ((String) -> Unit)? = null,
    ): Result<String> = withContext(Dispatchers.Default) {
        val generationJob = coroutineContext[Job]
        activeJob = generationJob
        generationJob?.invokeOnCompletion {
            if (activeJob === generationJob) activeJob = null
        }
        idleRelease.touch()
        val record = if (feature.isNotBlank()) RequestLog.start(feature, bookKey, "混元翻译 · " + model.label, "hunyuan/" + model.id) else null
        // 三处提前返回也要把记录收尾，不然这条记录会一直停在"进行中"，留在环形缓冲里一直占位。
        fun failEarly(msg: String): Result<String> {
            record?.let { RequestLog.finish(it, "failed", msg) }
            return Result.failure(IllegalStateException(msg))
        }
        try {
            val av = availability()
            if (!av.ready) return@withContext failEarly(av.reason ?: "混元翻译还不能用")
            if (!HyMtPrompt.supports(target)) {
                return@withContext failEarly("混元翻译不支持译成「${Prompts.langName(target)}」")
            }
            val chunks = HyMtPrompt.split(text)
            if (chunks.isEmpty()) return@withContext failEarly("没有文字可翻译")
            runtimes.acquire(LocalRuntimeOwner.OFFLINE_TRANSLATION)
            lock.withLock {
                try {
                    val h = ensureLoaded()
                    val zh = Prompts.isMostlyChinese(text)
                    val parts = ArrayList<String>(chunks.size)
                    for (c in chunks) {
                        coroutineContext.ensureActiveOrCancel(h)
                        val done = generate(h, HyMtPrompt.fullPrompt(c, target, zh), HyMtPrompt.maxTokensFor(c)) { partial ->
                            onPartial?.invoke(HyMtPrompt.combine(parts, partial))
                        }
                        parts.add(done)
                        onPartial?.invoke(HyMtPrompt.combine(parts, ""))
                    }
                    val joined = parts.joinToString("\n").trim()
                    record?.let { RequestLog.finish(it, "done", gotText = joined.isNotEmpty()) }
                    Result.success(joined)
                } catch (e: CancellationException) {
                    record?.let { RequestLog.finish(it, "cancelled") }
                    throw e
                } catch (e: Throwable) {
                    Log.w("BookNext", "离线翻译失败", e)
                    if (e is OutOfMemoryError || e.message == "load_failed" || e.message == "ctx_failed") releaseNow()
                    val msg = friendly(e)
                    record?.let { RequestLog.finish(it, "failed", msg) }
                    Result.failure(IllegalStateException(msg))
                }
            }
        } finally {
            idleRelease.idle()
        }
    }

    /** 一段：协程被取消时通知原生代码停下；生成期间通过 [onPartial] 返回当前段累计文字。 */
    private suspend fun generate(
        h: Long,
        prompt: String,
        maxTokens: Int,
        onPartial: (String) -> Unit,
    ): String {
        val raw = StringBuilder()
        var last = ""
        runNativeCancellable({ LlamaNative.nativeCancel(h) }) {
            LlamaNative.nativeGenerateStream(
                h,
                prompt,
                maxTokens,
                SamplerDefaults.TEMPERATURE,
                SamplerDefaults.TOP_K,
                SamplerDefaults.TOP_P,
                SamplerDefaults.REPEAT_PENALTY,
                LlamaNative.TokenSink { bytes ->
                    raw.append(String(bytes, Charsets.UTF_8))
                    val visible = HyMtPrompt.clean(raw.toString())
                    if (visible != last) {
                        last = visible
                        onPartial(visible)
                    }
                },
            )
        }
        return HyMtPrompt.clean(raw.toString())
    }

    private fun ensureLoaded(): Long {
        val m = model
        if (handle != 0L && loadedId == m.id) return handle
        releaseNow()
        // 内存只做友好提示、不拦截：低于建议值也照样加载，失败时 friendly() 再说明是内存的原因
        lastAvail = availableMemory()
        if (!OfflineModels.memoryEnough(lastAvail, m)) Log.w("BookNext", "离线翻译：可用内存 ${OfflineModel.gbText(lastAvail)} 低于建议值，照样尝试加载")
        // 线程数策略和本机 AI（Qwen）统一用同一处逻辑（A7 第④项），不再各写各的
        val threads = LocalModels.llamaThreads(Runtime.getRuntime().availableProcessors())
        handle = LlamaNative.nativeLoad(models.modelFile(m).absolutePath, threads, m.contextTokens)
        loadedId = m.id
        return handle
    }

    /** 系统报告的可用内存（字节）；读不到时当作够用 */
    private fun availableMemory(): Long = runCatching {
        val mi = ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        mi.availMem
    }.getOrDefault(Long.MAX_VALUE)

    /** 最近一次加载前读到的可用内存 */
    @Volatile private var lastAvail = Long.MAX_VALUE

    /** 释放模型（删除模型、加载失败、内存不够时） */
    fun release() {
        idleRelease.cancelPending()
        activeJob?.cancel()
        scope.launch { releaseAndWait() }
    }

    /** 调用方已经持有 [lock] 或正在结束当前请求时使用，不能反过来取消当前协程。 */
    private fun releaseNow() {
        val h = handle
        handle = 0L; loadedId = null
        if (h != 0L) {
            runCatching { LlamaNative.nativeCancel(h) }
            runCatching { LlamaNative.nativeFree(h) }
        }
    }

    private suspend fun releaseAndWait() {
        idleRelease.cancelPending()
        val job = activeJob
        job?.cancel()
        if (job != null && job !== coroutineContext[Job]) job.join()
        lock.withLock { releaseNow() }
    }

    private fun kotlin.coroutines.CoroutineContext.ensureActiveOrCancel(h: Long) {
        val job = this[Job]
        if (job != null && !job.isActive) { LlamaNative.nativeCancel(h); throw CancellationException("已取消") }
    }

    private fun friendly(e: Throwable): String = when {
        (e is OutOfMemoryError || e.message == "ctx_failed" || e.message == "load_failed") && !OfflineModels.memoryEnough(lastAvail, model) ->
            "手机可用内存不够（${model.label}建议约${OfflineModel.gbText(model.minRamBytes)}，现在只有${OfflineModel.gbText(lastAvail)}）：" +
                if (model.id == OfflineModels.STANDARD.id) "关掉一些应用后再试" else "关掉一些应用后再试，或在设置里改用标准版"
        e is OutOfMemoryError || e.message == "ctx_failed" -> "手机内存不够，关掉一些应用后再试"
        e.message == "load_failed" -> "混元翻译模型加载失败，文件可能坏了：请在设置里删除后重新下载"
        e.message == "too_long" -> "这段文字太长，混元翻译放不下，请少选一些"
        e.message == "decode_failed" -> "混元翻译出错了，请再试一次"
        else -> "混元翻译出错：${e.message ?: e.javaClass.simpleName}"
    }
}
