package com.booknext.app.ai

enum class KnowledgeCallFailure {
    NONE,
    EMPTY_RESPONSE,
    TRANSPORT,
    TIMEOUT,
    RATE_LIMIT,
    SERVER_ERROR,
    AUTH,
    OUTPUT_TRUNCATED,
    FORMAT,
    CHAPTER_SET_MISMATCH,
    EVIDENCE_MISMATCH,
    EVENT_OVERDENSE,
    EVENT_UNDER_EXTRACTED,
    PARSE_ERROR,
    CANCELLED,
}

enum class KnowledgeFailureAction {
    WRITE,
    RETRY_SAME_BATCH,
    RETRY_FAILED_CHAPTERS,
    SPLIT_BATCH,
    LEGACY_FALLBACK,
    STOP,
}

/** 把模型失败类型映射成调度动作，避免所有错误都走拆半。 */
object KnowledgeRetryPolicy {
    const val MAX_SAME_BATCH_ATTEMPTS = 2
    const val MAX_TRANSIENT_ATTEMPTS = 3
    const val MAX_CHAPTER_ATTEMPTS = 3

    fun fromCategory(category: String): KnowledgeCallFailure = when (category) {
        "success" -> KnowledgeCallFailure.NONE
        "empty_response" -> KnowledgeCallFailure.EMPTY_RESPONSE
        "output_truncated" -> KnowledgeCallFailure.OUTPUT_TRUNCATED
        "no_ch" -> KnowledgeCallFailure.FORMAT
        "chapter_set_mismatch" -> KnowledgeCallFailure.CHAPTER_SET_MISMATCH
        "evidence_mismatch" -> KnowledgeCallFailure.EVIDENCE_MISMATCH
        "event_overdense" -> KnowledgeCallFailure.EVENT_OVERDENSE
        "event_under_extracted" -> KnowledgeCallFailure.EVENT_UNDER_EXTRACTED
        "parse_error" -> KnowledgeCallFailure.PARSE_ERROR
        "success_with_drops" -> KnowledgeCallFailure.NONE
        "cancelled" -> KnowledgeCallFailure.CANCELLED
        "http_or_transport_error" -> KnowledgeCallFailure.TRANSPORT
        "timeout" -> KnowledgeCallFailure.TIMEOUT
        "rate_limit" -> KnowledgeCallFailure.RATE_LIMIT
        "server_error" -> KnowledgeCallFailure.SERVER_ERROR
        "auth_error" -> KnowledgeCallFailure.AUTH
        else -> KnowledgeCallFailure.PARSE_ERROR
    }

    fun classify(error: Throwable): KnowledgeCallFailure {
        val direct = error as? AiException
        val nested = generateSequence(error) { it.cause }.filterIsInstance<AiException>().firstOrNull()
        val code = direct?.httpCode ?: nested?.httpCode
        val message = error.message.orEmpty().lowercase()
        return when {
            error is kotlinx.coroutines.CancellationException -> KnowledgeCallFailure.CANCELLED
            code == 401 || code == 403 -> KnowledgeCallFailure.AUTH
            code == 429 -> KnowledgeCallFailure.RATE_LIMIT
            code != null && code >= 500 -> KnowledgeCallFailure.SERVER_ERROR
            message.contains("超时") || message.contains("timeout") -> KnowledgeCallFailure.TIMEOUT
            message.contains("请求太频繁") || message.contains("限流") || message.contains("429") ->
                KnowledgeCallFailure.RATE_LIMIT
            message.contains("服务商那边出错") || message.contains("500") || message.contains("503") ->
                KnowledgeCallFailure.SERVER_ERROR
            message.contains("额度") || message.contains("余额") || message.contains("api key") ->
                KnowledgeCallFailure.AUTH
            else -> KnowledgeCallFailure.TRANSPORT
        }
    }

    fun category(failure: KnowledgeCallFailure): String = when (failure) {
        KnowledgeCallFailure.NONE -> "success"
        KnowledgeCallFailure.EMPTY_RESPONSE -> "empty_response"
        KnowledgeCallFailure.TRANSPORT -> "http_or_transport_error"
        KnowledgeCallFailure.TIMEOUT -> "timeout"
        KnowledgeCallFailure.RATE_LIMIT -> "rate_limit"
        KnowledgeCallFailure.SERVER_ERROR -> "server_error"
        KnowledgeCallFailure.AUTH -> "auth_error"
        KnowledgeCallFailure.OUTPUT_TRUNCATED -> "output_truncated"
        KnowledgeCallFailure.FORMAT -> "no_ch"
        KnowledgeCallFailure.CHAPTER_SET_MISMATCH -> "chapter_set_mismatch"
        KnowledgeCallFailure.EVIDENCE_MISMATCH -> "evidence_mismatch"
        KnowledgeCallFailure.EVENT_OVERDENSE -> "event_overdense"
        KnowledgeCallFailure.EVENT_UNDER_EXTRACTED -> "event_under_extracted"
        KnowledgeCallFailure.PARSE_ERROR -> "parse_error"
        KnowledgeCallFailure.CANCELLED -> "cancelled"
    }

