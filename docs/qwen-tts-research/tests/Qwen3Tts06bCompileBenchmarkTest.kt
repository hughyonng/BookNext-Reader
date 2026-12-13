package com.booknext.app.voice

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.qwen.tts.studio.engine.QwenEngine
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.max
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
class Qwen3Tts06bCompileBenchmarkTest {
    private val text = "第1024章，他打开手机里的 BookNext，听见窗外的雨已经停了。"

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
                    text,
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

    @Test
    fun streamingStartsBeforeCompletionAndCancelsCleanly() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val models = VoiceModelDownloadManager(context, OkHttpClient())
        assumeTrue(
            "Qwen3-TTS 0.6B is not installed",
            models.isReady(VoiceModelId.QWEN3_TTS_06B_Q8),
        )
        val root = models.root(VoiceModelId.QWEN3_TTS_06B_Q8)
        val talker = File(root, "qwen-talker-0.6b-customvoice-Q8_0.gguf")
        val monitor = ResourceMonitor()
        val engine = QwenEngine()
        try {
            engine.setBackendPreference(QwenEngine.BACKEND_CPU)
            engine.setCpuThreads(4)
            assertTrue(engine.loadModels(root.absolutePath, talker.name))
            monitor.record("loaded", captureLoad = true)
            val warmup = engine.synthesize(
                "你好。",
                params = QwenEngine.NativeParams(
                    languageId = 2055,
                    speaker = "serena",
                    maxAudioTokens = 64,
                ),
            )
            assertTrue(warmup.errorMsg.orEmpty(), warmup.success)

            val started = System.nanoTime()
            val firstChunkAt = AtomicLong(0)
            val chunkCount = AtomicInteger(0)
            val totalSamples = AtomicLong(0)
            val nonFinite = AtomicInteger(0)
            val nonSilent = AtomicBoolean(false)
            val streaming = monitor.runAndMeasure {
                engine.synthesizeStreaming(
                    text = text,
                    params = QwenEngine.NativeParams(
                        languageId = 2055,
                        speaker = "serena",
                        maxAudioTokens = 768,
                    ),
                    callback = QwenEngine.AudioChunkCallback { samples ->
                        val now = System.nanoTime()
                        firstChunkAt.compareAndSet(0, now)
                        chunkCount.incrementAndGet()
                        totalSamples.addAndGet(samples.size.toLong())
                        samples.forEach { sample ->
                            if (!sample.isFinite()) nonFinite.incrementAndGet()
                            if (kotlin.math.abs(sample) > 1e-6f) nonSilent.set(true)
                        }
                        true
                    },
                )
            }
            val elapsedSeconds = secondsSince(started)
            val firstChunkSeconds =
                (firstChunkAt.get() - started).takeIf { it > 0 }?.div(1_000_000_000.0)
            val audioSeconds = totalSamples.get().toDouble() / 24_000.0
            log(
                "streaming success=${streaming.success} chunks=${chunkCount.get()} " +
                    "samples=${totalSamples.get()} audio=$audioSeconds " +
                    "generate=$elapsedSeconds rtf=${elapsedSeconds / audioSeconds} " +
                    "firstChunk=$firstChunkSeconds " +
                    "nonFinite=${nonFinite.get()} nonSilent=${nonSilent.get()} " +
                    "loadAnonKb=${monitor.loadAnonKb} loadFileKb=${monitor.loadFileKb} " +
                    "peakAnonKb=${monitor.peakAnonKb} peakFileKb=${monitor.peakFileKb} " +
                    "error=${streaming.errorMsg.orEmpty()}",
            )
            assertTrue(streaming.errorMsg.orEmpty(), streaming.success)
            assertTrue("streaming returned a buffered result", streaming.audio == null)
            assertTrue("no streaming chunks", chunkCount.get() > 1)
            assertTrue("first chunk arrived after synthesis completed", firstChunkSeconds!! < elapsedSeconds)
            assertTrue("stream contains non-finite samples", nonFinite.get() == 0)
            assertTrue("stream contains only silence", nonSilent.get())

            val bufferedStarted = System.nanoTime()
            val buffered = engine.synthesize(
                text,
                params = QwenEngine.NativeParams(
                    languageId = 2055,
                    speaker = "serena",
                    maxAudioTokens = 768,
                ),
            )
            val bufferedSeconds = secondsSince(bufferedStarted)
            val bufferedAudioSeconds = (buffered.audio?.size ?: 0).toDouble() / 24_000.0
            log(
                "buffered success=${buffered.success} samples=${buffered.audio?.size ?: 0} " +
                    "audio=$bufferedAudioSeconds generate=$bufferedSeconds " +
                    "rtf=${bufferedSeconds / bufferedAudioSeconds} " +
                    "error=${buffered.errorMsg.orEmpty()}",
            )
            assertTrue(buffered.errorMsg.orEmpty(), buffered.success)

            val cancelChunks = AtomicInteger(0)
            val cancelledStarted = System.nanoTime()
            val cancelled = engine.synthesizeStreaming(
                text = text,
                params = QwenEngine.NativeParams(
                    languageId = 2055,
                    speaker = "serena",
                    maxAudioTokens = 768,
                ),
                callback = QwenEngine.AudioChunkCallback { samples ->
                    cancelChunks.incrementAndGet()
                    if (cancelChunks.get() == 1) {
                        log("cancel requested after ${samples.size} samples")
                        false
                    } else {
                        true
                    }
                },
            )
            log(
                "cancelled success=${cancelled.success} chunks=${cancelChunks.get()} " +
                    "elapsed=${secondsSince(cancelledStarted)} " +
                    "error=${cancelled.errorMsg.orEmpty()}",
            )
            assertTrue("cancel callback was never invoked", cancelChunks.get() > 0)
            assertTrue("cancelled synthesis reported success", !cancelled.success)

            val recovery = engine.synthesizeStreaming(
                text = "取消以后重新开始。",
                params = QwenEngine.NativeParams(
                    languageId = 2055,
                    speaker = "serena",
                    maxAudioTokens = 128,
                ),
                callback = QwenEngine.AudioChunkCallback { true },
            )
            log(
                "recovery success=${recovery.success} error=${recovery.errorMsg.orEmpty()}",
            )
            assertTrue(recovery.errorMsg.orEmpty(), recovery.success)
        } finally {
            monitor.stop()
            engine.close()
            monitor.record("closed")
        }
    }

    @Test
    fun q4LowMemoryVariantMeasuresMemoryAndStreaming() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.filesDir, "local_voice_models/qwen3-tts-0.6b-q4-test")
        val talker = File(root, "qwen-talker-0.6b-customvoice-Q4_K_M.gguf")
        val tokenizer = File(root, "qwen-tokenizer-12hz-Q4_K_M.gguf")
        assumeTrue(
            "Qwen3-TTS 0.6B Q4 test files are not installed",
            talker.isFile && tokenizer.isFile,
        )
        val monitor = ResourceMonitor()
        val engine = QwenEngine()
        try {
            engine.setBackendPreference(QwenEngine.BACKEND_CPU)
            engine.setCpuThreads(4)
            assertTrue(engine.loadModels(root.absolutePath, talker.name))
            monitor.record("q4-loaded", captureLoad = true)
            val warmup = engine.synthesize(
                "你好。",
                params = QwenEngine.NativeParams(
                    languageId = 2055,
                    speaker = "serena",
                    maxAudioTokens = 64,
                ),
            )
            assertTrue(warmup.errorMsg.orEmpty(), warmup.success)

            val started = System.nanoTime()
            val firstChunkAt = AtomicLong(0)
            val chunkCount = AtomicInteger(0)
            val totalSamples = AtomicLong(0)
            val streaming = monitor.runAndMeasure {
                engine.synthesizeStreaming(
                    text = text,
                    params = QwenEngine.NativeParams(
                        languageId = 2055,
                        speaker = "serena",
                        maxAudioTokens = 768,
                    ),
                    callback = QwenEngine.AudioChunkCallback { samples ->
                        firstChunkAt.compareAndSet(0, System.nanoTime())
                        chunkCount.incrementAndGet()
                        totalSamples.addAndGet(samples.size.toLong())
                        true
                    },
                )
            }
            val elapsedSeconds = secondsSince(started)
            val firstChunkSeconds =
                (firstChunkAt.get() - started).takeIf { it > 0 }?.div(1_000_000_000.0)
            val audioSeconds = totalSamples.get().toDouble() / 24_000.0
            log(
                "q4-streaming success=${streaming.success} chunks=${chunkCount.get()} " +
                    "samples=${totalSamples.get()} audio=$audioSeconds " +
                    "generate=$elapsedSeconds rtf=${elapsedSeconds / audioSeconds} " +
                    "firstChunk=$firstChunkSeconds nativeMs=${streaming.timeMs} " +
                    "loadAnonKb=${monitor.loadAnonKb} loadFileKb=${monitor.loadFileKb} " +
                    "peakAnonKb=${monitor.peakAnonKb} peakFileKb=${monitor.peakFileKb} " +
                    "error=${streaming.errorMsg.orEmpty()}",
            )
            assertTrue(streaming.errorMsg.orEmpty(), streaming.success)
            assertTrue("no Q4 streaming chunks", chunkCount.get() > 1)
            assertTrue("Q4 first chunk arrived after completion", firstChunkSeconds!! < elapsedSeconds)
        } finally {
            monitor.stop()
            engine.close()
            monitor.record("q4-closed")
        }
    }

    @Test
    fun batchConfigurationsMeasureAggregateThroughput() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val models = VoiceModelDownloadManager(context, OkHttpClient())
        assumeTrue(
            "Qwen3-TTS 0.6B is not installed",
            models.isReady(VoiceModelId.QWEN3_TTS_06B_Q8),
        )
        val root = models.root(VoiceModelId.QWEN3_TTS_06B_Q8)
        val talker = File(root, "qwen-talker-0.6b-customvoice-Q8_0.gguf")
        val texts = listOf(
            "雨停以后，他推开窗，看见远处的灯火一盏一盏亮起来。",
            "院里的老树落下几片叶子，风从走廊尽头缓缓吹过。",
            "她合上书本，问他要不要一起出去走一走，顺便买些东西。",
            "夜色慢慢沉下来，街道上的人声也变得越来越远。",
        )
        val configurations = listOf(
            Triple(1, 4096, listOf(texts[0])),
            Triple(2, 1024, texts.take(2)),
            Triple(4, 1024, texts),
            Triple(4, 1536, texts),
        )

        configurations.forEach { (batch, seqLen, selectedTexts) ->
            val monitor = ResourceMonitor()
            val engine = QwenEngine()
            try {
                engine.setBackendPreference(QwenEngine.BACKEND_CPU)
                engine.setCpuThreads(4)
                assertTrue("setMaxBatch($batch)", engine.setMaxBatch(batch))
                assertTrue("setMaxSeqLen($seqLen)", engine.setMaxSeqLen(seqLen))
                assertTrue(engine.loadModels(root.absolutePath, talker.name))
                monitor.record("batch=$batch seq=$seqLen loaded", captureLoad = true)
                val warmup = engine.synthesize(
                    "你好。",
                    params = QwenEngine.NativeParams(
                        languageId = 2055,
                        speaker = "serena",
                        maxAudioTokens = 64,
                    ),
                )
                assertTrue(warmup.errorMsg.orEmpty(), warmup.success)

                val started = System.nanoTime()
                val results = coroutineScope {
                    selectedTexts.map { text ->
                        async(Dispatchers.Default) {
                            engine.synthesize(
                                text = text,
                                params = QwenEngine.NativeParams(
                                    languageId = 2055,
                                    speaker = "serena",
                                    maxAudioTokens = 256,
                                ),
                            )
                        }
                    }.awaitAll()
                }
                val elapsed = secondsSince(started)
                val audioSeconds = results.sumOf {
                    (it.audio?.size ?: 0).toDouble() / it.sampleRate.coerceAtLeast(1)
                }
                val errors = results.filterNot { it.success }
                log(
                    "batch=$batch seq=$seqLen requests=${selectedTexts.size} " +
                        "audio=$audioSeconds generate=$elapsed rtf=${elapsed / audioSeconds} " +
                        "perRequestRtf=${elapsed / audioSeconds / selectedTexts.size} " +
                        "loadAnonKb=${monitor.loadAnonKb} loadFileKb=${monitor.loadFileKb} " +
                        "peakAnonKb=${monitor.peakAnonKb} peakFileKb=${monitor.peakFileKb} " +
                        "errors=${errors.joinToString(" | ") { it.errorMsg.orEmpty() }}",
                )
                assertTrue("batch=$batch had failed requests", errors.isEmpty())
                assertTrue(
                    "batch=$batch produced no audio",
                    results.all { (it.audio?.isNotEmpty() ?: false) },
                )
            } finally {
                monitor.stop()
                engine.close()
                monitor.record("batch=$batch seq=$seqLen closed")
            }
        }
    }

    @Test
    fun realisticChunkBatchThroughput() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val models = VoiceModelDownloadManager(context, OkHttpClient())
        assumeTrue(
            "Qwen3-TTS 0.6B is not installed",
            models.isReady(VoiceModelId.QWEN3_TTS_06B_Q8),
        )
        val root = models.root(VoiceModelId.QWEN3_TTS_06B_Q8)
        val talker = File(root, "qwen-talker-0.6b-customvoice-Q8_0.gguf")
        val texts = listOf(
            "第1024章，他打开手机里的 BookNext，听见窗外的雨已经停了。走廊尽头传来轻轻的脚步声，远处的灯火一盏一盏亮起来，像是在提醒他，漫长的一天终于要结束了。",
            "院里的老树落下几片叶子，风从走廊尽头缓缓吹过。她合上书本，问他要不要一起出去走一走，顺便买些东西。夜色慢慢沉下来，街道上的人声也变得越来越远，只剩屋檐下的雨滴还在一下一下敲着石阶。",
            "他沿着河岸慢慢往前走，水面映着城市的灯光。有人在桥上停下脚步，也有人在树下低声交谈。风吹过衣角的时候，他忽然想起许多年前的一个傍晚，那时他们还年轻，总觉得未来有无数条路可以选。",
            "窗外的天已经亮了，书页还停在昨夜读过的地方。她起身给自己倒了一杯温水，把散落的笔记重新整理好。新的一天并不需要宏大的计划，只要先读完眼前这一章，再决定接下来要去哪里。",
        )
        val configurations = listOf(
            Triple(1, 4096, listOf(texts[0])),
            Triple(2, 1024, texts.take(2)),
            Triple(4, 1024, texts),
            Triple(4, 512, texts),
        )

        configurations.forEach { (batch, seqLen, selectedTexts) ->
            val monitor = ResourceMonitor()
            val engine = QwenEngine()
            try {
                engine.setBackendPreference(QwenEngine.BACKEND_CPU)
                engine.setCpuThreads(4)
                assertTrue("setMaxBatch($batch)", engine.setMaxBatch(batch))
                assertTrue("setMaxSeqLen($seqLen)", engine.setMaxSeqLen(seqLen))
                assertTrue(engine.loadModels(root.absolutePath, talker.name))
                monitor.record("realistic batch=$batch seq=$seqLen loaded", captureLoad = true)
                val warmup = engine.synthesize(
                    "你好。",
                    params = QwenEngine.NativeParams(
                        languageId = 2055,
                        speaker = "serena",
                        maxAudioTokens = 64,
                    ),
                )
                assertTrue(warmup.errorMsg.orEmpty(), warmup.success)

                val started = System.nanoTime()
                val results = coroutineScope {
                    selectedTexts.map { text ->
                        async(Dispatchers.Default) {
                            engine.synthesize(
                                text = text,
                                params = QwenEngine.NativeParams(
                                    languageId = 2055,
                                    speaker = "serena",
                                    maxAudioTokens = 384,
                                ),
                            )
                        }
                    }.awaitAll()
                }
                val elapsed = secondsSince(started)
                val audioSeconds = results.sumOf {
                    (it.audio?.size ?: 0).toDouble() / it.sampleRate.coerceAtLeast(1)
                }
                val errors = results.filterNot { it.success }
                log(
                    "realistic batch=$batch seq=$seqLen requests=${selectedTexts.size} " +
                        "audio=$audioSeconds generate=$elapsed rtf=${elapsed / audioSeconds} " +
                        "perRequestRtf=${elapsed / audioSeconds / selectedTexts.size} " +
                        "loadAnonKb=${monitor.loadAnonKb} loadFileKb=${monitor.loadFileKb} " +
                        "peakAnonKb=${monitor.peakAnonKb} peakFileKb=${monitor.peakFileKb} " +
                        "errors=${errors.joinToString(" | ") { it.errorMsg.orEmpty() }}",
                )
                assertTrue("realistic batch=$batch had failed requests", errors.isEmpty())
                assertTrue(
                    "realistic batch=$batch produced no audio",
                    results.all { (it.audio?.isNotEmpty() ?: false) },
                )
            } finally {
                monitor.stop()
                engine.close()
                monitor.record("realistic batch=$batch seq=$seqLen closed")
            }
        }
    }

    private class ResourceMonitor {
        @Volatile var loadAnonKb: Long = 0
        @Volatile var loadFileKb: Long = 0
        @Volatile var peakAnonKb: Long = 0
        @Volatile var peakFileKb: Long = 0
        private val running = AtomicBoolean(true)
        private val monitor = thread(name = "qwen-stream-memory", isDaemon = true) {
            while (running.get()) {
                readStatus()?.let { (anon, file) ->
                    peakAnonKb = max(peakAnonKb, anon)
                    peakFileKb = max(peakFileKb, file)
                }
                Thread.sleep(100)
            }
        }

        fun <T> runAndMeasure(block: () -> T): T {
            readStatus()?.let { (anon, file) ->
                peakAnonKb = max(peakAnonKb, anon)
                peakFileKb = max(peakFileKb, file)
            }
            return try {
                block()
            } finally {
                readStatus()?.let { (anon, file) ->
                    peakAnonKb = max(peakAnonKb, anon)
                    peakFileKb = max(peakFileKb, file)
                }
            }
        }

        fun record(label: String, captureLoad: Boolean = false) {
            val (anon, file) = readStatus() ?: return
            if (captureLoad) {
                loadAnonKb = anon
                loadFileKb = file
            }
            log("$label rssAnonKb=$anon rssFileKb=$file")
        }

        fun stop() {
            running.set(false)
            monitor.join(1_000)
        }
    }

    private companion object {
        const val TAG = "Qwen3TtsStreamBenchmark"

        fun secondsSince(started: Long): Double =
            (System.nanoTime() - started) / 1_000_000_000.0

        fun log(message: String) {
            Log.i(TAG, message)
        }

        fun readStatus(): Pair<Long, Long>? {
            val lines = runCatching { File("/proc/self/status").readLines() }.getOrNull()
                ?: return null
            val anon = lines.firstOrNull { it.startsWith("RssAnon:") }
                ?.filter(Char::isDigit)?.toLongOrNull() ?: 0L
            val file = lines.firstOrNull { it.startsWith("RssFile:") }
                ?.filter(Char::isDigit)?.toLongOrNull() ?: 0L
            return anon to file
        }
    }
}
