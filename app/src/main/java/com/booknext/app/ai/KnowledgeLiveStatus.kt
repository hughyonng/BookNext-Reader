package com.booknext.app.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class KnowledgeLiveStage(
    val callId: Long,
    val bookTitle: String,
    val chapters: List<Int>,
    val stage: String,
    val startedAt: Long,
)

/** 给进度卡片用的轻量实时阶段，不参与数据库和业务判断。 */
object KnowledgeLiveStatus {
    private val _state = MutableStateFlow<KnowledgeLiveStage?>(null)
    val state: StateFlow<KnowledgeLiveStage?> = _state

    fun start(trace: KnowledgeCallTrace) {
        _state.value = KnowledgeLiveStage(
            callId = trace.callId,
            bookTitle = trace.bookTitle,
            chapters = trace.chapters,
            stage = buildString {
                trace.passLabel?.let { append(it).append(" · ") }
                append("已发送第 ")
                append(trace.chapters.joinToString("、"))
                append(" 章请求，等待模型响应")
            },
            startedAt = System.currentTimeMillis(),
        )
    }

    fun firstToken(trace: KnowledgeCallTrace) {
        val current = _state.value ?: return
        if (current.callId != trace.callId) return
        _state.value = current.copy(stage = "已返回首字，正在生成结构化知识")
    }

    fun validating(trace: KnowledgeCallTrace) {
        val current = _state.value ?: return
        if (current.callId != trace.callId) return
        _state.value = current.copy(stage = "模型生成完成，正在校验证据并写入知识库")
    }

    fun clear(trace: KnowledgeCallTrace) {
        if (_state.value?.callId == trace.callId) _state.value = null
    }
}
