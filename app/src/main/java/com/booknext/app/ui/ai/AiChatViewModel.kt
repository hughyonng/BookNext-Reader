package com.booknext.app.ui.ai

import android.util.Log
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
import com.booknext.app.assistant.nav.AppNavigationBus
import com.booknext.app.assistant.nav.UiIntent
import com.booknext.app.assistant.memory.AssistantMemoryStore
import com.booknext.app.assistant.proactive.AssistantInsight
import com.booknext.app.assistant.proactive.AssistantInsightAction
import com.booknext.app.assistant.proactive.AssistantInsightService
import com.booknext.app.assistant.proactive.AssistantQuickPromptPolicy
import com.booknext.app.assistant.proactive.AssistantReminderPreferences
import com.booknext.app.assistant.proactive.AssistantReminderScheduler
import com.booknext.app.assistant.runtime.AppAgentEvent
import com.booknext.app.assistant.runtime.AppAgentRunner
import com.booknext.app.assistant.runtime.AppSessionState
import com.booknext.app.assistant.runtime.PendingToolAction
import com.booknext.app.assistant.runtime.SessionTrustStore
import com.booknext.app.assistant.tool.AppUndoToken
import com.booknext.app.voice.LocalVoiceInputState
import com.booknext.app.voice.OfflineAsrModel
import com.booknext.app.voice.SenseVoiceInputController
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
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

