package com.booknext.app.ui.reader

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.ai.AiChatStore
import com.booknext.app.ai.AiChats
import com.booknext.app.ai.AiConfig
import com.booknext.app.ai.AiCorpus
import com.booknext.app.ai.AiEngine
import com.booknext.app.ai.AiInstruction
import com.booknext.app.ai.AiInstructionStore
import com.booknext.app.ai.AiModelSelection
import com.booknext.app.ai.AiSettings
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.AiSurface
import com.booknext.app.ai.BookAiPolicy
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.CharacterCard
import com.booknext.app.ai.ChatKind
import com.booknext.app.ai.ChatTurn
import com.booknext.app.ai.CiteRef
import com.booknext.app.ai.KnowledgeBuildMode
import com.booknext.app.ai.ReadPrompts
import com.booknext.app.ai.SavedChat
import com.booknext.app.ai.SpoilerGuard
import com.booknext.app.data.repository.ChapterKnowledgeRepository
import com.booknext.app.data.repository.KnowledgeP0Reconciler
import com.booknext.app.data.repository.KnowledgeReadRepository
import com.booknext.app.domain.bookqa.AskBookEvent
import com.booknext.app.domain.bookqa.AskBookMode
import com.booknext.app.domain.bookqa.AskBookRequest
import com.booknext.app.domain.bookqa.AskBookUseCase
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeDependencyDao
import com.booknext.app.data.local.db.KnowledgeBuildStateEntity
import com.booknext.app.data.local.db.KnowledgeEventGraphDao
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class AiBookSessionViewModel @Inject constructor(
    private val engine: AiEngine,
    private val settings: AiSettings,
    private val chats: AiChatStore,
    private val instructionStore: AiInstructionStore,
    @ApplicationContext private val context: Context,
    private val chapterKnowledge: ChapterKnowledgeRepository,
    private val knowledgeRead: KnowledgeReadRepository,
    private val passageStore: com.booknext.app.data.repository.KnowledgePassageStore,
    private val knowledgeStateDao: KnowledgeBuildStateDao,
    private val knowledgeDependencyDao: KnowledgeDependencyDao,
    private val knowledgeEventGraphDao: KnowledgeEventGraphDao,
    private val p0Reconciler: KnowledgeP0Reconciler,
    private val knowledge: AiBookKnowledgeCoordinator,
    private val knowledgeReview: KnowledgeReviewCoordinator,
    private val askBook: AskBookUseCase,
    private val sideActions: AiBookSideActions,
) : ViewModel(), KnowledgeReviewActions {
    private val prefs = context.getSharedPreferences(AiSettings.PREFS, Context.MODE_PRIVATE)
    val corpus = AiCorpus.state
    val config: StateFlow<AiConfig> = settings.config

    private val _mode = MutableStateFlow(AiBookMode.BOOK)
    val mode: StateFlow<AiBookMode> = _mode
    private val _selection = MutableStateFlow(settings.modelSelection(AiSurface.BOOK_SHEET))
    val selection: StateFlow<AiModelSelection> = _selection
    private val _knowledgeSelection = MutableStateFlow(settings.modelSelection(AiSurface.KNOWLEDGE))
    val knowledgeSelection: StateFlow<AiModelSelection> = _knowledgeSelection
    private val _knowledgeBuildMode = MutableStateFlow(settings.knowledgeBuildMode())
    val knowledgeBuildMode: StateFlow<KnowledgeBuildMode> = _knowledgeBuildMode
    private val _source = MutableStateFlow(_selection.value.source)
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
    private val _completedKnowledgeBlocks = MutableStateFlow(0)
    val completedKnowledgeBlocks: StateFlow<Int> = _completedKnowledgeBlocks
    private val _v2CoveredChapters = MutableStateFlow(-1)
    val v2CoveredChapters: StateFlow<Int> = _v2CoveredChapters
    private val _v2CoveredChapterIndices = MutableStateFlow<Set<Int>>(emptySet())
    val v2CoveredChapterIndices: StateFlow<Set<Int>> = _v2CoveredChapterIndices
    private val _basicCoveredChapterIndices = MutableStateFlow<Set<Int>>(emptySet())
    val basicCoveredChapterIndices: StateFlow<Set<Int>> = _basicCoveredChapterIndices
    override val knowledgeReviewState: StateFlow<KnowledgeReviewUiState> = knowledgeReview.state
    val instructions: StateFlow<List<AiInstruction>> = instructionStore.list

    private var bookId = ""
    private var title = ""
    private var author = ""
    private var chatId = AiChats.newId()
    private var requestJob: Job? = null
    private var knowledgeStateJob: Job? = null
    private val knowledgeAuxJobs = mutableListOf<Job>()
    private var knowledgeViewGeneration = 0L

    init {
        viewModelScope.launch {
            corpus.collect { snap ->
                if (snap != null && snap.bookKey == bookId && snap.chapters.isNotEmpty()) {
                    knowledge.onChapters(snap.chapters, snap.pos.chapter)
                }
            }
        }
        viewModelScope.launch {
            corpus.filterNotNull().filter { it.bookKey == bookId }.map { it.pos.chapter }
                .distinctUntilChanged().collect {
                    corpus.value?.takeIf { s -> s.bookKey == bookId && s.chapters.isNotEmpty() }
                        ?.let { knowledge.resumeAfterRequest(it.chapters, it.pos.chapter) }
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
            _knowledgeState.value = null
            _knowledgeEvents.value = emptyList()
            _legacyKnowledgeCount.value = 0
            _staleKnowledgeBlocks.value = 0
            _completedKnowledgeBlocks.value = 0
            _v2CoveredChapters.value = -1
            _v2CoveredChapterIndices.value = emptySet()
            _basicCoveredChapterIndices.value = emptySet()
        }
        // 每次打开页面都重建知识状态订阅。旧 Room Flow 可能在 cancel 后仍交付最后一帧，
        // 因此再用 bookId + generation 双重校验，禁止旧书的晚到状态覆盖当前书。
        knowledgeStateJob?.cancel()
        knowledgeStateJob = null
        knowledgeAuxJobs.forEach { it.cancel() }
        knowledgeAuxJobs.clear()
        val viewGeneration = ++knowledgeViewGeneration
        this.bookId = bookId
        this.title = title
        this.author = author
        knowledge.open(bookId, title, author)
        knowledgeAuxJobs += viewModelScope.launch(Dispatchers.IO) {
            val snap = corpus.filterNotNull().first { it.bookKey == bookId && it.chapters.isNotEmpty() }
            try {
                p0Reconciler.reconcile(bookId, snap.chapters)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w("BookNext", "知识库 P0 对账失败，保留已有状态", failure)
            }
            try {
                passageStore.backfillOnOpen(bookId, snap.chapters, knowledgeStateDao.identitiesFor(bookId))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w("BookNext", "补建原文索引失败，保留原定位", failure)
            }
        }
        _selection.value = settings.modelSelection(AiSurface.BOOK_SHEET)
        _source.value = _selection.value.source
        _knowledgeSelection.value = settings.modelSelection(AiSurface.KNOWLEDGE)
        _knowledgeBuildMode.value = settings.knowledgeBuildMode()
        _bookPolicy.value = settings.bookPolicy(bookKey())
        viewModelScope.launch {
            _saved.value = chats.load(bookKey()).filter { it.kind == ChatKind.BOOK }
        }
        knowledgeStateJob = viewModelScope.launch {
            knowledgeStateDao.observeState(bookId).collect {
                if (isCurrentKnowledgeView(bookId, viewGeneration)) {
                    _knowledgeState.value = it
                }
            }
        }
        knowledgeAuxJobs += viewModelScope.launch {
            knowledgeStateDao.observeRecentEvents(bookId).collect {
                if (isCurrentKnowledgeView(bookId, viewGeneration)) _knowledgeEvents.value = it
            }
        }
        knowledgeAuxJobs += viewModelScope.launch {
            knowledgeDependencyDao.observeStaleBlockCount(bookId).collect {
                if (isCurrentKnowledgeView(bookId, viewGeneration)) _staleKnowledgeBlocks.value = it
            }
        }
        knowledgeAuxJobs += viewModelScope.launch {
            knowledgeDependencyDao.observeCompletedBlockCount(bookId).collect {
                if (isCurrentKnowledgeView(bookId, viewGeneration)) _completedKnowledgeBlocks.value = it
            }
        }
        knowledgeAuxJobs += viewModelScope.launch {
            knowledgeEventGraphDao.observeV2SummaryChapterIndices(bookId).collect { indices ->
                if (isCurrentKnowledgeView(bookId, viewGeneration)) {
                    _v2CoveredChapterIndices.value = indices.toSet()
                    _v2CoveredChapters.value = indices.size
                }
            }
        }
        knowledgeAuxJobs += viewModelScope.launch {
            knowledgeEventGraphDao.observeBasicSummaryChapterIndices(bookId).collect { indices ->
                if (isCurrentKnowledgeView(bookId, viewGeneration)) {
                    _basicCoveredChapterIndices.value = indices.toSet()
                }
            }
        }
        knowledgeAuxJobs += viewModelScope.launch {
            val count = chapterKnowledge.summaryCount(bookId)
            if (isCurrentKnowledgeView(bookId, viewGeneration)) _legacyKnowledgeCount.value = count
        }
        corpus.value?.takeIf { it.bookKey == bookId && it.chapters.isNotEmpty() }?.let {
            knowledge.onChapters(it.chapters, it.pos.chapter)
        }
    }

    fun currentBookKey(): String = bookKey()

    private fun isCurrentKnowledgeView(expectedBookId: String, generation: Long): Boolean =
        bookId == expectedBookId && knowledgeViewGeneration == generation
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
        setSelection(_selection.value.copy(source = value))
    }

    fun setSelection(value: AiModelSelection) {
        if (_selection.value == value) return
        settings.setModelSelection(AiSurface.BOOK_SHEET, value)
        _selection.value = value
        _source.value = value.source
    }

    fun onlineOptions() = settings.onlineModelOptions()
    fun localOptions() = settings.localModelOptions()

    fun setKnowledgeSelection(value: AiModelSelection) {
        if (_knowledgeSelection.value == value) return
        knowledge.pauseForModelSwitch()
        settings.setModelSelection(AiSurface.KNOWLEDGE, value)
        _knowledgeSelection.value = value
    }

    fun setKnowledgeBuildMode(value: KnowledgeBuildMode) {
        if (_knowledgeBuildMode.value == value) return
        knowledge.pauseForModelSwitch()
        settings.setKnowledgeBuildMode(value)
        _knowledgeBuildMode.value = value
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

    fun renameChat(id: String, title: String) {
        val list = AiChats.rename(_saved.value, id, title)
        _saved.value = list
        viewModelScope.launch { chats.save(bookKey(), list) }
    }

    fun toggleChatPinned(id: String) {
        val chat = _saved.value.firstOrNull { it.id == id } ?: return
        val list = AiChats.setPinned(_saved.value, id, !chat.pinned)
        _saved.value = list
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
        val selection = _selection.value
        val src = selection.source
        val bid = bookKey()
        val generator = engine.chat(
            selection,
            feature = if (tool == null) "ask_book" else "tool_" + tool.key,
            bookKey = bid,
        )
        val history = _turns.value.filter { !it.loading && it.error == null && it.answer.isNotBlank() }
            .map { it.question to it.answer }
        val index = _turns.value.size
        _turns.value = _turns.value + BookTurn(question, engine = generator.label)

        val request = AskBookRequest(
            bookId = bid,
            title = title,
            author = author,
            question = question,
            modelQuestion = modelQuestion,
            searchHint = searchHint,
            mode = AskBookMode.READER_CONTEXT,
            snapshot = snap,
            source = src,
            bookPolicy = _bookPolicy.value,
            guardEnabled = _guard.value,
            maxVisibleChapterIndex = snap.pos.chapter,
            history = history,
            generator = generator,
            tool = tool,
            force = force,
        )
        requestJob = viewModelScope.launch {
            val streamed = StringBuilder()
            var shouldResumeKnowledge = false
            try {
                askBook.execute(request).collect { event ->
                    when (event) {
                        is AskBookEvent.Started -> Unit
                        is AskBookEvent.ContextReady -> {
                            if (event.scope.isNotBlank()) {
                                update(index) { copy(scope = event.scope) }
                            }
                            if (event.people.isNotEmpty()) _people.value = event.people
                            if (event.willGenerate) {
                                knowledge.pauseForUserRequest()
                            }
                            shouldResumeKnowledge = true
                        }
                        is AskBookEvent.TextDelta -> {
                            streamed.append(event.text)
                            val scope = _turns.value.getOrNull(index)?.scope.orEmpty()
                            update(index) { copy(answer = streamed.toString(), scope = scope) }
                        }
                        is AskBookEvent.Completed -> {
                            val result = event.result
                            update(index) {
                                copy(
                                    answer = result.answer,
                                    loading = false,
                                    cites = result.citations,
                                    citesAreRefs = result.citesAreRefs,
                                    scope = result.scope,
                                    fromCache = result.fromCache,
                                    knowledgeCites = result.knowledgeCites,
                                    uncited = _guard.value &&
                                        result.excerpts.isNotEmpty() &&
                                        result.citesAreRefs,
                                )
                            }
                            scanUnread(index, result.answer, bid, snap.pos.chapter)
                            saveChat()
                        }
                        is AskBookEvent.Failed -> {
                            update(index) { copy(loading = false, error = event.message) }
                        }
                    }
                }
            } finally {
                if (shouldResumeKnowledge) {
                    knowledge.resumeAfterRequest(snap.chapters, snap.pos.chapter)
                }
            }
        }
    }

    /** B8：所有书籍工具（包括新增的时间线和伏笔疑点）都必须经过未读实体扫描。 */
    private suspend fun scanUnread(index: Int, answer: String, bookKey: String, currentChapter: Int) {
        if (!_guard.value || bookKey.isBlank() || answer.isBlank()) return
        val unread = withContext(Dispatchers.Default) {
            SpoilerGuard.unreadMentions(answer, knowledgeRead.knownEntities(bookKey), currentChapter)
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
            title = _saved.value.firstOrNull { it.id == chatId }?.title
                ?: AiChats.titleFor(done.first().question),
            turns = done.map { ChatTurn(it.question, it.answer, it.cites, it.engine, it.knowledgeCites) },
            updatedAt = System.currentTimeMillis(),
            kind = ChatKind.BOOK,
            pinned = _saved.value.firstOrNull { it.id == chatId }?.pinned == true,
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
        knowledge.confirm(chapters, corpus.value?.pos?.chapter ?: 0)
    }

    fun dismissKnowledgeOffer() = knowledge.dismiss()
    fun pauseKnowledgeBuild() = knowledge.pauseByUser()

    fun enrichCurrentChapterEvents() {
        val snap = corpus.value ?: return
        knowledge.enrichCurrentChapter(snap.chapters, snap.pos.chapter) { error ->
            _toast.value = error?.let { "事件补齐失败：$it" } ?: "本章事件已补齐"
        }
    }

    fun upgradeKnowledgeToFullV2() {
        val snap = corpus.value ?: return
        knowledge.upgradeToFullV2(snap.chapters, snap.pos.chapter)
    }

    override fun openKnowledgeReview() {
        knowledgeReview.open(bookKey(), corpus.value?.pos?.chapter ?: 0, _guard.value)
    }

    override fun repairKnowledgeHistory() {
        corpus.value?.let { knowledgeReview.repair(it.bookKey, it.chapters) }
    }

    override fun undoKnowledgeEdit() = knowledgeReview.undo()

    override fun mergeKnowledgeEntities(sourceEntityId: String, targetEntityId: String) =
        knowledgeReview.merge(sourceEntityId, targetEntityId)

    override fun renameKnowledgeEntity(entityId: String, name: String) =
        knowledgeReview.rename(entityId, name)

    override fun splitKnowledgeEntity(entityId: String, aliasText: String, newName: String) =
        knowledgeReview.split(entityId, aliasText, newName)

    override fun confirmKnowledgeParticipant(link: Long, person: String) =
        knowledgeReview.confirmParticipant(link, person)

    override fun rejectKnowledgeSuspected(linkId: Long) = knowledgeReview.rejectSuspected(linkId)

    override fun markKnowledgeIssueWrong(kind: String, id: String) =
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

    override fun onCleared() {
        requestJob?.cancel()
        knowledgeAuxJobs.forEach { it.cancel() }
    }
}
