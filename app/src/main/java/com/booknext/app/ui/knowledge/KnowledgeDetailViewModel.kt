package com.booknext.app.ui.knowledge

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.ai.AiModelSelection
import com.booknext.app.ai.AiSettings
import com.booknext.app.ai.AiSurface
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.KnowledgeChapterSourceKind
import com.booknext.app.ai.KnowledgeBuildMode
import com.booknext.app.ai.KnowledgeBuildProgress
import com.booknext.app.ai.KnowledgeExtractionCompletion
import com.booknext.app.ai.KnowledgeVectorIndexAvailability
import com.booknext.app.ai.KnowledgeVectorIndexCoordinator
import com.booknext.app.ai.KnowledgeVectorIndexProgress
import com.booknext.app.ai.VectorModelState
import com.booknext.app.ai.VectorModelStore
import com.booknext.app.ai.VectorModels
import com.booknext.app.ai.VectorSettings
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeBuildStateEntity
import com.booknext.app.data.local.db.ChapterKnowledgeStatusDao
import com.booknext.app.data.local.db.ChapterSourceMetaDao
import com.booknext.app.data.local.db.KnowledgeDependencyDao
import com.booknext.app.data.local.db.KnowledgeEventGraphDao
import com.booknext.app.data.local.db.KnowledgeExtractionAttemptDao
import com.booknext.app.data.local.db.KnowledgeRunEventEntity
import com.booknext.app.data.repository.BookRepository
import com.booknext.app.data.repository.KnowledgeAccessScope
import com.booknext.app.data.repository.KnowledgeBookContentLoader
import com.booknext.app.data.repository.KnowledgeReadRepository
import com.booknext.app.ui.reader.AiBookKnowledgeCoordinator
import com.booknext.app.ui.reader.KnowledgeReviewActions
import com.booknext.app.ui.reader.KnowledgeReviewCoordinator
import com.booknext.app.ui.reader.KnowledgeReviewUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class KnowledgeQualityCounts(
    val people: Int = 0,
    val places: Int = 0,
    val factions: Int = 0,
    val items: Int = 0,
    val filteredItems: Int = 0,
    val events: Int = 0,
    val aliases: Int = 0,
    val suspected: Int = 0,
    val failedChapters: Int = 0,
    val sourceMissingChapters: Int = 0,
    val nonBodyChapters: Int = 0,
    val partialAttempts: Int = 0,
    val invalidAttempts: Int = 0,
    val truncatedAttempts: Int = 0,
    val noParticipantEvents: Int = 0,
    val zeroEventChapters: Int = 0,
)

