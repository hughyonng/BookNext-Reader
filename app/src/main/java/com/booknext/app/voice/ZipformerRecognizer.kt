package com.booknext.app.voice

import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.getFeatureConfig
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
class ZipformerRecognizer @Inject constructor(
    private val models: VoiceModelDownloadManager,
) {
    private val mutex = Mutex()
    private var recognizer: OnlineRecognizer? = null

    fun isReady(): Boolean = models.isReady(VoiceModelId.STREAMING_ZIPFORMER_ASR)

    suspend fun transcribe(samples: FloatArray): String = withContext(Dispatchers.Default) {
        mutex.withLock {
            val engine = recognizer ?: create().also { recognizer = it }
            val stream = engine.createStream()
            try {
                stream.acceptWaveform(samples, SAMPLE_RATE)
                while (engine.isReady(stream)) engine.decode(stream)
                stream.inputFinished()
                while (engine.isReady(stream)) engine.decode(stream)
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

    private fun create(): OnlineRecognizer {
        check(isReady()) { "Streaming Zipformer 还没有下载" }
        val dir = models.root(VoiceModelId.STREAMING_ZIPFORMER_ASR)
        val config = OnlineRecognizerConfig(
            featConfig = getFeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = File(dir, "encoder.int8.onnx").absolutePath,
                    decoder = File(dir, "decoder.int8.onnx").absolutePath,
                    joiner = File(dir, "joiner.int8.onnx").absolutePath,
                ),
                tokens = File(dir, "tokens.txt").absolutePath,
                numThreads = 4,
                modelType = "zipformer",
            ),
            decodingMethod = "greedy_search",
        )
        return OnlineRecognizer(config = config)
    }

    companion object {
        const val SAMPLE_RATE = 16_000
    }
}
