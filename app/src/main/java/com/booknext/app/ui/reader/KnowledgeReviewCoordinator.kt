package com.booknext.app.ui.reader

import com.booknext.app.data.repository.KnowledgeCorrectionService
import com.booknext.app.data.repository.KnowledgeReviewData
import com.booknext.app.data.repository.KnowledgeReviewRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class KnowledgeReviewUiState(
    val loading: Boolean = false,
    val data: KnowledgeReviewData? = null,
    val error: String? = null,
)

@Singleton
class KnowledgeReviewCoordinator @Inject constructor(
    private val repository: KnowledgeReviewRepository,
    private val corrections: KnowledgeCorrectionService,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(KnowledgeReviewUiState())
    val state: StateFlow<KnowledgeReviewUiState> = _state.asStateFlow()

    private var bookId = ""
    private var maxVisibleChapterIndex = 0
    private var guardEnabled = true
    private var loadJob: Job? = null
    private var mutationJob: Job? = null

    fun open(bookId: String, maxVisibleChapterIndex: Int, guardEnabled: Boolean) {
        this.bookId = bookId
        this.maxVisibleChapterIndex = maxVisibleChapterIndex
        this.guardEnabled = guardEnabled
        reload()
    }

    fun close() {
        loadJob?.cancel()
        mutationJob?.cancel()
        bookId = ""
        _state.value = KnowledgeReviewUiState()
    }

    fun reload() {
        if (bookId.isBlank()) return
        loadJob?.cancel()
        _state.value = _state.value.copy(loading = true, error = null)
        loadJob = scope.launch {
            runCatching {
                repository.load(bookId, maxVisibleChapterIndex, guardEnabled)
            }.onSuccess { data ->
                _state.value = KnowledgeReviewUiState(data = data)
            }.onFailure {
                _state.value = _state.value.copy(loading = false, error = it.message ?: "读取知识失败")
            }
        }
    }

    fun merge(sourceEntityId: String, targetEntityId: String) = mutate {
        corrections.mergeEntities(bookId, sourceEntityId, targetEntityId)
    }

    fun rename(entityId: String, name: String) = mutate {
        corrections.renameEntity(bookId, entityId, name)
    }

    fun split(entityId: String, aliasText: String, newName: String) = mutate {
        corrections.splitEntity(bookId, entityId, aliasText, newName)
    }

    fun rejectSuspected(linkId: Long) = mutate {
        corrections.rejectSuspectedLink(bookId, linkId)
    }

    fun markWrong(kind: String, id: String) = mutate {
        corrections.markIssueWrong(bookId, kind, id)
    }

    private fun mutate(block: suspend () -> Unit) {
        if (bookId.isBlank() || _state.value.loading || mutationJob?.isActive == true) return
        _state.value = _state.value.copy(loading = true, error = null)
        mutationJob = scope.launch {
            runCatching { block() }
                .onSuccess { reload() }
                .onFailure {
                    _state.value = _state.value.copy(loading = false, error = it.message ?: "修改失败")
                }
        }
    }
}
