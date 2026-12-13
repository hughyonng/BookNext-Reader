package com.booknext.app.voice

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineVoiceTtsSelectionTest {
    @Test
    fun selectedTtsModelsAllGenerateFiniteAudio() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val melo = MeloTtsModelManager(context, OkHttpClient())
        val voiceModels = VoiceModelDownloadManager(context, OkHttpClient())
        val engine = OfflineVoiceTtsEngine(melo, voiceModels)
        try {
            OfflineTtsModel.entries.filter(engine::isReady).forEach { model ->
                val audio = engine.generate(
                    "第1024章，他打开了 BookNext。",
                    1.0f,
                    model,
                    OfflineTtsVoices.defaults.getValue(model),
                )
                val seconds = audio.samples.size.toDouble() / audio.sampleRate
                Log.i(
                    "OfflineVoiceTtsSelectionTest",
                    "model=${model.key} sampleRate=${audio.sampleRate} " +
                        "samples=${audio.samples.size} audioSeconds=$seconds",
                )
                assertTrue("${model.key} generated no audio", audio.samples.isNotEmpty())
                assertTrue("${model.key} generated invalid audio", audio.samples.all(Float::isFinite))
                assertTrue(
                    "${model.key} generated silence",
                    audio.samples.any { kotlin.math.abs(it) > 1e-6f },
                )
            }
            generate(
                engine,
                OfflineTtsModel.AISHELL3,
                OfflineTtsVoices.options(OfflineTtsModel.AISHELL3)
                    .first { it.speakerId == 21 }
                    .speakerId,
            )
            generate(
                engine,
                OfflineTtsModel.KOKORO,
                OfflineTtsVoices.options(OfflineTtsModel.KOKORO)
                    .first { it.speakerId == 47 }
                    .speakerId,
            )
        } finally {
            engine.closeNow()
        }
    }

    private suspend fun generate(
        engine: OfflineVoiceTtsEngine,
        model: OfflineTtsModel,
        speakerId: Int,
    ) {
        val audio = engine.generate("音色切换测试。", 1.0f, model, speakerId)
        Log.i(
            "OfflineVoiceTtsSelectionTest",
            "speaker=${model.key}:$speakerId sampleRate=${audio.sampleRate} " +
                "samples=${audio.samples.size}",
        )
        assertTrue("${model.key}:$speakerId generated no audio", audio.samples.isNotEmpty())
        assertTrue(
            "${model.key}:$speakerId generated invalid audio",
            audio.samples.all(Float::isFinite),
        )
    }
}
