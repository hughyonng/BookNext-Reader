package com.booknext.app.voice

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig
import java.io.File
import kotlin.math.abs
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Manual benchmark for the AISHELL-3 Chinese-only candidate. The test is
 * skipped unless its files have been staged in the app-private model directory.
 */
@RunWith(AndroidJUnit4::class)
class Aishell3TtsSmokeTest {
    @Test
    fun chineseNumberTextProducesFiniteAudio() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val downloads = VoiceModelDownloadManager(context, OkHttpClient())
        assumeTrue(
            "AISHELL-3 is not installed",
            downloads.isReady(VoiceModelId.AISHELL3_TTS),
        )
        val dir = downloads.root(VoiceModelId.AISHELL3_TTS)
        val model = File(dir, "vits-aishell3.int8.onnx")
        val config = getOfflineTtsConfig(
            modelDir = dir.absolutePath,
            modelName = model.name,
            lexicon = "lexicon.txt",
            ruleFsts = listOf("phone.fst", "date.fst", "number.fst", "new_heteronym.fst")
                .joinToString(",") { File(dir, it).absolutePath },
            numThreads = 4,
        )
        val engine = OfflineTts(config = config)
        try {
            val text = "第1024章，他在2026年12月花了35.8元，买了一本指南。"
            val slow = engine.generate(text = text, sid = 10, speed = 0.7f)
            val normal = engine.generate(text = text, sid = 10, speed = 1.0f)
            Log.i(
                "Aishell3TtsSmokeTest",
                "speed=0.7 audioSeconds=${slow.samples.size.toDouble() / slow.sampleRate}; " +
                    "speed=1.0 audioSeconds=${normal.samples.size.toDouble() / normal.sampleRate}",
            )
            assertTrue(
                "AISHELL-3 speed 0.7 should be longer than 1.0",
                slow.samples.size > normal.samples.size,
            )
            repeat(2) { run ->
                val startedAt = System.nanoTime()
                val audio = engine.generate(text = text, sid = 10, speed = 1.0f)
                val generationSeconds = (System.nanoTime() - startedAt) / 1_000_000_000.0
                val audioSeconds = audio.samples.size.toDouble() / audio.sampleRate
                Log.i(
                    "Aishell3TtsSmokeTest",
                    "run=$run sampleRate=${audio.sampleRate} samples=${audio.samples.size} " +
                        "audioSeconds=$audioSeconds generationSeconds=$generationSeconds " +
                        "rtf=${generationSeconds / audioSeconds}",
                )
                assertTrue("No audio was generated", audio.samples.isNotEmpty())
                assertTrue("Invalid sample rate: ${audio.sampleRate}", audio.sampleRate > 0)
                assertTrue("Generated audio contains NaN or Infinity", audio.samples.all(Float::isFinite))
                assertTrue("Generated audio is silent", audio.samples.any { abs(it) > 1e-6f })
            }
        } finally {
            engine.release()
        }
    }
}
