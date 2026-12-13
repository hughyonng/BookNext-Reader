package com.booknext.app.ui.reader

/**
 * Qwen streaming emits 80/160/320 ms chunks on its initial codec ramp. Starting
 * AudioTrack on the first 80 ms chunk causes an underrun before the next one is
 * ready, which sounds like a short pause every few characters.
 */
internal object TtsStreamPolicy {
    const val CHUNK_QUEUE_CAPACITY = 64
    const val STARTUP_PREBUFFER_MS = 1_200
    const val TRACK_BUFFER_MS = 4_000

    fun startupSamples(sampleRate: Int, waitForCompleteChunk: Boolean = false): Int {
        if (waitForCompleteChunk) return Int.MAX_VALUE
        return (sampleRate.coerceAtLeast(1).toLong() * STARTUP_PREBUFFER_MS / 1_000L)
            .toInt()
            .coerceAtLeast(1)
    }

    fun trackBufferBytes(minBufferBytes: Int, sampleRate: Int): Int {
        val fourSeconds = sampleRate.coerceAtLeast(1).toLong() *
            Float.SIZE_BYTES * TRACK_BUFFER_MS / 1_000L
        return maxOf(minBufferBytes.toLong(), fourSeconds)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
    }
}
