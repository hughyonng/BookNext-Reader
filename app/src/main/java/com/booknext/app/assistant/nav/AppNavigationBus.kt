package com.booknext.app.assistant.nav

import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class NavigationCommand(
    val commandId: Long,
    val intent: UiIntent,
)

@Singleton
class AppNavigationBus @Inject constructor() {
    private val nextId = AtomicLong()
    private val _command = MutableStateFlow<NavigationCommand?>(null)
    val command: StateFlow<NavigationCommand?> = _command

    fun dispatch(intent: UiIntent): NavigationCommand {
        val command = NavigationCommand(nextId.incrementAndGet(), intent)
        _command.value = command
        return command
    }

    fun consume(commandId: Long) {
        if (_command.value?.commandId == commandId) _command.value = null
    }
}
