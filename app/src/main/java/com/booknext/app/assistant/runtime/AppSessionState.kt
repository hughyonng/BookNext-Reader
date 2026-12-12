package com.booknext.app.assistant.runtime

import com.booknext.app.ai.BookAiPolicy
import com.booknext.app.ai.AiSettings
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class AppSurface {
    HOME,
    READER,
    SETTINGS,
    KNOWLEDGE,
}

data class AppSessionSnapshot(
    val surface: AppSurface = AppSurface.HOME,
    val currentTab: String = "shelf",
    val currentOverlay: String? = null,
    val currentBookId: String? = null,
    val currentBookTitle: String? = null,
    val currentChapterIndex: Int? = null,
    val readingProgress: Float? = null,
    val bookAiPolicy: BookAiPolicy = BookAiPolicy.FOLLOW_GLOBAL,
    val aiSource: String? = null,
    val aiProviderId: String? = null,
    val aiModel: String? = null,
    val aiEngineLabel: String? = null,
    val preferences: Map<String, String> = emptyMap(),
) {
    fun promptValue(): Map<String, Any?> = buildMap {
        put("surface", surface.name)
        put("currentTab", currentTab)
        currentOverlay?.let { put("currentOverlay", it) }
        currentBookId?.let { put("currentBookId", it) }
        currentBookTitle?.let { put("currentBookTitle", it) }
        currentChapterIndex?.let { put("currentChapterIndex", it) }
        readingProgress?.let { put("readingProgress", it) }
        put("bookAiPolicy", bookAiPolicy.key)
        aiSource?.let { put("aiSource", it) }
        aiProviderId?.let { put("aiProviderId", it) }
        aiModel?.let { put("aiModel", it) }
        aiEngineLabel?.let { put("aiEngineLabel", it) }
        if (preferences.isNotEmpty()) put("preferences", preferences)
    }
}

@Singleton
class AppSessionState @Inject constructor() {
    private val _state = MutableStateFlow(AppSessionSnapshot())
    val state: StateFlow<AppSessionSnapshot> = _state

    fun publish(value: AppSessionSnapshot) {
        if (_state.value != value) _state.value = value
    }
}

interface BookPolicySource {
    fun policy(bookId: String): BookAiPolicy
}

@Singleton
class SettingsBookPolicySource @Inject constructor(
    private val settings: AiSettings,
) : BookPolicySource {
    override fun policy(bookId: String): BookAiPolicy = settings.bookPolicy(bookId)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AppSessionModule {
    @Binds
    abstract fun bindBookPolicySource(source: SettingsBookPolicySource): BookPolicySource
}
