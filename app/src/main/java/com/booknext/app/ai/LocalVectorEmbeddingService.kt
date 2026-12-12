package com.booknext.app.ai

import com.booknext.app.localai.LocalModels
import com.booknext.app.offline.LlamaNative
import com.booknext.app.offline.NativeStatus
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 使用现有 llama.cpp JNI 在手机内加载 GGUF embedding 模型。
 *
 * 这里只负责单段文本编码。批量索引、sqlite-vec 写入和 FTS/向量融合由检索层处理。
 */
@Singleton
class LocalVectorEmbeddingService @Inject constructor(
    private val store: VectorModelStore,
    private val settings: VectorSettings,
) {
    private val mutex = Mutex()
    private var handle: Long = 0L
    private var loadedModelKey: String = ""

    /** 正文/段落编码：只应用 document 侧表示，不应用查询指令。 */
    suspend fun embed(text: String): FloatArray = embedWithPrefix(text, query = false)

    /** 查询编码：BGE Small ZH 等模型在这里应用模型卡要求的 query instruction。 */
    suspend fun embedQuery(text: String): FloatArray = embedWithPrefix(text, query = true)

    private suspend fun embedWithPrefix(text: String, query: Boolean): FloatArray = withContext(Dispatchers.IO) {
        if (text.isBlank()) return@withContext FloatArray(0)
        val option = VectorModels.byId(settings.modelId.value)
            ?: throw IllegalStateException("没有选择向量模型")
        if (!store.isReady(option)) throw IllegalStateException("请先下载 ${option.label}")
        val effectiveText = (if (query) option.queryPrefix else option.documentPrefix) + text
        mutex.withLock {
            val loaded = ensureLoadedLocked(option)
            val vector = LlamaNative.nativeEmbed(loaded, effectiveText)
                ?: throw IllegalStateException("向量模型没有返回 embedding")
            if (vector.size != option.dimensions) {
                throw IllegalStateException(
                    "向量维度不匹配：期望 ${option.dimensions}，实际 ${vector.size}",
                )
            }
            vector
        }
    }

    /** 返回包含 CLS/SEP 的真实模型 token 数；调用后复用同一个已加载模型。 */
    suspend fun countTokens(text: String): Int = withContext(Dispatchers.IO) {
        if (text.isBlank()) return@withContext 0
        val option = VectorModels.byId(settings.modelId.value)
            ?: throw IllegalStateException("没有选择向量模型")
        if (!store.isReady(option)) throw IllegalStateException("请先下载 ${option.label}")
        mutex.withLock {
            LlamaNative.nativeCountTokens(ensureLoadedLocked(option), text)
        }
    }

    fun release() {
        if (handle != 0L) {
            runCatching { LlamaNative.nativeFree(handle) }
        }
        handle = 0L
        loadedModelKey = ""
    }

    private fun ensureLoadedLocked(option: VectorModelOption): Long {
        when (LlamaNative.status) {
            NativeStatus.MissingLibrary -> throw IllegalStateException("当前安装包不含 llama.cpp embedding 引擎")
            NativeStatus.UnsupportedCpu -> throw IllegalStateException("当前处理器不支持这个向量模型引擎")
            NativeStatus.Ready -> Unit
        }
        val modelKey = settings.fingerprint(option)
        if (handle == 0L || loadedModelKey != modelKey) {
            releaseLocked()
            val threads = LocalModels.llamaThreads(Runtime.getRuntime().availableProcessors())
            handle = LlamaNative.nativeLoadEmbedding(
                path = store.modelFile(option).absolutePath,
                nThreads = threads,
                nCtx = settings.contextTokensFor(option),
                clsPooling = option.clsPooling,
            )
            loadedModelKey = modelKey
        }
        return handle
    }

    private fun releaseLocked() {
        if (handle != 0L) runCatching { LlamaNative.nativeFree(handle) }
        handle = 0L
        loadedModelKey = ""
    }
}

fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
    if (a.isEmpty() || b.isEmpty()) return 0f
    val n = minOf(a.size, b.size)
    var dot = 0.0
    var aa = 0.0
    var bb = 0.0
    for (i in 0 until n) {
        dot += a[i] * b[i]
        aa += a[i] * a[i]
        bb += b[i] * b[i]
    }
    val denom = kotlin.math.sqrt(aa * bb)
    return if (denom <= 0.0) 0f else (dot / denom).toFloat()
}
