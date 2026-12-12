package com.booknext.app.assistant.tool

import com.booknext.app.ai.access.EgressTier
import com.booknext.app.ai.access.ToolRisk
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.TextGenerator
import com.booknext.app.assistant.runtime.AppSurface
import com.booknext.app.assistant.runtime.AppSessionSnapshot

data class ToolExecutionContext(
    val source: AiSource,
    val session: AppSessionSnapshot,
    val generator: TextGenerator,
)

data class AppToolDefinition(
    val name: String,
    val description: String,
    val parameters: List<ToolParameterSpec>,
    val risk: ToolRisk,
    val egressTier: EgressTier,
    val surfaces: Set<AppSurface> = AppSurface.entries.toSet(),
    val timeoutMs: Long = 8_000,
    val execute: suspend (Map<String, Any?>, ToolExecutionContext) -> AppToolResult,
)

internal fun Map<String, Any?>.stringArg(name: String): String =
    this[name] as? String ?: throw AppToolException("INVALID_ARGUMENTS", "缺少参数 $name")

internal fun Map<String, Any?>.optionalStringArg(name: String): String? =
    this[name] as? String
