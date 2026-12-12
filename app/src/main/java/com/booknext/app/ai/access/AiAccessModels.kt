package com.booknext.app.ai.access

import com.booknext.app.ai.AiSource
import com.booknext.app.ai.BookAiPolicy

enum class EgressTier(val level: Int) {
    T0(0),
    T1(1),
    T2(2),
    T3(3),
}

enum class ToolRisk {
    READ_ONLY,
    SAFE_MUTATION,
    BATCH_MUTATION,
    SENSITIVE,
    FORBIDDEN,
}

enum class AiAccessDecision {
    ALLOW,
    DENY,
    REQUIRE_CONFIRM,
}

enum class AiAccessCode {
    OK,
    BOOK_AI_OFF,
    CLOUD_BLOCKED_LOCAL_ONLY,
    CLOUD_NOTE_BLOCKED,
    CHAPTER_NOT_VISIBLE,
    WRITE_NOT_EXPLICIT,
    WRITE_REQUIRES_CONFIRM,
    DESTRUCTIVE_FORBIDDEN,
    EGRESS_MISMATCH,
}

data class AiAccessRequest(
    val source: AiSource,
    val bookPolicy: BookAiPolicy,
    val guardEnabled: Boolean,
    val maxVisibleChapterIndex: Int,
    val egressTier: EgressTier,
    val toolRisk: ToolRisk = ToolRisk.READ_ONLY,
    val requestedChapterIndex: Int? = null,
    val sessionContaminated: Boolean = false,
    val explicitMutationRequest: Boolean = false,
    val userApproved: Boolean = false,
    val bookId: String? = null,
)

data class AiAccessResult(
    val decision: AiAccessDecision,
    val code: AiAccessCode,
    val message: String,
) {
    val allowed: Boolean get() = decision == AiAccessDecision.ALLOW
}
