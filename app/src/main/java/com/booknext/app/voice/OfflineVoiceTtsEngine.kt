package com.booknext.app.voice

import android.os.Build
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig
import com.qwen.tts.studio.engine.QwenEngine
import java.io.File
import java.util.concurrent.locks.ReentrantReadWriteLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.withLock

/** One engine wrapper for every offline TTS model that is ready for reading. */
@Singleton
class OfflineVoiceTtsEngine @Inject constructor(
    private val meloModels: MeloTtsModelManager,
    private val voiceModels: VoiceModelDownloadManager,
) {
    private val mutex = Mutex()
    private val closeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tts: OfflineTts? = null
    private var qwen: QwenEngine? = null
    private var loadedModel: OfflineTtsModel? = null
    private val qwenStateLock = Any()
    private val qwenAccess = ReentrantReadWriteLock()

    fun isReady(model: OfflineTtsModel): Boolean = when (model) {
        OfflineTtsModel.MELO -> meloModels.isReady()
        OfflineTtsModel.AISHELL3 -> voiceModels.isReady(VoiceModelId.AISHELL3_TTS)
        OfflineTtsModel.KOKORO -> voiceModels.isReady(VoiceModelId.KOKORO_TTS)
        OfflineTtsModel.QWEN3_06B_Q8 ->
            Build.VERSION.SDK_INT >= 31 &&
                Build.SUPPORTED_ABIS.any { it == "arm64-v8a" } &&
                voiceModels.isReady(VoiceModelId.QWEN3_TTS_06B_Q8)
        OfflineTtsModel.QWEN3_17B_Q4 ->
            Build.VERSION.SDK_INT >= 31 &&
                Build.SUPPORTED_ABIS.any { it == "arm64-v8a" } &&
                voiceModels.isReady(VoiceModelId.QWEN3_TTS_17B_Q4)
    }

    suspend fun generate(
        text: String,
        speed: Float,
        model: OfflineTtsModel,
        speakerId: Int,
    ): GeneratedAudio {
        val checkedSpeaker = OfflineTtsVoices.coerce(model, speakerId)
        if (model.isQwen()) {
            return generateQwenConcurrent(text, model, checkedSpeaker)
        }
        return withContext(Dispatchers.Default) {
        mutex.withLock {
            if (loadedModel != model) {
                releaseBackends()
                loadedModel = model
            }
            val engine = tts ?: create(model).also { tts = it }
            engine.generate(
                text = text,
                sid = checkedSpeaker,
                speed = speed.coerceIn(0.5f, 2.0f),
            )
        }
        }
    }

    fun synthesisLanes(model: OfflineTtsModel): Int = when (model) {
        OfflineTtsModel.QWEN3_06B_Q8,
        OfflineTtsModel.QWEN3_17B_Q4 -> 1
        else -> 1
    }

    fun supportsStreaming(model: OfflineTtsModel): Boolean = model.isQwen()

    suspend fun generateStreaming(
        text: String,
        speed: Float,
        model: OfflineTtsModel,
        speakerId: Int,
        onChunk: (FloatArray) -> Boolean,
    ): QwenEngine.NativeResult = withContext(Dispatchers.IO) {
        check(model.isQwen()) { "当前模型不支持流式合成" }
        val checkedSpeaker = OfflineTtsVoices.coerce(model, speakerId)
        while (true) {
            ensureQwen(model)
            val readLock = qwenAccess.readLock()
            readLock.lock()
            try {
                val engine = qwen
                if (engine != null && loadedModel == model) {
                    return@withContext engine.synthesizeStreaming(
                        text = text,
                        params = QwenEngine.NativeParams(
                            languageId = 2055,
                            speaker = OfflineTtsVoices.qwenSpeakerName(checkedSpeaker),
                            maxAudioTokens = 768,
                        ),
                        callback = QwenEngine.AudioChunkCallback(onChunk),
                    )
                }
            } finally {
                readLock.unlock()
            }
        }
        error("unreachable")
    }

    /**
     * sherpa's native generate call cannot be interrupted. Releasing its
     * OfflineTts object while generate is still running destroys ONNX Runtime
     * mutexes and aborts the process, so close waits behind the generation lock.
     */
    fun closeAsync() {
        closeScope.launch {
            mutex.withLock {
                releaseBackends()
            }
        }
    }

    suspend fun closeNow() {
        mutex.withLock {
            releaseBackends()
        }
    }

    private fun create(model: OfflineTtsModel): OfflineTts {
        check(isReady(model)) { "离线语音模型还没有下载" }
        val config = when (model) {
            OfflineTtsModel.MELO -> {
                val dir = meloModels.modelFile.parentFile ?: error("找不到 MeloTTS 模型目录")
                getOfflineTtsConfig(
                    modelDir = dir.absolutePath,
                    modelName = meloModels.modelFile.name,
                    lexicon = "lexicon.txt",
                    ruleFsts = listOf("phone.fst", "date.fst", "number.fst", "new_heteronym.fst")
                        .joinToString(",") { File(dir, it).absolutePath },
                    numThreads = 4,
                )
            }
            OfflineTtsModel.AISHELL3 -> {
                val dir = voiceModels.root(VoiceModelId.AISHELL3_TTS)
                getOfflineTtsConfig(
                    modelDir = dir.absolutePath,
                    modelName = "vits-aishell3.int8.onnx",
                    lexicon = "lexicon.txt",
                    ruleFsts = listOf("phone.fst", "date.fst", "number.fst", "new_heteronym.fst")
                        .joinToString(",") { File(dir, it).absolutePath },
                    numThreads = 4,
                )
            }
            OfflineTtsModel.KOKORO -> {
                val parent = voiceModels.root(VoiceModelId.KOKORO_TTS)
                val dir = File(parent, "kokoro-int8-multi-lang-v1_1")
                getOfflineTtsConfig(
                    modelDir = dir.absolutePath,
                    modelName = "model.int8.onnx",
                    voices = "voices.bin",
                    lexicon = "lexicon-us-en.txt,lexicon-zh.txt",
                    dataDir = File(dir, "espeak-ng-data").absolutePath,
                    ruleFsts = listOf("phone-zh.fst", "date-zh.fst", "number-zh.fst")
                        .joinToString(",") { File(dir, it).absolutePath },
                    numThreads = 4,
                )
            }
            OfflineTtsModel.QWEN3_06B_Q8,
            OfflineTtsModel.QWEN3_17B_Q4 -> error("Qwen3-TTS 不使用 sherpa-onnx")
        }
        return OfflineTts(config = config)
    }

    private suspend fun generateQwenConcurrent(
        text: String,
        model: OfflineTtsModel,
        speakerId: Int,
    ): GeneratedAudio = withContext(Dispatchers.IO) {
        while (true) {
            ensureQwen(model)
            val readLock = qwenAccess.readLock()
            readLock.lock()
            try {
                val engine = qwen
                if (engine != null && loadedModel == model) {
                    val result = engine.synthesize(
                        text = text,
                        params = QwenEngine.NativeParams(
                            languageId = 2055,
                            speaker = OfflineTtsVoices.qwenSpeakerName(speakerId),
                            maxAudioTokens = 768,
                        ),
                    )
                    if (!result.success || result.audio == null) {
                        error(result.errorMsg ?: "Qwen3-TTS 合成失败")
                    }
                    return@withContext GeneratedAudio(
                        result.audio,
                        result.sampleRate.takeIf { it > 0 } ?: 24_000,
                    )
                }
            } finally {
                readLock.unlock()
            }
        }
        error("unreachable")
    }

    private fun ensureQwen(model: OfflineTtsModel) {
        synchronized(qwenStateLock) {
            if (loadedModel == model && qwen != null) return
            qwenAccess.writeLock().withLock {
                if (loadedModel != model || qwen == null) {
                    tts?.release()
                    tts = null
                    qwen?.close()
                    qwen = createQwen(model)
                    loadedModel = model
                }
            }
        }
    }

    private fun createQwen(model: OfflineTtsModel): QwenEngine {
        check(isReady(model)) {
            "Qwen3-TTS 需要 Android 12+、arm64 手机并先下载模型"
        }
        val (id, talkerName) = when (model) {
            OfflineTtsModel.QWEN3_06B_Q8 ->
                VoiceModelId.QWEN3_TTS_06B_Q8 to
                    "qwen-talker-0.6b-customvoice-Q8_0.gguf"
            OfflineTtsModel.QWEN3_17B_Q4 ->
                VoiceModelId.QWEN3_TTS_17B_Q4 to
                    "qwen-talker-1.7b-customvoice-Q4_K_M.gguf"
            else -> error("不是 Qwen3-TTS 模型")
        }
        val root = voiceModels.root(id)
        val engine = QwenEngine()
        engine.setBackendPreference(QwenEngine.BACKEND_CPU)
        engine.setCpuThreads(
            Runtime.getRuntime().availableProcessors()
                .coerceIn(2, 4),
        )
        if (!engine.loadModels(root.absolutePath, talkerName)) {
            val message = engine.getLastError() ?: "Qwen3-TTS 模型加载失败"
            engine.close()
            error(message)
        }
        return engine
    }

    private fun releaseBackends() {
        tts?.release()
        tts = null
        synchronized(qwenStateLock) {
            qwenAccess.writeLock().withLock {
                qwen?.close()
                qwen = null
                loadedModel = null
            }
        }
    }

    private fun OfflineTtsModel.isQwen(): Boolean =
        this == OfflineTtsModel.QWEN3_06B_Q8 ||
            this == OfflineTtsModel.QWEN3_17B_Q4
}
