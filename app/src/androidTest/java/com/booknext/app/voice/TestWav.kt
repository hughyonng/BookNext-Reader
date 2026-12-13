package com.booknext.app.voice

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object TestWav {
    fun read(context: Context, assetName: String): FloatArray {
        val bytes = context.assets.open(assetName).use { it.readBytes() }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(buffer.int == 0x46464952) { "Not a RIFF WAV" }
        buffer.int
        require(buffer.int == 0x45564157) { "Not a WAVE file" }
        var sampleRate = 0
        var channels = 0
        var bits = 0
        var pcm = ByteArray(0)
        while (buffer.remaining() >= 8) {
            val id = buffer.int
            val size = buffer.int
            if (size < 0 || size > buffer.remaining()) break
            if (id == 0x20746d66) {
                val end = buffer.position() + size
                buffer.short
                channels = buffer.short.toInt()
                sampleRate = buffer.int
                buffer.int
                buffer.short
                bits = buffer.short.toInt()
                buffer.position(end)
            } else if (id == 0x61746164) {
                pcm = ByteArray(size)
                buffer.get(pcm)
            } else {
                buffer.position(buffer.position() + size)
            }
            if (size % 2 != 0 && buffer.remaining() > 0) buffer.get()
        }
        require(sampleRate == 16_000 && channels == 1 && bits == 16) {
            "Expected 16 kHz mono PCM16, got rate=$sampleRate channels=$channels bits=$bits"
        }
        val pcmBuffer = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(pcm.size / 2) { pcmBuffer.short / 32768.0f }
    }
}
