package com.booknext.app.ui.ai

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.ai.AiChatStore
import com.booknext.app.ai.AiChats
import com.booknext.app.ai.AiChunk
import com.booknext.app.ai.AiConfig
import com.booknext.app.ai.AiEngine
import com.booknext.app.ai.AiModelOption
import com.booknext.app.ai.AiModelSelection
import com.booknext.app.ai.AiSettings
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.AiSurface
import com.booknext.app.ai.ChatAttachment
import com.booknext.app.ai.ChatKind
import com.booknext.app.ai.ChatMessage
import com.booknext.app.ai.ChatToolCandidate
import com.booknext.app.ai.ChatToolEvent
import com.booknext.app.ai.ChatToolStatus
import com.booknext.app.ai.ChatToolTimeline
import com.booknext.app.ai.ChatTurn
import com.booknext.app.ai.GeneralChatPrompts
import com.booknext.app.ai.SavedChat
import com.booknext.app.assistant.runtime.AppAgentEvent
import com.booknext.app.assistant.runtime.AppAgentRunner
import com.booknext.app.assistant.runtime.AppSessionState
import com.booknext.app.assistant.runtime.SessionTrustStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class GeneralTurn(
    val question: String,
    val answer: String = "",
    val loading: Boolean = true,
    val error: String? = null,
    val engine: String = "",
    val toolTimeline: List<ChatToolEvent> = emptyList(),
)

