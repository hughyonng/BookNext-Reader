package com.booknext.app.assistant.tools

import com.booknext.app.ai.access.EgressTier
import com.booknext.app.ai.access.ToolRisk
import com.booknext.app.assistant.memory.AssistantMemoryStore
import com.booknext.app.assistant.tool.AppToolDefinition
import com.booknext.app.assistant.tool.AppToolResult
import com.booknext.app.assistant.tool.AppUndoToken
import com.booknext.app.assistant.tool.ToolParameterSpec
import com.booknext.app.assistant.tool.ToolValueType
import com.booknext.app.assistant.tool.stringArg
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MemoryTools @Inject constructor(
    private val memory: AssistantMemoryStore,
) {
    val definitions: List<AppToolDefinition> = listOf(
        AppToolDefinition(
            name = "memory.rememberPreference",
            description = "记住用户明确要求长期保留的偏好。",
            parameters = listOf(
                ToolParameterSpec(
                    "key",
                    ToolValueType.ENUM,
                    required = true,
                    enumValues = AssistantMemoryStore.allowedKeys.toList(),
                ),
                ToolParameterSpec(
                    "value",
                    ToolValueType.STRING,
                    required = true,
                    description = "偏好内容",
                ),
            ),
            risk = ToolRisk.SAFE_MUTATION,
            egressTier = EgressTier.T0,
            approvalSummary = { args ->
                "是否记住这项偏好：${args["key"] ?: ""} = ${args["value"] ?: ""}？"
            },
        ) { args, _ ->
            val key = args.stringArg("key")
            val value = args.stringArg("value")
            val previous = memory.current(key)
            memory.set(key, value)
            AppToolResult(
                data = mapOf("key" to key, "value" to value),
                message = "已记住这项偏好",
                egressTier = EgressTier.T0,
                changedState = true,
                undo = AppUndoToken(
                    id = "undo-" + UUID.randomUUID().toString().take(12),
                    label = "撤销偏好记忆",
                ) {
                    if (previous == null) memory.remove(key) else memory.set(key, previous)
                    if (previous == null) "已删除新记住的偏好" else "已恢复原来的偏好"
                },
            )
        },
    )
}