    fun isSystemic(failure: KnowledgeCallFailure): Boolean = failure in setOf(
        KnowledgeCallFailure.TRANSPORT,
        KnowledgeCallFailure.TIMEOUT,
        KnowledgeCallFailure.RATE_LIMIT,
        KnowledgeCallFailure.SERVER_ERROR,
        KnowledgeCallFailure.AUTH,
        KnowledgeCallFailure.EMPTY_RESPONSE,
    )

    fun action(failure: KnowledgeCallFailure, attempt: Int, hasFailedChapters: Boolean): KnowledgeFailureAction =
        when (failure) {
            KnowledgeCallFailure.NONE -> KnowledgeFailureAction.WRITE
            KnowledgeCallFailure.CANCELLED -> KnowledgeFailureAction.STOP
            KnowledgeCallFailure.AUTH -> KnowledgeFailureAction.STOP
            KnowledgeCallFailure.TRANSPORT,
            KnowledgeCallFailure.TIMEOUT,
            KnowledgeCallFailure.RATE_LIMIT,
            KnowledgeCallFailure.SERVER_ERROR ->
                if (attempt < MAX_TRANSIENT_ATTEMPTS) KnowledgeFailureAction.RETRY_SAME_BATCH
                else KnowledgeFailureAction.STOP
            KnowledgeCallFailure.EMPTY_RESPONSE,
            KnowledgeCallFailure.FORMAT ->
                if (attempt < MAX_SAME_BATCH_ATTEMPTS) KnowledgeFailureAction.RETRY_SAME_BATCH
                else KnowledgeFailureAction.SPLIT_BATCH
            KnowledgeCallFailure.CHAPTER_SET_MISMATCH,
            KnowledgeCallFailure.EVIDENCE_MISMATCH ->
                if (hasFailedChapters) KnowledgeFailureAction.RETRY_FAILED_CHAPTERS
                else KnowledgeFailureAction.LEGACY_FALLBACK
            KnowledgeCallFailure.EVENT_OVERDENSE ->
                if (attempt < MAX_SAME_BATCH_ATTEMPTS) KnowledgeFailureAction.RETRY_SAME_BATCH
                else KnowledgeFailureAction.SPLIT_BATCH
            KnowledgeCallFailure.EVENT_UNDER_EXTRACTED ->
                if (attempt < MAX_SAME_BATCH_ATTEMPTS) KnowledgeFailureAction.RETRY_SAME_BATCH
                else KnowledgeFailureAction.SPLIT_BATCH
            KnowledgeCallFailure.OUTPUT_TRUNCATED -> KnowledgeFailureAction.SPLIT_BATCH
            KnowledgeCallFailure.PARSE_ERROR ->
                if (attempt < MAX_SAME_BATCH_ATTEMPTS) KnowledgeFailureAction.RETRY_SAME_BATCH
                else KnowledgeFailureAction.LEGACY_FALLBACK
        }

    /** 整批没有一章通过时，RETRY_FAILED_CHAPTERS 需要转换为整批动作。 */
    fun allFailedAction(attempt: Int, batchSize: Int): KnowledgeFailureAction = when {
        attempt < MAX_SAME_BATCH_ATTEMPTS -> KnowledgeFailureAction.RETRY_SAME_BATCH
        batchSize > 1 -> KnowledgeFailureAction.SPLIT_BATCH
        else -> KnowledgeFailureAction.LEGACY_FALLBACK
    }

    fun retryDelayMs(attempt: Int): Long = when (attempt) {
        1 -> 600L
        2 -> 1_500L
        3 -> 3_000L
        else -> 6_000L
    }

    fun retryDelayMs(attempt: Int, failure: KnowledgeCallFailure): Long = when (failure) {
        KnowledgeCallFailure.RATE_LIMIT,
        KnowledgeCallFailure.SERVER_ERROR -> when (attempt) {
            1 -> 2_000L
            2 -> 5_000L
            else -> 12_000L
        }
        else -> retryDelayMs(attempt)
    }
}