/** 全屏 AI 助手和阅读页通用聊天共用的状态与持久化。 */
@HiltViewModel
class AiChatViewModel @Inject constructor(
    private val engine: AiEngine,
    private val settings: AiSettings,
    private val chats: AiChatStore,
    private val agentRunner: AppAgentRunner,
    private val trust: SessionTrustStore,
    private val sessionState: AppSessionState,
) : ViewModel() {
    private val _turns = MutableStateFlow<List<GeneralTurn>>(emptyList())
    val turns: StateFlow<List<GeneralTurn>> = _turns

    private val _saved = MutableStateFlow<List<SavedChat>>(emptyList())
    val saved: StateFlow<List<SavedChat>> = _saved

    val config: StateFlow<AiConfig> = settings.config
    private var surface = AiSurface.HOME_CHAT
    private val _selection = MutableStateFlow(settings.modelSelection(surface))
    val selection: StateFlow<AiModelSelection> = _selection
    private val _source = MutableStateFlow(_selection.value.source)
    val source: StateFlow<AiSource> = _source

    private var chatId = AiChats.newId()
    private var sendJob: Job? = null

    init {
        viewModelScope.launch { _saved.value = chats.load(AiChats.GENERAL_STORE_KEY) }
    }

    fun bindSurface(value: AiSurface) {
        if (surface == value) return
        surface = value
        _selection.value = settings.modelSelection(value)
        _source.value = _selection.value.source
    }

    fun setSource(value: AiSource) {
        if (_source.value == value) return
        setSelection(_selection.value.copy(source = value))
    }

    fun setSelection(value: AiModelSelection) {
        if (_selection.value == value) return
        settings.setModelSelection(surface, value)
        _selection.value = value
        _source.value = value.source
    }

    fun onlineOptions(): List<AiModelOption> = settings.onlineModelOptions()
    fun localOptions(): List<AiModelOption> = settings.localModelOptions()

    fun newChat() {
        sendJob?.cancel()
        trust.reset(chatId)
        _turns.value = emptyList()
        chatId = AiChats.newId()
    }

    fun loadChat(id: String) {
        val chat = _saved.value.firstOrNull { it.id == id } ?: return
        sendJob?.cancel()
        chatId = chat.id
        _turns.value = chat.turns.map {
            GeneralTurn(
                question = it.question,
                answer = it.answer,
                loading = false,
                engine = it.engine,
                toolTimeline = it.toolTimeline,
            )
        }
        trust.markEgress(chat.id, chat.maxEgressTier)
    }

    fun deleteChat(id: String) {
        val list = AiChats.remove(_saved.value, id)
        _saved.value = list
        trust.reset(id)
        if (chatId == id) newChat()
        viewModelScope.launch { chats.save(AiChats.GENERAL_STORE_KEY, list) }
    }

    fun stop() {
        sendJob?.cancel()
        val last = _turns.value.lastOrNull() ?: return
        if (!last.loading) return
        _turns.value = _turns.value.dropLast(1) + last.copy(
            loading = false,
            toolTimeline = last.toolTimeline.map { event ->
                if (event.status == ChatToolStatus.REQUESTED) {
                    event.copy(status = ChatToolStatus.CANCELLED)
                } else {
                    event
                }
            },
        )
    }

    fun send(question: String, attachments: List<ChatAttachment> = emptyList()) {
        val typed = question.trim()
        if ((typed.isEmpty() && attachments.isEmpty()) || _turns.value.lastOrNull()?.loading == true) return
        val visibleQuestion = typed.ifBlank { "请分析这些附件" }
        val attachmentText = attachments
            .filter { it.text.isNotBlank() }
            .joinToString("\n\n") { "[附件：${it.name}]\n${it.text}" }
        val modelQuestion = if (attachmentText.isBlank()) {
            visibleQuestion +
                if (attachments.isNotEmpty()) "\n\n[用户附加了：${attachments.joinToString("、") { it.name }}]" else ""
        } else {
            "$visibleQuestion\n\n$attachmentText"
        }
        val selection = _selection.value
        val useAgent = attachments.isEmpty()
        val generator = engine.chat(
            selection,
            feature = if (useAgent) "assistant_agent" else "general_chat",
        )
        sessionState.publish(
            sessionState.state.value.copy(
                aiSource = selection.source.name,
                aiProviderId = selection.providerId.takeIf { it.isNotBlank() },
                aiModel = selection.model.ifBlank {
                    selection.localModelId.takeIf { it.isNotBlank() }.orEmpty()
                }.takeIf { it.isNotBlank() },
                aiEngineLabel = generator.label,
            ),
        )
        val history = _turns.value
            .filter { !it.loading && it.error == null && it.answer.isNotBlank() }
            .map { it.question to it.answer }
        val index = _turns.value.size
        val shownQuestion = visibleQuestion +
            if (attachments.isNotEmpty()) "\n附件：${attachments.joinToString("、") { it.name }}" else ""
        _turns.value = _turns.value + GeneralTurn(shownQuestion, engine = generator.label)
        sendJob = viewModelScope.launch {
            if (useAgent) {
                runAgentTurn(index, generator, visibleQuestion, history)
            } else {
                runDirectTurn(index, generator, modelQuestion, attachments, history)
            }
        }
    }

    private suspend fun runAgentTurn(
        index: Int,
        generator: com.booknext.app.ai.TextGenerator,
        question: String,
        history: List<Pair<String, String>>,
    ) {
        var failure: String? = null
        val messages = history.flatMap { (q, a) ->
            listOf(
                ChatMessage("user", q),
                ChatMessage("assistant", a),
            )
        }
        agentRunner.run(
            question = question,
            generator = generator,
            chatId = chatId,
            history = messages,
        ).collect { event ->
            when (event) {
                is AppAgentEvent.Started -> Unit
                is AppAgentEvent.ToolRequested -> updateTool(
                    index = index,
                    callId = event.callId,
                    name = event.name,
                    status = ChatToolStatus.REQUESTED,
                    target = ChatToolTimeline.targetFor(event.arguments),
                )
                is AppAgentEvent.ToolDenied -> updateTool(
                    index = index,
                    callId = event.callId,
                    name = event.name,
                    status = ChatToolStatus.DENIED,
                    message = event.message,
                )
                is AppAgentEvent.ToolCompleted -> updateTool(
                    index = index,
                    callId = event.callId,
                    name = event.name,
                    status = ChatToolStatus.COMPLETED,
                    message = event.message,
                    candidates = ChatToolTimeline.candidatesFrom(event.data),
                )
                is AppAgentEvent.ApprovalRequired -> updateTool(
                    index = index,
                    callId = event.callId,
                    name = event.name,
                    status = ChatToolStatus.APPROVAL_REQUIRED,
                    message = event.message,
                )
                is AppAgentEvent.Answer -> update(index) { copy(answer = event.markdown) }
                is AppAgentEvent.Failed -> failure = event.message
            }
        }
        update(index) { copy(loading = false, error = failure) }
        if (failure == null) saveChat()
    }

    private suspend fun runDirectTurn(
        index: Int,
        generator: com.booknext.app.ai.TextGenerator,
        modelQuestion: String,
        attachments: List<ChatAttachment>,
        history: List<Pair<String, String>>,
    ) {
        val sb = StringBuilder()
        var failure: AiChunk.Failed? = null
        val messages = GeneralChatPrompts.messages(history, modelQuestion).let { list ->
            if (attachments.isEmpty()) list
            else list.dropLast(1) + list.last().copy(attachments = attachments)
        }
        generator.stream(messages).collect { chunk ->
            when (chunk) {
                is AiChunk.Text -> {
                    sb.append(chunk.text)
                    update(index) { copy(answer = sb.toString()) }
                }
                is AiChunk.Failed -> failure = chunk
                is AiChunk.Stalled -> {}
                AiChunk.Done -> {}
            }
        }
        val failed = failure
        update(index) { copy(loading = false, error = failed?.message) }
        if (failed == null || failed.partial) saveChat()
    }

    private fun updateTool(
        index: Int,
        callId: String,
        name: String,
        status: ChatToolStatus,
        message: String = "",
        target: String = "",
        candidates: List<ChatToolCandidate>? = null,
    ) {
        update(index) {
            val previous = toolTimeline.firstOrNull { it.callId == callId }
            val event = ChatToolEvent(
                callId = callId,
                name = previous?.name ?: name,
                status = status,
                message = message.ifBlank { previous?.message.orEmpty() },
                target = target.ifBlank { previous?.target.orEmpty() },
                before = previous?.before.orEmpty(),
                after = previous?.after.orEmpty(),
                candidates = candidates ?: previous?.candidates.orEmpty(),
            )
            copy(toolTimeline = ChatToolTimeline.upsert(toolTimeline, event))
        }
    }

    private fun update(index: Int, change: GeneralTurn.() -> GeneralTurn) {
        _turns.value = _turns.value.mapIndexed { i, turn -> if (i == index) turn.change() else turn }
    }

    private fun saveChat() {
        val persistable = _turns.value.filter {
            !it.loading && it.error == null && (it.answer.isNotBlank() || it.toolTimeline.isNotEmpty())
        }
        if (persistable.isEmpty()) return
        val chat = SavedChat(
            id = chatId,
            title = AiChats.titleFor(persistable.first().question),
            turns = persistable.map {
                ChatTurn(
                    question = it.question,
                    answer = it.answer,
                    engine = it.engine,
                    toolTimeline = it.toolTimeline,
                )
            },
            updatedAt = System.currentTimeMillis(),
            kind = ChatKind.GENERAL,
            maxEgressTier = trust.get(chatId).maxEgressTierUsed,
        )
        val list = AiChats.upsert(_saved.value, chat)
        _saved.value = list
        viewModelScope.launch { chats.save(AiChats.GENERAL_STORE_KEY, list) }
    }

    override fun onCleared() {
        sendJob?.cancel()
    }
}
