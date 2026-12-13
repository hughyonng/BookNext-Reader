package com.booknext.app.voice

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FireRedAsrSmokeTest {
    @Test
    fun officialChineseWavProducesText() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val models = VoiceModelDownloadManager(context, OkHttpClient())
        assumeTrue(
            "FireRedASR model is not installed",
            models.isReady(VoiceModelId.FIRERED_ASR),
        )
        val testContext = InstrumentationRegistry.getInstrumentation().context
        val samples = TestWav.read(testContext, "sensevoice_zh.wav")
        assertTrue("Test WAV is empty", samples.isNotEmpty())

        val recognizer = FireRedAsrRecognizer(models)
        val texts = try {
            List(2) { run ->
                val startedAt = System.nanoTime()
                val text = recognizer.transcribe(samples)
                val elapsedSeconds =
                    (System.nanoTime() - startedAt) / 1_000_000_000.0
                Log.i(
                    "FireRedAsrSmokeTest",
                    "run=$run samples=${samples.size} " +
                        "audioSeconds=${samples.size / 16_000.0} " +
                        "elapsedSeconds=$elapsedSeconds text=$text",
                )
                text
            }
        } finally {
            recognizer.close()
        }
        assertTrue(
            "FireRedASR returned empty text",
            texts.all(String::isNotBlank),
        )

        val longSamples = FloatArray(samples.size * 5)
        repeat(5) { part ->
            samples.copyInto(longSamples, destinationOffset = part * samples.size)
        }
        val longRecognizer = FireRedAsrRecognizer(models)
        val longStartedAt = System.nanoTime()
        val longText = try {
            longRecognizer.transcribe(longSamples)
        } finally {
            longRecognizer.close()
        }
        val longElapsed = (System.nanoTime() - longStartedAt) / 1_000_000_000.0
        Log.i(
            "FireRedAsrSmokeTest",
            "long audioSeconds=${longSamples.size / 16_000.0} " +
                "elapsedSeconds=$longElapsed text=$longText",
        )
        assertTrue("FireRedASR returned empty text for long audio", longText.isNotBlank())
    }
}
