package com.booknext.app.assistant.tools

import com.booknext.app.ai.access.EgressTier
import com.booknext.app.ai.access.ToolRisk
import com.booknext.app.assistant.tool.AppToolDefinition
import com.booknext.app.assistant.tool.AppToolException
import com.booknext.app.assistant.tool.AppToolResult
import com.booknext.app.assistant.tool.ToolParameterSpec
import com.booknext.app.assistant.tool.ToolValueType
import com.booknext.app.assistant.tool.stringArg
import com.booknext.app.data.repository.KnowledgeStatusService
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class KnowledgeStatusTools @Inject constructor(
    private val knowledge: KnowledgeStatusService,
) {
    val definitions: List<AppToolDefinition> = listOf(
        AppToolDefinition(
            name = "knowledge.getStatus",
            description = "只读查询指定书知识库的完成度、失败章节和当前模型。",
            parameters = listOf(
                ToolParameterSpec("bookId", ToolValueType.STRING, required = true),
            ),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T1,
        ) { args, _ ->
            val status = knowledge.status(args.stringArg("bookId"))
                ?: throw AppToolException("KNOWLEDGE_NOT_FOUND", "这本书还没有知识库记录")
            AppToolResult(
                data = mapOf("knowledge" to status.toMap()),
                message = if (status.ready) "知识库已就绪" else "知识库尚未完整完成",
                egressTier = EgressTier.T1,
            )
        },
    )
}
