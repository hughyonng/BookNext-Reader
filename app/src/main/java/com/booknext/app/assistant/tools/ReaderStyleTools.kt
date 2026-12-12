package com.booknext.app.assistant.tools

import com.booknext.app.ai.access.EgressTier
import com.booknext.app.ai.access.ToolRisk
import com.booknext.app.assistant.tool.AppToolDefinition
import com.booknext.app.assistant.tool.AppToolException
import com.booknext.app.assistant.tool.AppToolResult
import com.booknext.app.assistant.tool.AppUndoToken
import com.booknext.app.assistant.tool.ToolParameterSpec
import com.booknext.app.assistant.tool.ToolValueType
import com.booknext.app.assistant.tool.optionalStringArg
import com.booknext.app.ui.reader.look.LookStore
import com.booknext.app.ui.reader.look.ReadThemes
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ReaderStyleTools @Inject constructor(
    private val looks: LookStore,
) {
    val definitions: List<AppToolDefinition> = listOf(
        AppToolDefinition(
            name = "app.setReaderStyle",
            description = "修改阅读器字号、行距或主题。",
            parameters = listOf(
                ToolParameterSpec(
                    "fontSize",
                    ToolValueType.INTEGER,
                    description = "字号 12～40",
                ),
                ToolParameterSpec(
                    "lineSpacing",
                    ToolValueType.NUMBER,
                    description = "行距 1.0～3.0",
                ),
                ToolParameterSpec(
                    "theme",
                    ToolValueType.ENUM,
                    description = "正文主题",
                    enumValues = listOf(ReadThemes.FOLLOW) + ReadThemes.ALL.map { it.id },
                ),
            ),
            risk = ToolRisk.SAFE_MUTATION,
            egressTier = EgressTier.T0,
            approvalSummary = { args -> summaryOf(args) },
        ) { args, _ ->
            val current = looks.look.value
            val fontSize = (args["fontSize"] as? Number)?.toInt()
            val lineSpacing = (args["lineSpacing"] as? Number)?.toFloat()
            val theme = args.optionalStringArg("theme")
            if (fontSize == null && lineSpacing == null && theme == null) {
                throw AppToolException("INVALID_ARGUMENTS", "至少要指定字号、行距或主题中的一项")
            }
            if (fontSize != null && fontSize !in 12..40) {
                throw AppToolException("INVALID_ARGUMENTS", "字号必须在 12～40 之间")
            }
            if (lineSpacing != null && lineSpacing !in 1f..3f) {
                throw AppToolException("INVALID_ARGUMENTS", "行距必须在 1.0～3.0 之间")
            }
            val changed = current.copy(
                fontSize = fontSize ?: current.fontSize,
                lineSpacing = lineSpacing ?: current.lineSpacing,
                theme = theme ?: current.theme,
                customBg = if (theme != null) null else current.customBg,
                customFg = if (theme != null) null else current.customFg,
            )
            looks.set(changed)
            AppToolResult(
                data = mapOf(
                    "fontSize" to changed.fontSize,
                    "lineSpacing" to changed.lineSpacing,
                    "theme" to changed.theme,
                ),
                message = summaryOf(args).removePrefix("是否").removeSuffix("？").let { "已$it" },
                egressTier = EgressTier.T0,
                changedState = true,
                undo = AppUndoToken(
                    id = "undo-" + UUID.randomUUID().toString().take(12),
                    label = "撤销阅读外观修改",
                ) {
                    looks.set(current)
                    "已恢复原来的阅读外观"
                },
            )
        },
    )

    private fun summaryOf(args: Map<String, Any?>): String {
        val changes = mutableListOf<String>()
        (args["fontSize"] as? Number)?.let { changes += "字号改为 ${it.toInt()}" }
        (args["lineSpacing"] as? Number)?.let { changes += "行距改为 ${it.toFloat()}" }
        args.optionalStringArg("theme")?.let { id ->
            val name = if (id == ReadThemes.FOLLOW) {
                "跟随外观"
            } else {
                ReadThemes.ALL.firstOrNull { it.id == id }?.name ?: id
            }
            changes += "主题改为「$name」"
        }
        return if (changes.isEmpty()) {
            "是否修改阅读外观？"
        } else {
            "是否${changes.joinToString("、")}？"
        }
    }
}
