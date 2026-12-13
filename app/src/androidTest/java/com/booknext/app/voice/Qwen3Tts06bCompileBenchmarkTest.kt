package com.booknext.app.voice

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.qwen.tts.studio.engine.QwenEngine
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Qwen3Tts06bCompileBenchmarkTest {
    @Test
    fun fixedTextMeasuresCompileVariant() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val models = VoiceModelDownloadManager(context, OkHttpClient())
        assumeTrue(
            "Qwen3-TTS 0.6B is not installed",
            models.isReady(VoiceModelId.QWEN3_TTS_06B_Q8),
        )
        val root = models.root(VoiceModelId.QWEN3_TTS_06B_Q8)
        val talker = File(root, "qwen-talker-0.6b-customvoice-Q8_0.gguf")
        val engine = QwenEngine()
        try {
            engine.setBackendPreference(QwenEngine.BACKEND_CPU)
            engine.setCpuThreads(4)
            assertTrue(engine.loadModels(root.absolutePath, talker.name))
            val warmup = engine.synthesize(
                "你好。",
                params = QwenEngine.NativeParams(
                    languageId = 2055,
                    speaker = "serena",
                    maxAudioTokens = 256,
                ),
            )
            assertTrue(warmup.errorMsg.orEmpty(), warmup.success)
            repeat(2) { run ->
                val result = engine.synthesize(
                    "第1024章，他打开手机里的 BookNext，听见窗外的雨已经停了。",
                    params = QwenEngine.NativeParams(
                        languageId = 2055,
                        speaker = "serena",
                        maxAudioTokens = 768,
                    ),
                )
                val audioSeconds = (result.audio?.size ?: 0).toDouble() /
                    result.sampleRate.coerceAtLeast(1)
                Log.i(
                    "Qwen3TtsCompileBenchmark",
                    "run=$run nativeMs=${result.timeMs} audioSeconds=$audioSeconds " +
                        "rtf=${result.timeMs / 1000.0 / audioSeconds}",
                )
                assertTrue(result.errorMsg.orEmpty(), result.success)
                assertTrue("no audio", (result.audio?.isNotEmpty() ?: false))
            }
        } finally {
            engine.close()
        }
    }
}
