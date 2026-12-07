package com.booknext.app.ui.reader

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.ai.AiCache
import com.booknext.app.ai.AiCacheKeys
import com.booknext.app.ai.AiChatStore
import com.booknext.app.ai.AiChats
import com.booknext.app.ai.AiChunk
import com.booknext.app.ai.AiConfig
import com.booknext.app.ai.AiCorpus
import com.booknext.app.ai.AiEngine
import com.booknext.app.ai.AiInstruction
import com.booknext.app.ai.AiInstructionStore
import com.booknext.app.ai.AiSettings
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.BookAiPolicy
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.CharacterCard
import com.booknext.app.ai.ChatKind
import com.booknext.app.ai.ChatTurn
import com.booknext.app.ai.CiteRef
import com.booknext.app.ai.Passage
import com.booknext.app.ai.PromptVersions
import com.booknext.app.ai.ReadPrompts
import com.booknext.app.ai.SavedChat
import com.booknext.app.ai.SpoilerGuard
import com.booknext.app.data.repository.ChapterKnowledgeRepository
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeDependencyDao
import com.booknext.app.data.local.db.KnowledgeBuildStateEntity
import com.booknext.app.data.local.db.KnowledgeRunEventEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class AiBookSessionViewModel @Inject constructor(
    private val engine: AiEngine,
    private val settings: AiSettings,
    private val cache: AiCache,
    private val chats: AiChatStore,
    private val instructionStore: AiInstructionStore,
    @ApplicationContext private val context: Context,
    private val chapterKnowledge: ChapterKnowledgeRepository,
    private val knowledgeStateDao: KnowledgeBuildStateDao,
    private val knowledgeDependencyDao: KnowledgeDependencyDao,
    private val knowledge: AiBookKnowledgeCoordinator,
    private val knowledgeReview: KnowledgeReviewCoordinator,
    private val materials: AiBookMaterialProvider,
    private val sideActions: AiBookSideActions,
) : ViewModel() {
    private val prefs = context.getSharedPreferences(AiSettings.PREFS, Context.MODE_PRIVATE)
    val corpus = AiCorpus.state
    val config: StateFlow<AiConfig> = settings.config

    private val _mode = MutableStateFlow(AiBookMode.BOOK)
    val mode: StateFlow<AiBookMode> = _mode
    private val _source = MutableStateFlow(AiSource.of(settings.bookSource))
    val source: StateFlow<AiSource> = _source
    private val _bookPolicy = MutableStateFlow(BookAiPolicy.FOLLOW_GLOBAL)
    val bookPolicy: StateFlow<BookAiPolicy> = _bookPolicy
    private val _guard = MutableStateFlow(prefs.getBoolean("spoiler_guard", true))
    val guard: StateFlow<Boolean> = _guard
    private val _turns = MutableStateFlow<List<BookTurn>>(emptyList())
    val turns: StateFlow<List<BookTurn>> = _turns
    private val _saved = MutableStateFlow<List<SavedChat>>(emptyList())
    val saved: StateFlow<List<SavedChat>> = _saved
    private val _people = MutableStateFlow<List<CharacterCard.View>>(emptyList())
    val people: StateFlow<List<CharacterCard.View>> = _people
    val characterSummaries: StateFlow<Map<String, PeopleUi>> = sideActions.summaries
    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast
    val knowledgeOffer: StateFlow<Int?> = knowledge.offer
    val knowledgeProgress: StateFlow<Map<String, com.booknext.app.ai.KnowledgeBuildProgress>> = knowledge.progress
    private val _knowledgeState = MutableStateFlow<KnowledgeBuildStateEntity?>(null)
    val knowledgeState: StateFlow<KnowledgeBuildStateEntity?> = _knowledgeState
    private val _knowledgeEvents = MutableStateFlow<List<KnowledgeRunEventEntity>>(emptyList())
    val knowledgeEvents: StateFlow<List<KnowledgeRunEventEntity>> = _knowledgeEvents
    private val _legacyKnowledgeCount = MutableStateFlow(0)
    val legacyKnowledgeCount: StateFlow<Int> = _legacyKnowledgeCount
    private val _staleKnowledgeBlocks = MutableStateFlow(0)
    val staleKnowledgeBlocks: StateFlow<Int> = _staleKnowledgeBlocks
    private val _v2CoveredChapters = MutableStateFlow(-1)
    val v2CoveredChapters: StateFlow<Int> = _v2CoveredChapters
    val knowledgeReviewState: StateFlow<KnowledgeReviewUiState> = knowledgeReview.state
    val instructions: StateFlow<List<AiInstruction>> = instructionStore.list

    private var bookId = ""
    private var title = ""
    private var author = ""
    private var chatId = AiChats.newId()
    private var requestJob: Job? = null
    private var knowledgeStateJob: Job? = null
    private val knowledgeAuxJobs = mutableListOf<Job>()

    init {
        viewModelScope.launch {
            corpus.collect { snap ->
                if (snap != null && snap.bookKey == bookId && snap.chapters.isNotEmpty()) {
                    knowledge.onChapters(snap.chapters, _source.value, snap.pos.chapter)
                }
            }
        }
        viewModelScope.launch {
            corpus.filterNotNull().filter { it.bookKey == bookId }.map { it.pos.chapter }
                .distinctUntilChanged().collect {
                    corpus.value?.takeIf { s -> s.bookKey == bookId && s.chapters.isNotEmpty() }
                        ?.let { knowledge.resumeAfterRequest(it.chapters, _source.value, it.pos.chapter) }
                }
        }
    }

    fun open(bookId: String, title: String, author: String) {
        if (this.bookId != bookId) {
            requestJob?.cancel()
            _turns.value = emptyList()
            _people.value = emptyList()
            _mode.value = AiBookMode.BOOK
            chatId = AiChats.newId()
            knowledge.reset()
            knowledgeStateJob?.cancel()
            knowledgeAuxJobs.forEach { it.cancel() }
            knowledgeAuxJobs.clear()
            _knowledgeState.value = null
            _knowledgeEvents.value = emptyList()
            _legacyKnowledgeCount.value = 0
            _staleKnowledgeBlocks.value = 0
            _v2CoveredChapters.value = -1
        }
        this.bookId = bookId
        this.title = title
        this.author = author
        knowledge.open(bookId, title, author)
        _source.value = AiSource.of(settings.bookSource)
        _bookPolicy.value = settings.bookPolicy(bookKey())
        viewModelScope.launch {
            _saved.value = chats.load(bookKey()).filter { it.kind == ChatKind.BOOK }
        }
        knowledgeStateJob = viewModelScope.launch {
            knowledgeStateDao.observeState(bookId).collect {
                _knowledgeState.value = it
                _v2CoveredChapters.value = knowledge.coveredV2ChapterCount(bookId)
            }
        }
        knowledgeAuxJobs += viewModelScope.launch {
            knowledgeStateDao.observeRecentEvents(bookId).collect { _knowledgeEvents.value = it }
        }
        knowledgeAuxJobs += viewModelScope.launch {
            knowledgeDependencyDao.observeStaleBlockCount(bookId).collect { _staleKnowledgeBlocks.value = it }
        }
        knowledgeAuxJobs += viewModelScope.launch { _legacyKnowledgeCount.value = chapterKnowledge.summaryCount(bookId) }
        corpus.value?.takeIf { it.bookKey == bookId && it.chapters.isNotEmpty() }?.let {
            knowledge.onChapters(it.chapters, _source.value, it.pos.chapter)
        }
    }

    fun currentBookKey(): String = bookKey()
    fun setMode(value: AiBookMode) { _mode.value = value }
    fun setGuard(value: Boolean) {
        _guard.value = value
        prefs.edit().putBoolean("spoiler_guard", value).apply()
    }
    fun setBookPolicy(value: BookAiPolicy) {
        settings.setBookPolicy(bookKey(), value)
        _bookPolicy.value = value
    }
    fun setSource(value: AiSource) {
        if (_source.value == value) return
        settings.bookSource = value.key
        _source.value = value
        corpus.value?.takeIf { it.bookKey == bookId && it.chapters.isNotEmpty() }
            ?.let { knowledge.onSourceChanged(it.chapters, value, it.pos.chapter) }
    }

    fun newChat() {
        requestJob?.cancel()
        _turns.value = emptyList()
        _people.value = emptyList()
        chatId = AiChats.newId()
    }

    fun loadChat(id: String) {
        val chat = _saved.value.firstOrNull { it.id == id } ?: return
        requestJob?.cancel()
        chatId = chat.id
        _people.value = emptyList()
        _turns.value = chat.turns.map {
            BookTurn(
                it.question,
                it.answer,
                loading = false,
                cites = it.cites,
                engine = it.engine,
                knowledgeCites = it.knowledgeCites,
            )
        }
    }

    fun deleteChat(id: String) {
        val list = AiChats.remove(_saved.value, id)
        _saved.value = list
        if (chatId == id) newChat()
        viewModelScope.launch { chats.save(bookKey(), list) }
    }

    fun ask(question: String) = requestBookChat(question.trim(), tool = null, force = false)

    fun askInstruction(instruction: AiInstruction) = requestBookChat(
        question = instruction.name,
        tool = null,
        force = false,
        modelQuestion = instruction.prompt,
        searchHint = _turns.value.lastOrNull { !it.loading && it.answer.isNotBlank() }?.question.orEmpty(),
    )

    fun runTool(tool: ReadPrompts.Tool, force: Boolean = false) {
        requestBookChat(tool.label, tool, force)
    }

    private fun requestBookChat(
        question: String,
        tool: ReadPrompts.Tool?,
        force: Boolean,
        modelQuestion: String = question,
        searchHint: String = question,
    ) {
        if (question.isBlank() || _turns.value.lastOrNull()?.loading == true) return
        val snap = corpus.value ?: run {
            _toast.value = "全文还在准备，请稍等几秒再问"
            return
        }
        val src = _source.value
        val bid = bookKey()
        val generator = engine.chat(src, feature = if (tool == null) "ask_book" else "tool_" + tool.key, bookKey = bid)
        val history = _turns.value.filter { !it.loading && it.error == null && it.answer.isNotBlank() }
            .map { it.question to it.answer }
        val index = _turns.value.size
        _turns.value = _turns.value + BookTurn(question, engine = "${src.label}（${generator.label}）")

        requestJob = viewModelScope.launch {
            knowledge.pauseForUserRequest()
            if (tool != null) {
                val prepared = withContext(Dispatchers.Default) {
                    materials.tool(tool, snap, title, author, _guard.value, bid)
                }
                if (prepared == null) {
                    update(index) { copy(loading = false, error = "这一节还没有可用的文字，或还没读到内容") }
                    return@launch
                }
                _people.value = prepared.people
                val key = AiCacheKeys.of(
                    "tool_" + tool.key,
                    bid + "|" + snap.pos.chapter + "|" + prepared.cacheKeyPart + "|" + _guard.value,
                    "",
                    generator.cacheTag,
                    PromptVersions.TOOL,
                )
                val cached = if (force) null else cache.get(key)
                if (cached != null) {
                    update(index) {
                        copy(
                            answer = cached,
                            loading = false,
                            scope = prepared.scope,
                            fromCache = true,
                            knowledgeCites = prepared.knowledgeCites,
                        )
                    }
                    scanUnread(index, cached, bid, snap.pos.chapter)
                    saveChat()
                    knowledge.resumeAfterRequest(snap.chapters, _source.value, snap.pos.chapter)
                    return@launch
                }
                stream(index, generator, prepared.messages, prepared.scope)
                val answer = _turns.value.getOrNull(index)?.answer.orEmpty()
                update(index) { copy(knowledgeCites = prepared.knowledgeCites) }
                if (answer.isNotBlank() && _turns.value.getOrNull(index)?.error == null) {
                    cache.put(key, "tool", answer)
                    scanUnread(index, answer, bid, snap.pos.chapter)
                }
            } else {
                val material = withContext(Dispatchers.Default) {
                    materials.ask(modelQuestion, snap, title, author, _guard.value, history, bid, searchHint)
                }
                stream(index, generator, material.messages, "")
                val turn = _turns.value.getOrNull(index) ?: return@launch
                val cited = ReadPrompts.citations(turn.answer, material.excerpts.size)
                val refs = if (cited.isNotEmpty()) cited.map { citeOf(it, material.excerpts[it - 1]) }
                else material.excerpts.take(3).mapIndexed { i, p -> citeOf(i + 1, p) }
                val unread = if (_guard.value && bid.isNotBlank() && turn.answer.isNotBlank()) {
                    withContext(Dispatchers.Default) {
                        SpoilerGuard.unreadMentions(turn.answer, chapterKnowledge.knownEntities(bid), snap.pos.chapter)
                    }
                } else emptyList()
                update(index) {
                    copy(
                        cites = refs,
                        citesAreRefs = cited.isEmpty(),
                        knowledgeCites = material.knowledgeCites,
                        unreadMentions = unread,
                        uncited = _guard.value && material.excerpts.isNotEmpty() && cited.isEmpty(),
                    )
                }
            }
            if (_turns.value.getOrNull(index)?.error == null) saveChat()
            knowledge.resumeAfterRequest(snap.chapters, _source.value, snap.pos.chapter)
        }
    }

    private suspend fun stream(
        index: Int,
        generator: com.booknext.app.ai.TextGenerator,
        messages: List<com.booknext.app.ai.ChatMessage>,
        scope: String,
    ) {
        val sb = StringBuilder()
        var failure: AiChunk.Failed? = null
        generator.stream(messages).collect { chunk ->
            when (chunk) {
                is AiChunk.Text -> {
                    sb.append(chunk.text)
                    update(index) { copy(answer = sb.toString(), scope = scope) }
                }
                is AiChunk.Failed -> failure = chunk
                is AiChunk.Stalled -> {}
                AiChunk.Done -> {}
            }
        }
        update(index) { copy(loading = false, error = failure?.message) }
    }

    /** B8：所有书籍工具（包括新增的时间线和伏笔疑点）都必须经过未读实体扫描。 */
    private suspend fun scanUnread(index: Int, answer: String, bookKey: String, currentChapter: Int) {
        if (!_guard.value || bookKey.isBlank() || answer.isBlank()) return
        val unread = withContext(Dispatchers.Default) {
            SpoilerGuard.unreadMentions(answer, chapterKnowledge.knownEntities(bookKey), currentChapter)
        }
        update(index) { copy(unreadMentions = unread) }
    }

    private fun update(index: Int, change: BookTurn.() -> BookTurn) {
        _turns.value = _turns.value.mapIndexed { i, turn -> if (i == index) turn.change() else turn }
    }

    private fun saveChat() {
        val done = _turns.value.filter { !it.loading && it.answer.isNotBlank() && it.error == null }
        if (done.isEmpty()) return
        val chat = SavedChat(
            id = chatId,
            title = AiChats.titleFor(done.first().question),
            turns = done.map { ChatTurn(it.question, it.answer, it.cites, it.engine, it.knowledgeCites) },
            updatedAt = System.currentTimeMillis(),
            kind = ChatKind.BOOK,
        )
        val list = AiChats.upsert(_saved.value, chat)
        _saved.value = list
        viewModelScope.launch { chats.save(bookKey(), list) }
    }

    fun jump(cite: CiteRef) {
        AiCorpus.requestJump(AiCorpus.Jump(cite.chapter, cite.progression, cite.snippet.trim().take(14)))
    }

    fun consumeToast() { _toast.value = null }

    fun confirmKnowledgeBuild(chapters: List<BookChapter>) {
        knowledge.confirm(chapters, _source.value, corpus.value?.pos?.chapter ?: 0)
    }

    fun dismissKnowledgeOffer() = knowledge.dismiss()
    fun pauseKnowledgeBuild() = knowledge.pauseByUser()

    fun openKnowledgeReview() {
        knowledgeReview.open(bookKey(), corpus.value?.pos?.chapter ?: 0, _guard.value)
    }

    fun mergeKnowledgeEntities(sourceEntityId: String, targetEntityId: String) =
        knowledgeReview.merge(sourceEntityId, targetEntityId)

    fun renameKnowledgeEntity(entityId: String, name: String) =
        knowledgeReview.rename(entityId, name)

    fun splitKnowledgeEntity(entityId: String, aliasText: String, newName: String) =
        knowledgeReview.split(entityId, aliasText, newName)

    fun rejectKnowledgeSuspected(linkId: Long) = knowledgeReview.rejectSuspected(linkId)

    fun markKnowledgeIssueWrong(kind: String, id: String) =
        knowledgeReview.markWrong(kind, id)

    fun summarizeCharacter(card: CharacterCard.View) {
        viewModelScope.launch {
            sideActions.summarizeCharacter(_source.value, title, author, bookKey(), card)
        }
    }

    fun saveNote(text: String, cite: CiteRef?, quote: String) {
        val snap = corpus.value
        val chapter = cite?.chapter ?: snap?.pos?.chapter ?: 0
        val href = snap?.href(chapter).orEmpty()
        viewModelScope.launch(Dispatchers.IO) {
            sideActions.saveNote(
                bookId = bookId,
                text = text,
                cite = cite,
                quote = quote,
                href = href,
                chapterTitle = snap?.chapterTitle(chapter).orEmpty(),
            )
            _toast.value = "已存入笔记"
        }
    }

    private fun bookKey(): String = bookId.ifBlank { corpus.value?.bookKey.orEmpty() }
    private fun citeOf(number: Int, passage: Passage) =
        CiteRef(number, passage.chapter, passage.progression, passage.title, passage.text.take(80))

    override fun onCleared() {
        requestJob?.cancel()
        knowledgeAuxJobs.forEach { it.cancel() }
    }
}
