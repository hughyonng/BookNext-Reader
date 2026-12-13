package com.booknext.app.voice

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Optional real-device smoke test. It is skipped when the downloadable model has
 * not been installed, so regular instrumentation runs do not require a network
 * download or several dozen megabytes of local model data.
 */
@RunWith(AndroidJUnit4::class)
class MeloTtsSmokeTest {
    @Test
    fun mixedChineseNumberAndEnglishProducesFiniteAudio() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val models = MeloTtsModelManager(context, OkHttpClient())
        assumeTrue("MeloTTS model is not installed", models.isReady())
        val engine = MeloTtsEngine(models)
        try {
            engine.generate("你好。", speed = 1.0f)
            val rateText = "第1024章，他在2026年12月花了35.8元，买了一本指南。"
            val slow = engine.generate(rateText, speed = 0.7f)
            val normal = engine.generate(rateText, speed = 1.0f)
            Log.i(
                "MeloTtsSmokeTest",
                "speed=0.7 audioSeconds=${slow.samples.size.toDouble() / slow.sampleRate}; " +
                    "speed=1.0 audioSeconds=${normal.samples.size.toDouble() / normal.sampleRate}",
            )
            assertTrue(
                "MeloTTS speed 0.7 should be longer than 1.0",
                slow.samples.size > normal.samples.size,
            )
            listOf(
                "chinese" to "第1024章，他在2026年12月花了35.8元，买了一本指南。",
                "mixed" to "第1024章，他在2026年12月花了35.8元，买了一本《BookNext指南》。",
            ).forEach { (label, text) ->
                val startedAt = System.nanoTime()
                val audio = engine.generate(text, speed = 1.0f)
                logAndValidate(audio, elapsedSeconds(startedAt), label)
            }
        } finally {
            engine.close()
        }
    }

    private fun elapsedSeconds(startedAt: Long): Double =
        (System.nanoTime() - startedAt) / 1_000_000_000.0

    private fun logAndValidate(
        audio: com.k2fsa.sherpa.onnx.GeneratedAudio,
        generationSeconds: Double,
        label: String,
    ) {
        val audioSeconds = audio.samples.size.toDouble() / audio.sampleRate
        Log.i(
            "MeloTtsSmokeTest",
            "case=$label sampleRate=${audio.sampleRate} samples=${audio.samples.size} " +
                "audioSeconds=$audioSeconds generationSeconds=$generationSeconds " +
                "rtf=${generationSeconds / audioSeconds}",
        )
        assertTrue("No audio was generated", audio.samples.isNotEmpty())
        assertTrue("Invalid sample rate: ${audio.sampleRate}", audio.sampleRate > 0)
        assertTrue("Generated audio contains NaN or Infinity", audio.samples.all(Float::isFinite))
        assertTrue("Generated audio is silent", audio.samples.any { abs(it) > 1e-6f })
    }
}
