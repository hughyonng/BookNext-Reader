package com.booknext.app.voice

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request

sealed interface MeloTtsState {
    data object NotDownloaded : MeloTtsState
    data class Downloading(val downloaded: Long, val total: Long) : MeloTtsState
    data object Ready : MeloTtsState
    data class Failed(val message: String) : MeloTtsState
}

/**
 * Downloadable MIT-licensed MeloTTS Chinese/English voice.
 *
 * The model and support files are kept outside the APK, matching the existing
 * local-AI model workflow. The model is INT8 and ~61 MB in total.
 */
@Singleton
class MeloTtsModelManager @Inject constructor(
    @ApplicationContext context: Context,
    private val client: OkHttpClient,
) {
    private data class FileSpec(
        val path: String,
        val size: Long,
        val sha256: String? = null,
    )

    private val root = File(context.filesDir, "local_tts/melo-zh-en")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val _state = MutableStateFlow(
        if (isReady()) MeloTtsState.Ready else MeloTtsState.NotDownloaded,
    )
    val state: StateFlow<MeloTtsState> = _state

    val modelFile: File get() = File(root, MODEL_FILE)

    fun isReady(): Boolean = FILES.all { spec ->
        val file = File(root, spec.path)
        file.isFile && file.length() == spec.size &&
            (spec.sha256 == null || sha256(file) == spec.sha256)
    }

    fun download() {
        if (isReady()) {
            _state.value = MeloTtsState.Ready
            return
        }
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                root.mkdirs()
                val total = FILES.sumOf { it.size }
                var completed = 0L
                _state.value = MeloTtsState.Downloading(0, total)
                FILES.forEach { spec ->
                    val target = File(root, spec.path).apply { parentFile?.mkdirs() }
                    if (
                        target.isFile &&
                        target.length() == spec.size &&
                        (spec.sha256 == null || sha256(target) == spec.sha256)
                    ) {
                        completed += spec.size
                        _state.value = MeloTtsState.Downloading(completed, total)
                        return@forEach
                    }
                    val part = File(target.parentFile, target.name + ".part")
                    if (part.exists() && part.length() > spec.size) part.delete()
                    val existing = if (part.exists()) part.length() else 0L
                    if (existing == spec.size) {
                        if (spec.sha256 != null && sha256(part) != spec.sha256) {
                            part.delete()
                            error("已有 ${spec.path} 校验失败")
                        }
                        if (target.exists()) target.delete()
                        if (!part.renameTo(target)) error("保存 ${spec.path} 失败")
                        completed += spec.size
                        return@forEach
                    }
                    var downloaded = false
                    var lastError: Throwable? = null
                    for (url in modelUrlCandidates(BASE_URL + spec.path)) {
                        try {
                            val builder = Request.Builder()
                                .url(url)
                                .header("User-Agent", "BookNext-Reader")
                            if (existing > 0) builder.header("Range", "bytes=$existing-")
                            client.newCall(builder.build()).execute().use { response ->
                                if (!response.isSuccessful) {
                                    error("下载语音模型失败（HTTP ${response.code}）")
                                }
                                val body = response.body ?: error("下载语音模型失败：没有返回内容")
                                if (existing > 0 && response.code == 206) {
                                    val rangeStart = response.header("Content-Range")
                                        ?.substringAfter("bytes ", "")
                                        ?.substringBefore("-")
                                        ?.toLongOrNull()
                                    if (rangeStart != existing) {
                                        part.delete()
                                        error("语音模型续传位置不正确")
                                    }
                                }
                                val append = existing > 0 && response.code == 206
                                if (!append) part.delete()
                                val start = if (append) existing else 0L
                                body.byteStream().use { input ->
                                    val output = if (append) {
                                        java.io.FileOutputStream(part, true).buffered()
                                    } else {
                                        part.outputStream().buffered()
                                    }
                                    try {
                                        val buffer = ByteArray(64 * 1024)
                                        var fileDone = start
                                        while (true) {
                                            val read = input.read(buffer)
                                            if (read < 0) break
                                            output.write(buffer, 0, read)
                                            fileDone += read
                                            _state.value = MeloTtsState.Downloading(completed + fileDone, total)
                                        }
                                    } finally {
                                        output.close()
                                    }
                                }
                            }
                            downloaded = true
                            break
                        } catch (e: IOException) {
                            lastError = e
                        }
                    }
                    if (!downloaded) throw IOException("网络连接失败或超时，请稍后重试", lastError)
                    if (part.length() != spec.size) {
                        part.delete()
                        error("下载的 ${spec.path} 大小不正确")
                    }
                    if (spec.sha256 != null && sha256(part) != spec.sha256) {
                        part.delete()
                        error("下载的 ${spec.path} 校验失败")
                    }
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) error("保存 ${spec.path} 失败")
                    completed += spec.size
                }
                _state.value = if (isReady()) {
                    MeloTtsState.Ready
                } else {
                    MeloTtsState.Failed("语音模型文件不完整")
                }
            } catch (e: Throwable) {
                _state.value = MeloTtsState.Failed(e.message ?: "下载语音模型失败")
            }
        }
    }

    fun delete() {
        job?.cancel()
        root.deleteRecursively()
        _state.value = MeloTtsState.NotDownloaded
    }

    fun refresh() {
        _state.value = if (isReady()) MeloTtsState.Ready else MeloTtsState.NotDownloaded
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val MODEL_ID = "melo-zh-en-int8"
        const val MODEL_FILE = "model.int8.onnx"
        private const val BASE_URL =
            "https://huggingface.co/csukuangfj/vits-melo-tts-zh_en/resolve/main/"
        private val FILES = listOf(
            FileSpec(MODEL_FILE, 53_517_430, "f085f5079e05f039b800aeb542f5253c26a303211b0c6465d0d9387977855a63"),
            FileSpec("lexicon.txt", 6_837_671),
            FileSpec("tokens.txt", 655),
            FileSpec("phone.fst", 88_630),
            FileSpec("date.fst", 59_154),
            FileSpec("number.fst", 64_482),
            FileSpec("new_heteronym.fst", 21_974),
            FileSpec("LICENSE", 1_053),
        )
    }
}
