package com.booknext.app.assistant.tools

import com.booknext.app.ai.access.EgressTier
import com.booknext.app.ai.access.ToolRisk
import com.booknext.app.assistant.nav.UiIntent
import com.booknext.app.assistant.tool.AppToolDefinition
import com.booknext.app.assistant.tool.AppToolResult
import com.booknext.app.assistant.tool.ToolParameterSpec
import com.booknext.app.assistant.tool.ToolValueType
import com.booknext.app.assistant.tool.optionalStringArg
import com.booknext.app.assistant.tool.stringArg
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NavigationTools @Inject constructor() {
    val definitions: List<AppToolDefinition> = listOf(
        AppToolDefinition(
            name = "app.openBook",
            description = "按本地 bookId 打开阅读页。",
            parameters = listOf(
                ToolParameterSpec("bookId", ToolValueType.STRING, required = true),
            ),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T1,
        ) { args, _ ->
            val bookId = args.stringArg("bookId")
            AppToolResult(
                message = "准备打开书籍",
                egressTier = EgressTier.T1,
                uiIntent = UiIntent.OpenBook(bookId),
            )
        },
        AppToolDefinition(
            name = "app.openKnowledge",
            description = "打开知识库中心，或打开指定书的知识库详情。",
            parameters = listOf(
                ToolParameterSpec("bookId", ToolValueType.STRING),
            ),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T1,
        ) { args, _ ->
            AppToolResult(
                message = "准备打开知识库",
                egressTier = EgressTier.T1,
                uiIntent = UiIntent.OpenKnowledge(args.optionalStringArg("bookId")),
            )
        },
        AppToolDefinition(
            name = "app.openSettings",
            description = "打开设置页。",
            parameters = listOf(
                ToolParameterSpec("section", ToolValueType.STRING),
            ),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T0,
        ) { args, _ ->
            AppToolResult(
                message = "准备打开设置",
                egressTier = EgressTier.T0,
                uiIntent = UiIntent.OpenSettings(args.optionalStringArg("section")),
            )
        },
    )
}
