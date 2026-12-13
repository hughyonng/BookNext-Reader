package com.booknext.app.voice

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SenseVoiceSmokeTest {
    @Test
    fun officialChineseWavHasSpeechAndProducesText() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val models = SenseVoiceModelManager(context, OkHttpClient())
        assumeTrue("SenseVoice model is not installed", models.isReady())
        val testContext = InstrumentationRegistry.getInstrumentation().context
        val samples = TestWav.read(testContext, "sensevoice_zh.wav")
        assertTrue("Official test WAV is empty", samples.isNotEmpty())

        val vad = Vad(
            config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = models.vadFile.absolutePath,
                    threshold = 0.5f,
                    minSilenceDuration = 0.45f,
                    minSpeechDuration = 0.2f,
                    windowSize = 512,
                    maxSpeechDuration = 12f,
                ),
                sampleRate = 16_000,
                numThreads = 1,
            ),
        )
        var detectedSpeech = false
        try {
            var offset = 0
            while (offset < samples.size) {
                val count = minOf(512, samples.size - offset)
                val chunk = samples.copyOfRange(offset, offset + count)
                vad.acceptWaveform(chunk)
                if (!vad.empty()) vad.pop()
                detectedSpeech = detectedSpeech || vad.isSpeechDetected()
                offset += count
            }
            vad.flush()
            if (!vad.empty()) vad.pop()
            detectedSpeech = detectedSpeech || vad.isSpeechDetected()
        } finally {
            vad.release()
        }
        assertTrue("Silero VAD did not detect speech in the official WAV", detectedSpeech)

        val startedAt = System.nanoTime()
        val recognizer = SenseVoiceRecognizer(models)
        val text = try {
            recognizer.transcribe(samples)
        } finally {
            recognizer.close()
        }
        val elapsedSeconds = (System.nanoTime() - startedAt) / 1_000_000_000.0
        Log.i(
            "SenseVoiceSmokeTest",
            "samples=${samples.size} audioSeconds=${samples.size / 16_000.0} " +
                "elapsedSeconds=$elapsedSeconds text=$text",
        )
        assertFalse("SenseVoice returned empty text", text.isBlank())
    }

}
