package com.booknext.app.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsStreamPolicyTest {
    @Test fun startupPrebufferCoversInitialQwenChunks() {
        assertEquals(28_800, TtsStreamPolicy.startupSamples(24_000))
        assertEquals(Int.MAX_VALUE, TtsStreamPolicy.startupSamples(24_000, waitForCompleteChunk = true))
    }

    @Test fun trackBufferUsesFourSecondLowerBound() {
        val bytes = TtsStreamPolicy.trackBufferBytes(4_096, 24_000)
        assertEquals(24_000 * Float.SIZE_BYTES * 4, bytes)
        assertEquals(500_000, TtsStreamPolicy.trackBufferBytes(500_000, 24_000))
    }

    @Test fun invalidSamplesDoNotDivideByZero() {
        assertEquals(1, TtsStreamPolicy.startupSamples(1))
        assertTrue(TtsStreamPolicy.trackBufferBytes(0, 1) > 0)
    }

}
