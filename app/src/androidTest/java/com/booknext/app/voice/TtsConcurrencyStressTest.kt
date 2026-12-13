package com.booknext.app.voice

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TtsConcurrencyStressTest {
    @Test
    fun switchingModelAndClosingWhileGeneratingDoesNotReleaseNativeEngineEarly() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = OfflineVoiceTtsEngine(
            MeloTtsModelManager(context, OkHttpClient()),
            VoiceModelDownloadManager(context, OkHttpClient()),
        )
        try {
            engine.generate("预热。", 1.0f, OfflineTtsModel.MELO, 0)
            repeat(3) { round ->
                val model = if (round % 2 == 0) {
                    OfflineTtsModel.AISHELL3
                } else {
                    OfflineTtsModel.KOKORO
                }
                val speaker = OfflineTtsVoices.defaults.getValue(model)
                val generation = async(Dispatchers.Default) {
                    engine.generate(
                        "这是并发切换和关闭压力测试。",
                        1.0f,
                        model,
                        speaker,
                    )
                }
                delay(40)
                engine.closeAsync()
                assertTrue(generation.await().samples.isNotEmpty())
                engine.generate("重建引擎。", 1.0f, model, speaker)
            }
        } finally {
            engine.closeNow()
        }
    }
}
