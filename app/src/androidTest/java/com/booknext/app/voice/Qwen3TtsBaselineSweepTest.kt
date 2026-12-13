package com.booknext.app.voice

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.qwen.tts.studio.engine.QwenEngine
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.max
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline for the unmodified Danmoreng JNI library.
 *
 * The sweep distinguishes thread scheduling problems from missing ARM
 * instructions before replacing the native runtime. It intentionally tests
 * the already downloaded 0.6B model only; the 1.7B model remains unchanged.
 */
@RunWith(AndroidJUnit4::class)
class Qwen3TtsBaselineSweepTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val text = "第1024章，他打开手机里的 BookNext，听见窗外的雨已经停了。"

    @Test
    fun sweepThreadsAndAudioTokenLimits() = runBlocking {
        val models = VoiceModelDownloadManager(context, OkHttpClient())
        val root = models.root(VoiceModelId.QWEN3_TTS_06B_Q8)
        val talker = File(root, "qwen-talker-0.6b-customvoice-Q8_0.gguf")
        val codec = File(root, "qwen-tokenizer-12hz-Q8_0.gguf")
        assumeTrue("Qwen3-TTS 0.6B is not downloaded", talker.isFile && codec.isFile)

        val resultFile = File(context.filesDir, "qwen3_tts_baseline_sweep.txt")
        resultFile.writeText(
            buildString {
                appendLine("compileSdk=${android.os.Build.VERSION.SDK_INT}")
                appendLine("hardware=${android.os.Build.HARDWARE}")
                appendLine("soc=${android.os.Build.SOC_MODEL}")
                appendLine("text=$text")
            },
        )

        try {
            // Never oversubscribe the four performance cores. The old runtime
            // was already measured through six threads; five and six caused
            // severe barrier livelock once affinity was restricted correctly.
            (1..4).forEach { threadCount ->
                runConfiguration(
                    resultFile = resultFile,
                    root = root,
                    talker = talker,
                    threadCount = threadCount,
                    maxAudioTokens = 768,
                )
            }
            runConfiguration(
                resultFile = resultFile,
                root = root,
                talker = talker,
                threadCount = 4,
                maxAudioTokens = 256,
            )
        } finally {
            logMemory("after sweep", resultFile)
        }
    }

    private fun runConfiguration(
        resultFile: File,
        root: File,
        talker: File,
        threadCount: Int,
        maxAudioTokens: Int,
    ) {
        val engine = QwenEngine()
        val progressStart = AtomicLong(0)
        val firstProgress = AtomicLong(0)
        val lastProgress = AtomicLong(0)
        val lastTokens = AtomicLong(0)
        try {
            assertTrue("setCpuThreads($threadCount)", engine.setCpuThreads(threadCount))
            assertTrue(
                "load 0.6B at $threadCount threads",
                engine.loadModels(root.absolutePath, talker.name),
            )
            val warmupStarted = System.nanoTime()
            engine.synthesize(
                text = "你好。",
                params = QwenEngine.NativeParams(
                    languageId = 2055,
                    speaker = "vivian",
                    maxAudioTokens = 256,
                ),
            ).also {
                assertTrue("warmup failed: ${it.errorMsg}", it.success)
            }
            val warmupSeconds = secondsSince(warmupStarted)

            engine.setProgressCallback { generated, _ ->
                val now = System.nanoTime()
                progressStart.compareAndSet(0, now)
                firstProgress.compareAndSet(0, now)
                lastProgress.set(now)
                lastTokens.set(generated.toLong())
            }

            val started = System.nanoTime()
            val monitor = MonitoredSynthesis()
            val result = monitor.runAndMeasure {
                engine.synthesize(
                    text = text,
                    params = QwenEngine.NativeParams(
                        languageId = 2055,
                        speaker = "vivian",
                        maxAudioTokens = maxAudioTokens,
                    ),
                )
            }
            val generationSeconds = secondsSince(started)
            val audioSeconds = (result.audio ?: FloatArray(0)).size.toDouble() /
                result.sampleRate.coerceAtLeast(1)
            val firstProgressSeconds =
                (firstProgress.get() - started).takeIf { it > 0 }?.div(1_000_000_000.0)
            val arSeconds =
                (lastProgress.get() - firstProgress.get()).takeIf { it > 0 }
                    ?.div(1_000_000_000.0)
            val tailSeconds =
                (System.nanoTime() - lastProgress.get()).takeIf { it > 0 }
                    ?.div(1_000_000_000.0)
            val line = buildString {
                append("threads=$threadCount maxTokens=$maxAudioTokens ")
                append("warmup=$warmupSeconds ")
                append("audio=$audioSeconds generate=$generationSeconds ")
                append("rtf=${if (audioSeconds > 0) generationSeconds / audioSeconds else -1.0} ")
                append("nativeMs=${result.timeMs} firstProgress=$firstProgressSeconds ")
                append("arSpan=$arSeconds postAr=$tailSeconds tokens=${lastTokens.get()} ")
                append("peakRssAnonKb=${monitor.peakAnonKb} peakRssFileKb=${monitor.peakFileKb} ")
                append("success=${result.success} error=${result.errorMsg.orEmpty()}")
            }
            Log.i(TAG, line)
            resultFile.appendText(line + "\n")
            assertTrue("synthesis failed: ${result.errorMsg}", result.success)
            assertTrue("no audio", (result.audio ?: FloatArray(0)).isNotEmpty())
        } finally {
            engine.setProgressCallback(null)
            engine.close()
            logMemory("threads=$threadCount maxTokens=$maxAudioTokens closed", resultFile)
        }
    }

    private class MonitoredSynthesis {
        @Volatile var peakAnonKb: Long = 0
        @Volatile var peakFileKb: Long = 0

        fun <T> runAndMeasure(block: () -> T): T {
            val running = AtomicBoolean(true)
            val monitor = thread(name = "qwen-memory-monitor", isDaemon = true) {
                while (running.get()) {
                    readStatus()?.let { snapshot ->
                        peakAnonKb = max(peakAnonKb, snapshot.first)
                        peakFileKb = max(peakFileKb, snapshot.second)
                    }
                    Thread.sleep(100)
                }
            }
            return try {
                block()
            } finally {
                running.set(false)
                monitor.join(1_000)
            }
        }
    }

    private fun logMemory(label: String, resultFile: File) {
        val values = readStatus() ?: return
        val line = "$label rssAnonKb=${values.first} rssFileKb=${values.second}"
        Log.i(TAG, line)
        resultFile.appendText(line + "\n")
    }

    private companion object {
        const val TAG = "Qwen3TtsBaselineSweep"

        fun secondsSince(started: Long): Double =
            (System.nanoTime() - started) / 1_000_000_000.0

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
