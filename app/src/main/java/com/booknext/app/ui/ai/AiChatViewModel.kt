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
import com.booknext.app.ai.ChatTurn
import com.booknext.app.ai.GeneralChatPrompts
import com.booknext.app.ai.SavedChat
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
)

/** 全屏 AI 助手和阅读页通用聊天共用的状态与持久化。 */
@HiltViewModel
class AiChatViewModel @Inject constructor(
    private val engine: AiEngine,
    private val settings: AiSettings,
    private val chats: AiChatStore,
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
        _turns.value = emptyList()
        chatId = AiChats.newId()
    }

    fun loadChat(id: String) {
        val chat = _saved.value.firstOrNull { it.id == id } ?: return
        sendJob?.cancel()
        chatId = chat.id
        _turns.value = chat.turns.map {
            GeneralTurn(it.question, it.answer, loading = false, engine = it.engine)
        }
    }

    fun deleteChat(id: String) {
        val list = AiChats.remove(_saved.value, id)
        _saved.value = list
        if (chatId == id) newChat()
        viewModelScope.launch { chats.save(AiChats.GENERAL_STORE_KEY, list) }
    }

    fun stop() {
        sendJob?.cancel()
        val last = _turns.value.lastOrNull() ?: return
        if (!last.loading) return
        _turns.value = _turns.value.dropLast(1) + last.copy(loading = false)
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
        val generator = engine.chat(selection, feature = "general_chat")
        val history = _turns.value
            .filter { !it.loading && it.error == null && it.answer.isNotBlank() }
            .map { it.question to it.answer }
        val index = _turns.value.size
        val shownQuestion = visibleQuestion +
            if (attachments.isNotEmpty()) "\n附件：${attachments.joinToString("、") { it.name }}" else ""
        _turns.value = _turns.value + GeneralTurn(shownQuestion, engine = generator.label)
        sendJob = viewModelScope.launch {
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
    }

    private fun update(index: Int, change: GeneralTurn.() -> GeneralTurn) {
        _turns.value = _turns.value.mapIndexed { i, turn -> if (i == index) turn.change() else turn }
    }

    private fun saveChat() {
        val done = _turns.value.filter { !it.loading && it.error == null && it.answer.isNotBlank() }
        if (done.isEmpty()) return
        val chat = SavedChat(
            id = chatId,
            title = AiChats.titleFor(done.first().question),
            turns = done.map { ChatTurn(it.question, it.answer, engine = it.engine) },
            updatedAt = System.currentTimeMillis(),
            kind = ChatKind.GENERAL,
        )
        val list = AiChats.upsert(_saved.value, chat)
        _saved.value = list
        viewModelScope.launch { chats.save(AiChats.GENERAL_STORE_KEY, list) }
    }

    override fun onCleared() {
        sendJob?.cancel()
    }
}
