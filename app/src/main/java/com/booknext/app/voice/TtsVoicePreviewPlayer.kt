package com.booknext.app.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@Singleton
class TtsVoicePreviewPlayer @Inject constructor(
    private val engine: OfflineVoiceTtsEngine,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var track: AudioTrack? = null

    fun preview(model: OfflineTtsModel, speakerId: Int) {
        stop()
        if (!engine.isReady(model)) return
        job = scope.launch {
            val audio = engine.generate(
                text = "你好，这是当前音色的试听。第1024章。",
                speed = 1.0f,
                model = model,
                speakerId = speakerId,
            )
            if (audio.samples.isEmpty()) return@launch
            val minBuffer = AudioTrack.getMinBufferSize(
                audio.sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_FLOAT,
            ).coerceAtLeast(4096)
            val output = AudioTrack(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build(),
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setSampleRate(audio.sampleRate)
                    .build(),
                minBuffer,
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE,
            )
            track = output
            output.play()
            var offset = 0
            while (offset < audio.samples.size) {
                val count = minOf(4096, audio.samples.size - offset)
                val written = output.write(
                    audio.samples,
                    offset,
                    count,
                    AudioTrack.WRITE_BLOCKING,
                )
                if (written <= 0) break
                offset += written
            }
            runCatching { output.stop() }
            output.release()
            if (track === output) track = null
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        track?.let {
            runCatching { it.pause() }
            runCatching { it.flush() }
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        track = null
    }
}
