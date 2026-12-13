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

sealed interface SenseVoiceModelState {
    data object NotDownloaded : SenseVoiceModelState
    data class Downloading(val downloaded: Long, val total: Long) : SenseVoiceModelState
    data object Ready : SenseVoiceModelState
    data class Failed(val message: String) : SenseVoiceModelState
}

@Singleton
class SenseVoiceModelManager @Inject constructor(
    @ApplicationContext context: Context,
    private val client: OkHttpClient,
) {
    private data class FileSpec(
        val path: String,
        val size: Long,
        val url: String,
        val sha256: String? = null,
    )

    private val root = File(context.filesDir, "local_asr/sensevoice")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val _state = MutableStateFlow(
        if (isReady()) SenseVoiceModelState.Ready else SenseVoiceModelState.NotDownloaded,
    )
    val state: StateFlow<SenseVoiceModelState> = _state

    val modelFile: File get() = File(root, "model.int8.onnx")
    val tokensFile: File get() = File(root, "tokens.txt")
    val vadFile: File get() = File(root, "silero_vad.onnx")

    fun isReady(): Boolean = FILES.all { spec ->
        val file = File(root, spec.path)
        file.isFile && file.length() == spec.size &&
            (spec.sha256 == null || sha256(file) == spec.sha256)
    }

    fun download() {
        if (isReady()) {
            _state.value = SenseVoiceModelState.Ready
            return
        }
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                root.mkdirs()
                val total = FILES.sumOf { it.size }
                var completed = 0L
                _state.value = SenseVoiceModelState.Downloading(0, total)
                FILES.forEach { spec ->
                    val target = File(root, spec.path).apply { parentFile?.mkdirs() }
                    if (
                        target.isFile &&
                        target.length() == spec.size &&
                        (spec.sha256 == null || sha256(target) == spec.sha256)
                    ) {
                        completed += spec.size
                        _state.value = SenseVoiceModelState.Downloading(completed, total)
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
                    for (url in modelUrlCandidates(spec.url)) {
                        try {
                            val builder = Request.Builder()
                                .url(url)
                                .header("User-Agent", "BookNext-Reader")
                            if (existing > 0) builder.header("Range", "bytes=$existing-")
                            client.newCall(builder.build()).execute().use { response ->
                                if (!response.isSuccessful) {
                                    error("下载离线语音模型失败（HTTP ${response.code}）")
                                }
                                val body = response.body ?: error("下载离线语音模型失败：没有返回内容")
                                if (existing > 0 && response.code == 206) {
                                    val rangeStart = response.header("Content-Range")
                                        ?.substringAfter("bytes ", "")
                                        ?.substringBefore("-")
                                        ?.toLongOrNull()
                                    if (rangeStart != existing) {
                                        part.delete()
                                        error("离线语音模型续传位置不正确")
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
                                            _state.value = SenseVoiceModelState.Downloading(
                                                completed + fileDone,
                                                total,
                                            )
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
                    SenseVoiceModelState.Ready
                } else {
                    SenseVoiceModelState.Failed("离线语音模型文件不完整")
                }
            } catch (e: Throwable) {
                _state.value = SenseVoiceModelState.Failed(e.message ?: "下载离线语音模型失败")
            }
        }
    }

    fun delete() {
        job?.cancel()
        root.deleteRecursively()
        _state.value = SenseVoiceModelState.NotDownloaded
    }

    fun refresh() {
        _state.value = if (isReady()) SenseVoiceModelState.Ready else SenseVoiceModelState.NotDownloaded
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
        private const val BASE_URL =
            "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/"
        private const val VAD_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
        private val FILES = listOf(
            FileSpec(
                path = "model.int8.onnx",
                size = 239_233_841,
                url = BASE_URL + "model.int8.onnx",
                sha256 = "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51",
            ),
            FileSpec(
                "tokens.txt",
                315_894,
                BASE_URL + "tokens.txt",
                "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc",
            ),
            FileSpec(
                "LICENSE",
                71,
                BASE_URL + "LICENSE",
                "221c6df10b0931a5629adad671ea48fb7747e034c414b6d2bfa275bc3dd4ea17",
            ),
            FileSpec(
                "silero_vad.onnx",
                643_854,
                VAD_URL,
                "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6",
            ),
        )
    }
}
