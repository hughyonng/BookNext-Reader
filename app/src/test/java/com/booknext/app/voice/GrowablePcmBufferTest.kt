package com.booknext.app.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class GrowablePcmBufferTest {
    @Test
    fun appendsWithoutLosingOrderAcrossGrowth() {
        val buffer = GrowablePcmBuffer(initialCapacity = 2)
        buffer.append(floatArrayOf(0.1f, 0.2f))
        buffer.append(floatArrayOf(0.3f, 0.4f, 0.5f))

        assertArrayEquals(
            floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f, 0.5f),
            buffer.toFloatArray(),
            0f,
        )
    }

    @Test
    fun outputIsCopySoLaterAppendsDoNotMutateIt() {
        val buffer = GrowablePcmBuffer(initialCapacity = 2)
        buffer.append(floatArrayOf(0.1f))
        val output = buffer.toFloatArray()
        buffer.append(floatArrayOf(0.2f))

        assertArrayEquals(floatArrayOf(0.1f), output, 0f)
    }
}
