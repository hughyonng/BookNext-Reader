package com.booknext.app.voice

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StreamingZipformerSmokeTest {
    @Test
    fun officialChineseWavProducesText() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val downloads = VoiceModelDownloadManager(appContext, OkHttpClient())
        val spec = VoiceModelSpecs.zipformer
        for (fileSpec in spec.files) {
            val file = File(downloads.root(VoiceModelId.STREAMING_ZIPFORMER_ASR), fileSpec.path)
            val actualHash = if (file.isFile) sha256(file) else "missing"
            Log.i(
                "StreamingZipformerSmokeTest",
                "ready=${downloads.isReady(VoiceModelId.STREAMING_ZIPFORMER_ASR)} " +
                    "path=${fileSpec.path} size=${file.length()}/${fileSpec.size} " +
                    "sha=$actualHash expected=${fileSpec.sha256}",
            )
        }
        assumeTrue(
            "Streaming Zipformer is not installed",
            downloads.isReady(VoiceModelId.STREAMING_ZIPFORMER_ASR),
        )
        val samples = TestWav.read(
            InstrumentationRegistry.getInstrumentation().context,
            "sensevoice_zh.wav",
        )
        val recognizer = ZipformerRecognizer(downloads)
        try {
            val startedAt = System.nanoTime()
            val text = kotlinx.coroutines.runBlocking { recognizer.transcribe(samples) }
            val elapsedSeconds = (System.nanoTime() - startedAt) / 1_000_000_000.0
            Log.i(
                "StreamingZipformerSmokeTest",
                "elapsedSeconds=$elapsedSeconds text=$text",
            )
            assertFalse("Streaming Zipformer returned empty text", text.isBlank())
        } finally {
            recognizer.close()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
