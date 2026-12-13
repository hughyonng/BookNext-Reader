package com.booknext.app.voice

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KokoroTtsSmokeTest {
    @Test
    fun chineseAndEnglishProducesFiniteAudio() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val downloads = VoiceModelDownloadManager(context, OkHttpClient())
        assumeTrue("Kokoro is not installed", downloads.isReady(VoiceModelId.KOKORO_TTS))
        val parent = downloads.root(VoiceModelId.KOKORO_TTS)
        val modelDir = File(parent, "kokoro-int8-multi-lang-v1_1")
        val config = getOfflineTtsConfig(
            modelDir = modelDir.absolutePath,
            modelName = "model.int8.onnx",
            voices = "voices.bin",
            lexicon = "lexicon-us-en.txt,lexicon-zh.txt",
            dataDir = File(modelDir, "espeak-ng-data").absolutePath,
            ruleFsts = listOf("phone-zh.fst", "date-zh.fst", "number-zh.fst")
                .joinToString(",") { File(modelDir, it).absolutePath },
            numThreads = 4,
        )
        val tts = OfflineTts(config = config)
        try {
            val text = "第1024章，他打开了 BookNext。"
            val slow = tts.generate(text = text, sid = 45, speed = 0.7f)
            val normal = tts.generate(text = text, sid = 45, speed = 1.0f)
            val audio = normal
            listOf("0.7" to slow, "1.0" to normal).forEach { (speed, generated) ->
                val audioSeconds = generated.samples.size.toDouble() / generated.sampleRate
                val peak = generated.samples.maxOfOrNull { abs(it) } ?: 0f
                val rms = sqrt(
                    generated.samples.sumOf { sample -> (sample * sample).toDouble() } /
                        generated.samples.size.coerceAtLeast(1),
                )
                val clipped = generated.samples.count { abs(it) >= 1f }
                Log.i(
                    "KokoroTtsSmokeTest",
                    "speed=$speed sampleRate=${generated.sampleRate} samples=${generated.samples.size} " +
                        "audioSeconds=$audioSeconds peak=$peak rms=$rms clipped=$clipped",
                )
            }
            assertTrue(
                "Kokoro speed 0.7 should be longer than 1.0",
                slow.samples.size > normal.samples.size,
            )
            assertTrue("No audio was generated", audio.samples.isNotEmpty())
            assertTrue("Generated audio contains NaN or Infinity", audio.samples.all(Float::isFinite))
            assertTrue("Generated audio is silent", audio.samples.any { abs(it) > 1e-6f })
        } finally {
            tts.release()
        }
    }
}
