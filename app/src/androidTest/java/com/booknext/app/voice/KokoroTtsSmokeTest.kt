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
            val startedAt = System.nanoTime()
            val audio = tts.generate(
                text = "第1024章，他打开了 BookNext。",
                sid = 45,
                speed = 1.0f,
            )
            val generationSeconds = (System.nanoTime() - startedAt) / 1_000_000_000.0
            val audioSeconds = audio.samples.size.toDouble() / audio.sampleRate
            Log.i(
                "KokoroTtsSmokeTest",
                "sampleRate=${audio.sampleRate} samples=${audio.samples.size} " +
                    "audioSeconds=$audioSeconds generationSeconds=$generationSeconds " +
                    "rtf=${generationSeconds / audioSeconds}",
            )
            assertTrue("No audio was generated", audio.samples.isNotEmpty())
            assertTrue("Generated audio contains NaN or Infinity", audio.samples.all(Float::isFinite))
            assertTrue("Generated audio is silent", audio.samples.any { abs(it) > 1e-6f })
        } finally {
            tts.release()
        }
    }
}
