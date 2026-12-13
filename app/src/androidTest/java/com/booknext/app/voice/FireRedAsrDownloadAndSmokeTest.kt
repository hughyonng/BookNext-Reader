package com.booknext.app.voice

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FireRedAsrDownloadAndSmokeTest {
    @Test
    fun downloadVerifiedFilesAndTranscribeChineseWav() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val models = VoiceModelDownloadManager(context, OkHttpClient())
        if (!models.isReady(VoiceModelId.FIRERED_ASR)) {
            models.download(VoiceModelId.FIRERED_ASR)
            val result = models.states.first { states ->
                states[VoiceModelId.FIRERED_ASR] is VoiceModelDownloadState.Ready ||
                    states[VoiceModelId.FIRERED_ASR] is VoiceModelDownloadState.Failed
            }[VoiceModelId.FIRERED_ASR]
            if (result is VoiceModelDownloadState.Failed) {
                throw AssertionError(result.message)
            }
        }
        assertEquals(
            true,
            models.isReady(VoiceModelId.FIRERED_ASR),
        )

        val testContext = InstrumentationRegistry.getInstrumentation().context
        val samples = TestWav.read(testContext, "sensevoice_zh.wav")
        val startedAt = System.nanoTime()
        val recognizer = FireRedAsrRecognizer(models)
        val text = try {
            recognizer.transcribe(samples)
        } finally {
            recognizer.close()
        }
        val elapsedSeconds = (System.nanoTime() - startedAt) / 1_000_000_000.0
        Log.i(
            "FireRedAsrDownloadAndSmokeTest",
            "elapsedSeconds=$elapsedSeconds text=$text",
        )
        assertTrue("Test WAV is empty", samples.isNotEmpty())
        assertFalse("FireRedASR returned empty text", text.isBlank())
    }
}
