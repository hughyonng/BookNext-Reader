package com.booknext.app.voice

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Qwen3TtsBatchSmokeTest {
    private val texts = listOf(
        "雨停以后，他推开窗，看见远处的灯火一盏一盏亮起来。",
        "院里的老树落下几片叶子，风从走廊尽头缓缓吹过。",
        "她合上书本，问他要不要一起出去走一走，顺便买些东西。",
        "夜色慢慢沉下来，街道上的人声也变得越来越远。",
    )

    @Test
    fun fourSentenceGroupsRunConcurrently() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val models = VoiceModelDownloadManager(context, OkHttpClient())
        assumeTrue(
            "Qwen3-TTS 0.6B is not installed",
            models.isReady(VoiceModelId.QWEN3_TTS_06B_Q8),
        )
        val engine = OfflineVoiceTtsEngine(
            MeloTtsModelManager(context, OkHttpClient()),
            models,
        )
        try {
            engine.generate(
                "你好。",
                speed = 1.0f,
                model = OfflineTtsModel.QWEN3_06B_Q8,
                speakerId = OfflineTtsVoices.defaults.getValue(OfflineTtsModel.QWEN3_06B_Q8),
            )

            val sequentialStarted = System.nanoTime()
            val sequential = texts.map {
                engine.generate(
                    it,
                    1.0f,
                    OfflineTtsModel.QWEN3_06B_Q8,
                    OfflineTtsVoices.defaults.getValue(OfflineTtsModel.QWEN3_06B_Q8),
                )
            }
            val sequentialSeconds =
                (System.nanoTime() - sequentialStarted) / 1_000_000_000.0

            val parallel2Started = System.nanoTime()
            val parallel2 = coroutineScope {
                texts.take(2).map {
                    async(Dispatchers.Default) {
                        engine.generate(
                            it,
                            1.0f,
                            OfflineTtsModel.QWEN3_06B_Q8,
                            OfflineTtsVoices.defaults.getValue(OfflineTtsModel.QWEN3_06B_Q8),
                        )
                    }
                }.awaitAll()
            }
            val parallel2Seconds =
                (System.nanoTime() - parallel2Started) / 1_000_000_000.0

            val parallelStarted = System.nanoTime()
            val parallel = coroutineScope {
                texts.map {
                    async(Dispatchers.Default) {
                        engine.generate(
                            it,
                            1.0f,
                            OfflineTtsModel.QWEN3_06B_Q8,
                            OfflineTtsVoices.defaults.getValue(OfflineTtsModel.QWEN3_06B_Q8),
                        )
                    }
                }.awaitAll()
            }
            val parallelSeconds =
                (System.nanoTime() - parallelStarted) / 1_000_000_000.0

            val sequentialAudio = sequential.sumOf { it.samples.size.toDouble() / it.sampleRate }
            val parallel2Audio = parallel2.sumOf { it.samples.size.toDouble() / it.sampleRate }
            val parallelAudio = parallel.sumOf { it.samples.size.toDouble() / it.sampleRate }
            val speedup = sequentialSeconds / parallelSeconds
            Log.i(
                "Qwen3TtsBatchSmokeTest",
                "sequential=${sequentialSeconds}s parallel2=${parallel2Seconds}s " +
                    "parallel4=${parallelSeconds}s " +
                    "speedup=${"%.2f".format(speedup)} " +
                    "sequentialAudio=${sequentialAudio}s parallelAudio=${parallelAudio}s " +
                    "sequentialRtf=${sequentialSeconds / sequentialAudio} " +
                    "parallel2Rtf=${parallel2Seconds / parallel2Audio} " +
                    "parallel4Rtf=${parallelSeconds / parallelAudio}",
            )
            assertTrue("sequential output empty", sequential.all { it.samples.isNotEmpty() })
            assertTrue("parallel output empty", parallel.all { it.samples.isNotEmpty() })
            assertTrue(
                "parallel output invalid",
                parallel.flatMap { it.samples.asList() }.all(Float::isFinite),
            )
        } finally {
            engine.closeNow()
        }
    }
}
