package com.booknext.app.voice

import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.getFeatureConfig
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
class SenseVoiceRecognizer @Inject constructor(
    private val models: SenseVoiceModelManager,
) {
    private val mutex = Mutex()
    private var recognizer: OfflineRecognizer? = null

    fun isReady(): Boolean = models.isReady()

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
        check(models.isReady()) { "离线语音识别模型还没有下载" }
        val config = OfflineRecognizerConfig(
            featConfig = getFeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = models.modelFile.absolutePath,
                    language = "auto",
                    useInverseTextNormalization = true,
                ),
                tokens = models.tokensFile.absolutePath,
                numThreads = 4,
                provider = "cpu",
                modelType = "sense_voice",
            ),
        )
        return OfflineRecognizer(config = config)
    }

    companion object {
        const val SAMPLE_RATE = 16_000
    }
}