data class PendingApprovalUi(
    val turnIndex: Int,
    val action: PendingToolAction,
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
    private val memory: AssistantMemoryStore,
    private val voiceInput: SenseVoiceInputController,
    private val insightService: AssistantInsightService,
    private val reminderPreferences: AssistantReminderPreferences,
    private val reminderScheduler: AssistantReminderScheduler,
    private val navigation: AppNavigationBus,
) : ViewModel() {
    private val _turns = MutableStateFlow<List<GeneralTurn>>(emptyList())
    val turns: StateFlow<List<GeneralTurn>> = _turns

    private val _saved = MutableStateFlow<List<SavedChat>>(emptyList())
    val saved: StateFlow<List<SavedChat>> = _saved

    private val _pendingApproval = MutableStateFlow<PendingApprovalUi?>(null)
    val pendingApproval: StateFlow<PendingApprovalUi?> = _pendingApproval

    private val _undoTokens = MutableStateFlow<Map<Int, AppUndoToken>>(emptyMap())
    val undoTokens: StateFlow<Map<Int, AppUndoToken>> = _undoTokens
    val localVoiceState: StateFlow<LocalVoiceInputState> = voiceInput.state
    val localVoiceModelReady: StateFlow<Boolean> = voiceInput.modelReady
    val selectedAsrModel: StateFlow<OfflineAsrModel> = voiceInput.selectedModel
    val localVoiceResults = voiceInput.results
    private val _assistantInsights = MutableStateFlow<List<AssistantInsight>>(emptyList())
    val assistantInsights: StateFlow<List<AssistantInsight>> = _assistantInsights
    private val _quickPrompts = MutableStateFlow(AssistantQuickPromptPolicy.fallback)
    val quickPrompts: StateFlow<List<String>> = _quickPrompts
    val remindersEnabled: StateFlow<Boolean> = reminderPreferences.enabled

    val config: StateFlow<AiConfig> = settings.config
    private var surface = AiSurface.HOME_CHAT
    private val _selection = MutableStateFlow(settings.modelSelection(surface))
    val selection: StateFlow<AiModelSelection> = _selection
    private val _source = MutableStateFlow(_selection.value.source)
    val source: StateFlow<AiSource> = _source

    private var chatId = AiChats.newId()
    private var sendJob: Job? = null
    private var insightJob: Job? = null

    init {
        viewModelScope.launch { _saved.value = chats.load(AiChats.GENERAL_STORE_KEY) }
        refreshInsights()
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
        _pendingApproval.value = null
        _undoTokens.value = emptyMap()
        chatId = AiChats.newId()
    }

    fun refreshInsights() {
        insightJob?.cancel()
        insightJob = viewModelScope.launch {
            try {
                val insights = insightService.load()
                _assistantInsights.value = insights
                _quickPrompts.value = AssistantQuickPromptPolicy.build(insights)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("BookNext", "加载助手主动洞察失败", e)
                _assistantInsights.value = emptyList()
                _quickPrompts.value = AssistantQuickPromptPolicy.fallback
            }
        }
    }

    fun openInsight(insight: AssistantInsight) {
        navigation.dispatch(
            when (insight.action) {
                AssistantInsightAction.OPEN_BOOK -> UiIntent.OpenBook(insight.bookId)
                AssistantInsightAction.OPEN_KNOWLEDGE -> UiIntent.OpenKnowledge(insight.bookId)
            },
        )
    }

    fun askInsight(insight: AssistantInsight) {
        insight.followUpQuestion?.takeIf { it.isNotBlank() }?.let(::send)
        _assistantInsights.value = _assistantInsights.value.filterNot { it.id == insight.id }
    }

    fun setRemindersEnabled(enabled: Boolean) {
        reminderPreferences.setEnabled(enabled)
        if (enabled) {
            reminderScheduler.scheduleNext()
        } else {
            reminderScheduler.cancel()
        }
    }

    fun startLocalVoiceInput() = voiceInput.start()
    fun selectLocalVoiceModel(model: OfflineAsrModel) = voiceInput.selectModel(model)
    fun finishLocalVoiceInput() = voiceInput.finish()
    fun cancelLocalVoiceInput() = voiceInput.cancel()
    fun clearLocalVoiceError() = voiceInput.clearError()

    fun loadChat(id: String) {
        val chat = _saved.value.firstOrNull { it.id == id } ?: return
        sendJob?.cancel()
        chatId = chat.id
        _pendingApproval.value = null
        _undoTokens.value = emptyMap()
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

    fun renameChat(id: String, title: String) {
        val list = AiChats.rename(_saved.value, id, title)
        _saved.value = list
        viewModelScope.launch { chats.save(AiChats.GENERAL_STORE_KEY, list) }
    }

    fun toggleChatPinned(id: String) {
        val chat = _saved.value.firstOrNull { it.id == id } ?: return
        val list = AiChats.setPinned(_saved.value, id, !chat.pinned)
        _saved.value = list
        viewModelScope.launch { chats.save(AiChats.GENERAL_STORE_KEY, list) }
    }

    fun stop() {
        sendJob?.cancel()
        _pendingApproval.value = null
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
                preferences = memory.promptValues(),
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
        val messages = history.flatMap { (q, a) ->
            listOf(
                ChatMessage("user", q),
                ChatMessage("assistant", a),
            )
        }
        val failure = consumeAgentEvents(
            index = index,
            events = agentRunner.run(
                question = question,
                generator = generator,
                chatId = chatId,
                history = messages,
            ),
        )
        update(index) { copy(loading = false, error = failure) }
        if (failure == null) saveChat()
    }

    fun confirmPending() {
        val pending = _pendingApproval.value ?: return
        _pendingApproval.value = null
        val generator = engine.chat(_selection.value, feature = "assistant_agent")
        update(pending.turnIndex) { copy(loading = true, error = null) }
        sendJob = viewModelScope.launch {
            val failure = consumeAgentEvents(
                index = pending.turnIndex,
                events = agentRunner.confirm(pending.action, generator),
            )
            update(pending.turnIndex) { copy(loading = false, error = failure) }
            if (failure == null) saveChat()
        }
    }

    fun cancelPending() {
        val pending = _pendingApproval.value ?: return
        _pendingApproval.value = null
        updateTool(
            index = pending.turnIndex,
            callId = pending.action.callId,
            name = pending.action.name,
            status = ChatToolStatus.DENIED,
            message = "用户取消了这次修改",
        )
        update(pending.turnIndex) {
            copy(
                loading = false,
                answer = answer.ifBlank { "已取消，没有执行任何修改。" },
            )
        }
        saveChat()
    }

    fun undo(index: Int) {
        val token = _undoTokens.value[index] ?: return
        _undoTokens.value = _undoTokens.value - index
        sendJob = viewModelScope.launch {
            val result = runCatching { token.undo() }
                .getOrElse { it.message ?: "撤销失败" }
            update(index) {
                copy(answer = answer.trimEnd() + "\n\n$result")
            }
            saveChat()
        }
    }

    private suspend fun consumeAgentEvents(
        index: Int,
        events: kotlinx.coroutines.flow.Flow<AppAgentEvent>,
    ): String? {
        var failure: String? = null
        events.collect { event ->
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
                is AppAgentEvent.ToolCompleted -> {
                    updateTool(
                        index = index,
                        callId = event.callId,
                        name = event.name,
                        status = ChatToolStatus.COMPLETED,
                        message = event.message,
                        candidates = ChatToolTimeline.candidatesFrom(event.data),
                    )
                    if (event.undo != null) {
                        _undoTokens.value = _undoTokens.value + (index to event.undo)
                    }
                }
                is AppAgentEvent.ApprovalRequired -> {
                    updateTool(
                        index = index,
                        callId = event.callId,
                        name = event.name,
                        status = ChatToolStatus.APPROVAL_REQUIRED,
                        message = event.message,
                    )
                    _pendingApproval.value = PendingApprovalUi(index, event.pending)
                }
                is AppAgentEvent.Answer -> update(index) { copy(answer = event.markdown) }
                is AppAgentEvent.Failed -> failure = event.message
            }
        }
        return failure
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
            title = _saved.value.firstOrNull { it.id == chatId }?.title
                ?: AiChats.titleFor(persistable.first().question),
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
            pinned = _saved.value.firstOrNull { it.id == chatId }?.pinned == true,
        )
        val list = AiChats.upsert(_saved.value, chat)
        _saved.value = list
        viewModelScope.launch { chats.save(AiChats.GENERAL_STORE_KEY, list) }
    }

    override fun onCleared() {
        sendJob?.cancel()
        insightJob?.cancel()
    }
}
