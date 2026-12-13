package com.booknext.app.voice

import com.k2fsa.sherpa.onnx.OfflineFireRedAsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.getFeatureConfig
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
class FireRedAsrRecognizer @Inject constructor(
    private val models: VoiceModelDownloadManager,
) {
    private val mutex = Mutex()
    private var recognizer: OfflineRecognizer? = null

    fun isReady(): Boolean = models.isReady(VoiceModelId.FIRERED_ASR)

    fun vadFile(): File = File(root(), "silero_vad.onnx")

    suspend fun transcribe(samples: FloatArray): String = withContext(Dispatchers.Default) {
        mutex.withLock {
            val engine = recognizer ?: create().also { recognizer = it }
            val stream = engine.createStream()
            try {
                stream.acceptWaveform(samples, SAMPLE_RATE)
                engine.decode(stream)
                engine.getResult(stream).text.trim()
            } finally {
                stream.release()
            }
        }
    }

    fun close() {
        recognizer?.release()
        recognizer = null
    }

    private fun create(): OfflineRecognizer {
        check(isReady()) { "FireRedASR 模型还没有下载" }
        val directory = root()
        val config = OfflineRecognizerConfig(
            featConfig = getFeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                fireRedAsr = OfflineFireRedAsrModelConfig(
                    encoder = File(directory, "encoder.int8.onnx").absolutePath,
                    decoder = File(directory, "decoder.int8.onnx").absolutePath,
                ),
                tokens = File(directory, "tokens.txt").absolutePath,
                numThreads = 4,
                provider = "cpu",
                modelType = "fire_red_asr",
            ),
        )
        return OfflineRecognizer(config = config)
    }

    private fun root(): File = models.root(VoiceModelId.FIRERED_ASR)

    companion object {
        const val SAMPLE_RATE = 16_000
    }
}
