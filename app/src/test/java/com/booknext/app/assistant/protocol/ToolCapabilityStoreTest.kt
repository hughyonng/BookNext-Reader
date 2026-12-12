package com.booknext.app.assistant.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class ToolCapabilityStoreTest {
    @Test
    fun capabilityIsScopedAndExpiresAfterSevenDays() {
        var now = 1_000L
        val storage = MemoryStorage()
        val store = ToolCapabilityStore(storage) { now }

        store.markSupported("provider|base|model|native-tools-v1")
        assertEquals(
            ToolCapabilityState.SUPPORTED,
            store.state("provider|base|model|native-tools-v1"),
        )
        assertEquals(ToolCapabilityState.UNKNOWN, store.state("other"))

        now += 7L * 24 * 60 * 60 * 1000
        assertEquals(
            ToolCapabilityState.UNKNOWN,
            store.state("provider|base|model|native-tools-v1"),
        )
    }

    @Test
    fun unsupportedCanBeCachedAfterExplicitResponse() {
        val store = ToolCapabilityStore(MemoryStorage()) { 5_000L }
        store.markUnsupported("provider|base|model|native-tools-v1")

        assertEquals(
            ToolCapabilityState.UNSUPPORTED,
            store.state("provider|base|model|native-tools-v1"),
        )
    }

    @Test
    fun unknownClearsPreviousCapabilityWithoutCreatingNegativeEntry() {
        val store = ToolCapabilityStore(MemoryStorage()) { 5_000L }
        store.markSupported("target")
        store.markUnknown("target")

        assertEquals(ToolCapabilityState.UNKNOWN, store.state("target"))
    }

    private class MemoryStorage : ToolCapabilityStorage {
        private val values = mutableMapOf<String, String>()

        override fun read(key: String): String? = values[key]

        override fun write(key: String, value: String) {
            values[key] = value
        }

        override fun remove(key: String) {
            values.remove(key)
        }
    }
}
