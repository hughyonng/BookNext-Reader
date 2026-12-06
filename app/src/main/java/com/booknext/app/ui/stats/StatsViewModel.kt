package com.booknext.app.ui.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.data.local.db.BookDao
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class StatsState(
    val totalSeconds: Long = 0L,
    val finishedCount: Int = 0,
    val totalBooks: Int = 0,
    val lastBookTitle: String = "",
    val lastBookAuthor: String = "",
    val lastBookPercent: Float = 0f,
)

@HiltViewModel
class StatsViewModel @Inject constructor(
    private val bookDao: BookDao,
) : ViewModel() {

    private val _state = MutableStateFlow(StatsState())
    val state: StateFlow<StatsState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(bookDao.observeAll(), bookDao.observeFinished()) { all, finished ->
                val latest = all.maxByOrNull { it.lastReadAt }
                StatsState(
                    totalSeconds = all.sumOf { it.totalReadingSeconds },
                    finishedCount = finished.size,
                    totalBooks = all.size,
                    lastBookTitle = latest?.title ?: "",
                    lastBookAuthor = latest?.author.orEmpty().takeUnless { it == "未知" }.orEmpty(),
                    lastBookPercent = latest?.readingPercent?.coerceIn(0f, 1f) ?: 0f,
                )
            }.collect { _state.value = it }
        }
    }
}
