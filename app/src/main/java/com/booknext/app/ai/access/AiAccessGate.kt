package com.booknext.app.ai.access

import com.booknext.app.ai.AiSource
import com.booknext.app.ai.BookAiPolicy
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AiAccessGate @Inject constructor() {
    fun checkRequest(request: AiAccessRequest): AiAccessResult {
        if (request.toolRisk == ToolRisk.SENSITIVE || request.toolRisk == ToolRisk.FORBIDDEN) {
            return deny(AiAccessCode.DESTRUCTIVE_FORBIDDEN, "这个操作不允许由 AI 助手执行")
        }
        if (request.bookId != null && request.bookPolicy == BookAiPolicy.OFF) {
            return deny(AiAccessCode.BOOK_AI_OFF, "这本书已关闭 AI")
        }
        if (
            request.source == AiSource.CLOUD &&
            request.bookPolicy == BookAiPolicy.LOCAL_ONLY &&
            request.egressTier.level > EgressTier.T0.level
        ) {
            return deny(
                AiAccessCode.CLOUD_BLOCKED_LOCAL_ONLY,
                "这本书已设置为仅本机，不能把书籍信息发送给在线 AI",
            )
        }
        if (request.source == AiSource.CLOUD && request.egressTier == EgressTier.T3) {
            return deny(AiAccessCode.CLOUD_NOTE_BLOCKED, "笔记和批注只能由本机模型处理")
        }
        if (
            request.guardEnabled &&
            request.egressTier.level >= EgressTier.T2.level &&
            request.requestedChapterIndex != null &&
            request.requestedChapterIndex > request.maxVisibleChapterIndex
        ) {
            return deny(AiAccessCode.CHAPTER_NOT_VISIBLE, "这次请求超出了当前已读章节范围")
        }

        val mutation = request.toolRisk == ToolRisk.SAFE_MUTATION ||
            request.toolRisk == ToolRisk.BATCH_MUTATION
        if (mutation) {
            if (!request.explicitMutationRequest) {
                return deny(AiAccessCode.WRITE_NOT_EXPLICIT, "用户本轮没有明确要求修改")
            }
            if (
                request.toolRisk == ToolRisk.BATCH_MUTATION ||
                request.sessionContaminated
            ) {
                return AiAccessResult(
                    AiAccessDecision.REQUIRE_CONFIRM,
                    AiAccessCode.WRITE_REQUIRES_CONFIRM,
                    "这次修改需要用户确认",
                )
            }
        }
        return AiAccessResult(AiAccessDecision.ALLOW, AiAccessCode.OK, "")
    }

    fun checkToolResult(
        request: AiAccessRequest,
        actualEgressTier: EgressTier,
    ): AiAccessResult {
        if (actualEgressTier.level > request.egressTier.level) {
            return deny(
                AiAccessCode.EGRESS_MISMATCH,
                "工具返回了高于声明级别的数据，已阻止发送给模型",
            )
        }
        return checkRequest(request.copy(egressTier = actualEgressTier))
    }

    private fun deny(code: AiAccessCode, message: String) =
        AiAccessResult(AiAccessDecision.DENY, code, message)
}
