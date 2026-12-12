package com.booknext.app.voice

import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
class MeloTtsEngine @Inject constructor(
    private val models: MeloTtsModelManager,
) {
    private val mutex = Mutex()
    private var tts: OfflineTts? = null

    val state = models.state

    fun isReady(): Boolean = models.isReady()

    suspend fun generate(
        text: String,
        speed: Float,
    ): GeneratedAudio = withContext(Dispatchers.Default) {
        mutex.withLock {
            val engine = tts ?: create().also { tts = it }
            engine.generate(text = text, sid = 0, speed = speed.coerceIn(0.5f, 2.0f))
        }
    }

    fun close() {
        tts?.release()
        tts = null
    }

    private fun create(): OfflineTts {
        check(models.isReady()) { "离线语音模型还没有下载" }
        val dir = models.modelFile.parentFile ?: error("找不到语音模型目录")
        val config = getOfflineTtsConfig(
            modelDir = dir.absolutePath,
            modelName = models.modelFile.name,
            lexicon = "lexicon.txt",
            ruleFsts = listOf("phone.fst", "date.fst", "number.fst", "new_heteronym.fst")
                .joinToString(",") { File(dir, it).absolutePath },
            numThreads = 4,
        )
        return OfflineTts(config = config)
    }
}
