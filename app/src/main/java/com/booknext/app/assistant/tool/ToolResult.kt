package com.booknext.app.assistant.tool

import com.booknext.app.ai.access.EgressTier
import com.booknext.app.assistant.nav.UiIntent

data class AppUndoToken(
    val id: String,
    val label: String,
    val undo: suspend () -> String,
)

data class AppToolResult(
    val data: Map<String, Any?> = emptyMap(),
    val message: String = "",
    val egressTier: EgressTier,
    val uiIntent: UiIntent? = null,
    val changedState: Boolean = false,
    val undo: AppUndoToken? = null,
)

data class AppToolExecutionError(
    val code: String,
    val message: String,
)

open class AppToolException(
    val code: String,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
