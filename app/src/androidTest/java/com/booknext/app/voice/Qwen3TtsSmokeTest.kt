package com.booknext.app.voice

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Qwen3TtsSmokeTest {
    @Test
    fun downloadedQwenModelsProduceFiniteChineseAudio() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resultFile = File(context.filesDir, "qwen3_tts_benchmark.txt")
        resultFile.writeText("")
        val engine = OfflineVoiceTtsEngine(
            MeloTtsModelManager(context, OkHttpClient()),
            VoiceModelDownloadManager(context, OkHttpClient()),
        )
        val models = listOf(
            OfflineTtsModel.QWEN3_06B_Q8,
            OfflineTtsModel.QWEN3_17B_Q4,
        ).filter(engine::isReady)
        assumeTrue("No Qwen3-TTS model is installed", models.isNotEmpty())
        try {
            models.forEach { model ->
                val speaker = OfflineTtsVoices.defaults.getValue(model)
                val warmupStarted = System.nanoTime()
                engine.generate(
                    "你好。",
                    speed = 1.0f,
                    model = model,
                    speakerId = speaker,
                )
                Log.i(
                    "Qwen3TtsSmokeTest",
                    "model=${model.key} warmupSeconds=" +
                        (System.nanoTime() - warmupStarted) / 1_000_000_000.0,
                )
                resultFile.appendText(
                    "model=${model.key} warmupSeconds=" +
                        (System.nanoTime() - warmupStarted) / 1_000_000_000.0 + "\n",
                )
                repeat(2) { run ->
                    val startedAt = System.nanoTime()
                    val audio = engine.generate(
                        "第1024章，他打开手机里的 BookNext，听见窗外的雨已经停了。",
                        speed = 1.0f,
                        model = model,
                        speakerId = speaker,
                    )
                    val seconds = (System.nanoTime() - startedAt) / 1_000_000_000.0
                    val audioSeconds = audio.samples.size.toDouble() / audio.sampleRate
                    Log.i(
                        "Qwen3TtsSmokeTest",
                        "model=${model.key} run=$run sampleRate=${audio.sampleRate} " +
                            "audioSeconds=$audioSeconds generationSeconds=$seconds " +
                            "rtf=${seconds / audioSeconds}",
                    )
                    resultFile.appendText(
                        "model=${model.key} run=$run sampleRate=${audio.sampleRate} " +
                            "audioSeconds=$audioSeconds generationSeconds=$seconds " +
                            "rtf=${seconds / audioSeconds}\n",
                    )
                    writeWav(
                        File(context.filesDir, "qwen3_tts_${model.key}.wav"),
                        audio.samples,
                        audio.sampleRate,
                    )
                    assertTrue("${model.key} generated no audio", audio.samples.isNotEmpty())
                    assertTrue(
                        "${model.key} generated invalid audio",
                        audio.samples.all(Float::isFinite),
                    )
                    assertTrue(
                        "${model.key} generated silence",
                        audio.samples.any { kotlin.math.abs(it) > 1e-6f },
                    )
                }
            }
        } finally {
            engine.closeNow()
        }
    }

    private fun writeWav(file: File, samples: FloatArray, sampleRate: Int) {
        val dataBytes = samples.size * Short.SIZE_BYTES
        FileOutputStream(file).buffered().use { output ->
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray())
            header.putInt(36 + dataBytes)
            header.put("WAVE".toByteArray())
            header.put("fmt ".toByteArray())
            header.putInt(16)
            header.putShort(1)
            header.putShort(1)
            header.putInt(sampleRate)
            header.putInt(sampleRate * Short.SIZE_BYTES)
            header.putShort(Short.SIZE_BYTES.toShort())
            header.putShort(16)
            header.put("data".toByteArray())
            header.putInt(dataBytes)
            output.write(header.array())

            val pcm = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
            samples.forEach { sample ->
                if (pcm.remaining() < Short.SIZE_BYTES) {
                    output.write(pcm.array(), 0, pcm.position())
                    pcm.clear()
                }
                val scaled = (sample.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt()
                pcm.putShort(scaled.toShort())
            }
            output.write(pcm.array(), 0, pcm.position())
        }
    }
}