@HiltViewModel
class KnowledgeDetailViewModel @Inject constructor(
    private val books: BookRepository,
    private val content: KnowledgeBookContentLoader,
    private val stateDao: KnowledgeBuildStateDao,
    private val chapterStatusDao: ChapterKnowledgeStatusDao,
    private val chapterSourceMetaDao: ChapterSourceMetaDao,
    private val attemptDao: KnowledgeExtractionAttemptDao,
    private val dependencyDao: KnowledgeDependencyDao,
    private val eventDao: KnowledgeEventGraphDao,
    private val knowledgeRead: KnowledgeReadRepository,
    private val knowledge: AiBookKnowledgeCoordinator,
    private val knowledgeReview: KnowledgeReviewCoordinator,
    private val settings: AiSettings,
    private val vectorIndex: KnowledgeVectorIndexCoordinator,
    private val vectorSettings: VectorSettings,
    private val vectorModelStore: VectorModelStore,
) : ViewModel(), KnowledgeReviewActions {
    private val _book = MutableStateFlow<BookEntity?>(null)
    val book: StateFlow<BookEntity?> = _book
    private val _chapters = MutableStateFlow<List<BookChapter>>(emptyList())
    val chapters: StateFlow<List<BookChapter>> = _chapters
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _buildState = MutableStateFlow<KnowledgeBuildStateEntity?>(null)
    val buildState: StateFlow<KnowledgeBuildStateEntity?> = _buildState
    private val _events = MutableStateFlow<List<KnowledgeRunEventEntity>>(emptyList())
    val events: StateFlow<List<KnowledgeRunEventEntity>> = _events
    private val _covered = MutableStateFlow<Set<Int>>(emptySet())
    val covered: StateFlow<Set<Int>> = _covered
    private val _staleBlocks = MutableStateFlow(0)
    val staleBlocks: StateFlow<Int> = _staleBlocks
    private val _completedBlocks = MutableStateFlow(0)
    val completedBlocks: StateFlow<Int> = _completedBlocks
    private val _quality = MutableStateFlow(KnowledgeQualityCounts())
    val quality: StateFlow<KnowledgeQualityCounts> = _quality

    val progress: StateFlow<Map<String, KnowledgeBuildProgress>> = knowledge.progress
    val vectorProgress: StateFlow<Map<String, KnowledgeVectorIndexProgress>> = vectorIndex.progress
    val vectorAvailability: StateFlow<KnowledgeVectorIndexAvailability> = combine(
        vectorSettings.enabled,
        vectorSettings.modelId,
        vectorModelStore.state,
    ) { enabled, modelId, states ->
        val model = VectorModels.byId(modelId)
        KnowledgeVectorIndexAvailability(
            enabled = enabled,
            model = model,
            modelReady = model != null && states[model.id] is VectorModelState.Ready,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        KnowledgeVectorIndexAvailability(),
    )
    override val knowledgeReviewState: StateFlow<KnowledgeReviewUiState> = knowledgeReview.state

    private val _selection = MutableStateFlow(settings.modelSelection(AiSurface.KNOWLEDGE))
    val selection: StateFlow<AiModelSelection> = _selection
    private val _mode = MutableStateFlow(settings.knowledgeBuildMode())
    val mode: StateFlow<KnowledgeBuildMode> = _mode

    private var bookId = ""
    private val jobs = ArrayList<Job>()

    fun open(id: String) {
        if (bookId == id && _book.value != null) return
        bookId = id
        jobs.forEach(Job::cancel)
        jobs.clear()
        _loading.value = true
        _error.value = null
        _book.value = null
        _chapters.value = emptyList()
        _buildState.value = null
        _events.value = emptyList()
        _covered.value = emptySet()
        _staleBlocks.value = 0
        _completedBlocks.value = 0
        _quality.value = KnowledgeQualityCounts()
        _selection.value = settings.modelSelection(AiSurface.KNOWLEDGE)
        _mode.value = settings.knowledgeBuildMode()
        viewModelScope.launch {
            val bookResult = runCatching { books.getById(id) ?: error("找不到这本书") }
            val book = bookResult.getOrElse {
                _error.value = it.message ?: "读取这本书的知识库失败"
                _loading.value = false
                return@launch
            }
            _book.value = book
            knowledge.open(id, book.title, book.author)
            observe()
            refreshQuality()
            runCatching { content.load(id) }
                .onSuccess { _chapters.value = it }
                .onFailure { _error.value = it.message ?: "读取正文失败，暂时只能查看已有进度" }
            _loading.value = false
        }
    }

    private fun observe() {
        jobs += viewModelScope.launch {
            stateDao.observeState(bookId).collect { _buildState.value = it }
        }
        jobs += viewModelScope.launch {
            stateDao.observeRecentEvents(bookId).collect { _events.value = it }
        }
        jobs += viewModelScope.launch {
            eventDao.observeV2SummaryChapterIndices(bookId).collect { _covered.value = it.toSet() }
        }
        jobs += viewModelScope.launch {
            dependencyDao.observeStaleBlockCount(bookId).collect { _staleBlocks.value = it }
        }
        jobs += viewModelScope.launch {
            dependencyDao.observeCompletedBlockCount(bookId).collect { _completedBlocks.value = it }
        }
    }

    fun refreshQuality() {
        if (bookId.isBlank()) return
        viewModelScope.launch {
            val snapshot = knowledgeRead.snapshot(
                KnowledgeAccessScope(bookId, Int.MAX_VALUE, guardEnabled = false, includeLowTrust = false),
            )
            val sourceMeta = runCatching { chapterSourceMetaDao.forBook(bookId) }
                .getOrDefault(emptyList())
            val zeroEventChapters = runCatching {
                chapterStatusDao.zeroEventChaptersNeedingConfirmation(bookId)
            }.getOrDefault(emptyList())
            val participantEventIds = snapshot.eventParticipants.map { it.eventId }.toSet()
            _quality.value = KnowledgeQualityCounts(
                people = snapshot.entities.count { it.entityType == "PERSON" },
                places = snapshot.entities.count { it.entityType == "PLACE" },
                factions = snapshot.entities.count { it.entityType == "FACTION" },
                items = snapshot.entities.count { it.entityType == "ITEM" },
                filteredItems = snapshot.filteredItems,
                events = snapshot.events.size,
                aliases = snapshot.aliases.size,
                suspected = snapshot.suspectedLinks.size,
                failedChapters = _buildState.value?.failedChapters ?: 0,
                sourceMissingChapters = _buildState.value?.sourceMissingChapters
                    ?: sourceMeta.count { it.sourceKind == KnowledgeChapterSourceKind.SOURCE_MISSING.name },
                nonBodyChapters = sourceMeta.count {
                    it.sourceKind !in setOf(
                        KnowledgeChapterSourceKind.BODY.name,
                        KnowledgeChapterSourceKind.UNKNOWN.name,
                        KnowledgeChapterSourceKind.SOURCE_MISSING.name,
                    )
                },
                partialAttempts = attemptDao.countByStatus(
                    bookId,
                    KnowledgeExtractionCompletion.PARTIAL.name,
                ),
                invalidAttempts = attemptDao.countByStatus(
                    bookId,
                    KnowledgeExtractionCompletion.INVALID.name,
                ),
                truncatedAttempts = attemptDao.truncatedCount(bookId),
                noParticipantEvents = snapshot.events.count { it.eventId !in participantEventIds },
                zeroEventChapters = zeroEventChapters.size,
            )
        }
    }

    fun confirm() {
        if (_chapters.value.isEmpty()) return
        knowledge.confirm(_chapters.value, currentChapter())
    }

    fun pause() {
        knowledge.pauseByUser()
    }

    fun dismissOffer() = knowledge.dismiss()

    fun buildVectorIndex() {
        if (bookId.isBlank() || _chapters.value.isEmpty()) return
        vectorIndex.start(bookId, _chapters.value)
    }

    fun cancelVectorIndex() {
        if (bookId.isNotBlank()) vectorIndex.cancel(bookId)
    }

    fun setSelection(value: AiModelSelection) {
        if (_selection.value == value) return
        knowledge.pauseForModelSwitch()
        settings.setModelSelection(AiSurface.KNOWLEDGE, value)
        _selection.value = value
    }

    fun setMode(value: KnowledgeBuildMode) {
        if (_mode.value == value) return
        knowledge.pauseForModelSwitch()
        settings.setKnowledgeBuildMode(value)
        _mode.value = value
    }

    fun onlineOptions() = settings.onlineModelOptions()
    fun localOptions() = settings.localModelOptions()

    override fun openKnowledgeReview() {
        knowledgeReview.open(bookId, _chapters.value.lastIndex.coerceAtLeast(0), guardEnabled = false)
    }

    override fun mergeKnowledgeEntities(sourceEntityId: String, targetEntityId: String) =
        knowledgeReview.merge(sourceEntityId, targetEntityId)

    override fun renameKnowledgeEntity(entityId: String, name: String) =
        knowledgeReview.rename(entityId, name)

    override fun splitKnowledgeEntity(entityId: String, aliasText: String, newName: String) =
        knowledgeReview.split(entityId, aliasText, newName)

    override fun rejectKnowledgeSuspected(linkId: Long) = knowledgeReview.rejectSuspected(linkId)

    override fun markKnowledgeIssueWrong(kind: String, id: String) = knowledgeReview.markWrong(kind, id)

    private fun currentChapter(): Int {
        val raw = _book.value?.progress.orEmpty()
        val number = raw.takeWhile(Char::isDigit).toIntOrNull() ?: 0
        return number.coerceIn(0, _chapters.value.lastIndex.coerceAtLeast(0))
    }
}
