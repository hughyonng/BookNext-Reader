package com.booknext.app.assistant.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppNavigationBusTest {
    @Test
    fun commandIsConsumedExactlyOnce() {
        val bus = AppNavigationBus()
        val command = bus.dispatch(UiIntent.OpenBook("book"))

        assertEquals(command, bus.command.value)
        bus.consume(command.commandId)
        assertNull(bus.command.value)
        bus.consume(command.commandId)
        assertNull(bus.command.value)
    }
}
