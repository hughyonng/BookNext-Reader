package com.booknext.app.ai

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request

sealed class VectorModelState {
    object NotDownloaded : VectorModelState()
    data class Downloading(
        val done: Long,
        val total: Long,
        val stage: String,
    ) : VectorModelState()

    data class Paused(val done: Long, val total: Long) : VectorModelState()
    object Ready : VectorModelState()
    data class Failed(val message: String, val done: Long = 0L) : VectorModelState()
}

/**
 * 向量模型文件的独立下载器。
 *
 * 这里先下载 ONNX 模型和 tokenizer，不把模型放进 APK。模型文件属于可删除索引资产，
 * 与书籍、知识事实分开保存；下载器不触碰 knowledge_search.db 或用户书库。
 */
@Singleton
class VectorModelStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val root = File(context.filesDir, "vector_models")
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = HashMap<String, Job>()
    private val states = MutableStateFlow<Map<String, VectorModelState>>(
        VectorModels.ALL.associate { it.id to initialState(it) },
    )

    val state: StateFlow<Map<String, VectorModelState>> = states

    fun modelDir(model: VectorModelOption): File = File(root, model.id)
    fun modelFile(model: VectorModelOption): File = File(modelDir(model), "model.onnx")
    private fun tokenizerFile(model: VectorModelOption): File = File(modelDir(model), "tokenizer.json")
    private fun markerFile(model: VectorModelOption): File = File(modelDir(model), ".ready")
    private fun partFile(model: VectorModelOption): File = File(modelDir(model), "model.onnx.part")

    fun isReady(model: VectorModelOption): Boolean =
        markerFile(model).isFile && modelFile(model).length() > 0 && tokenizerFile(model).length() > 0

    fun start(model: VectorModelOption) {
        if (model.modelUrl.isBlank() || model.tokenizerUrl.isBlank()) {
            setState(model, VectorModelState.Failed("这个模型缺少下载地址"))
            return
        }
        if (jobs[model.id]?.isActive == true || isReady(model)) return
        jobs[model.id] = scope.launch {
            try {
                modelDir(model).mkdirs()
                downloadFile(
                    model = model,
                    url = model.modelUrl,
                    target = modelFile(model),
                    stage = "下载模型",
                    progressStart = 0,
                    progressEnd = 88,
                )
                downloadFile(
                    model = model,
                    url = model.tokenizerUrl,
                    target = tokenizerFile(model),
                    stage = "下载 tokenizer",
                    progressStart = 88,
                    progressEnd = 100,
                )
                markerFile(model).writeText("ok")
                setState(model, VectorModelState.Ready)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("BookNext", "向量模型下载失败：${model.id}", e)
                setState(model, VectorModelState.Failed(e.message ?: "下载失败", partFile(model).length()))
            }
        }
    }

    fun pause(model: VectorModelOption) {
        jobs.remove(model.id)?.cancel()
        setState(
            model,
            VectorModelState.Paused(
                done = modelFile(model).length() + partFile(model).length(),
                total = 0L,
            ),
        )
    }

    fun delete(model: VectorModelOption) {
        jobs.remove(model.id)?.cancel()
        modelDir(model).deleteRecursively()
        setState(model, VectorModelState.NotDownloaded)
    }

    private fun initialState(model: VectorModelOption): VectorModelState = when {
        isReady(model) -> VectorModelState.Ready
        partFile(model).length() > 0 -> VectorModelState.Paused(partFile(model).length(), 0L)
        else -> VectorModelState.NotDownloaded
    }

    private suspend fun downloadFile(
        model: VectorModelOption,
        url: String,
        target: File,
        stage: String,
        progressStart: Int,
        progressEnd: Int,
    ) {
        val part = if (target == modelFile(model)) partFile(model) else File(target.absolutePath + ".part")
        val offset = part.length().coerceAtLeast(0L)
        if (target.isFile && target.length() > 0) return
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "BookNext-Reader")
            .apply {
                if (offset > 0) header("Range", "bytes=$offset-")
            }
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("${response.code} ${url}")
            if (offset > 0 && response.code != 206) part.delete()
            val body = response.body ?: throw IOException("下载响应为空")
            val length = body.contentLength().takeIf { it > 0 } ?: 0L
            val total = if (offset > 0) offset + length else length
            var done = if (response.code == 206) offset else 0L
            FileOutputStream(part, response.code == 206).use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        val percent = if (total > 0) {
                            progressStart + ((progressEnd - progressStart) * done / total).toInt()
                        } else {
                            progressStart
                        }
                        setState(
                            model,
                            VectorModelState.Downloading(done, total, "$stage ${percent.coerceIn(progressStart, progressEnd)}%"),
                        )
                    }
                }
            }
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) throw IOException("无法保存 ${target.name}")
    }

    private fun setState(model: VectorModelOption, value: VectorModelState) {
        states.update { it + (model.id to value) }
    }
}
