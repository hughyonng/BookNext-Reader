package com.booknext.app.ui.reader

import android.content.Context
import com.booknext.app.ai.AiCache
import com.booknext.app.ai.AiCacheKeys
import com.booknext.app.ai.AiChunk
import com.booknext.app.ai.AiEngine
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.CharacterCard
import com.booknext.app.ai.CiteRef
import com.booknext.app.ai.PromptVersions
import com.booknext.app.ai.ReadPrompts
import com.booknext.app.data.local.db.AnnotationEntity
import com.booknext.app.data.repository.AnnotationRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

@Singleton
class AiBookSideActions @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: AiEngine,
    private val cache: AiCache,
    private val annotations: AnnotationRepository,
) {
    private val _summaries = MutableStateFlow<Map<String, PeopleUi>>(emptyMap())
    val summaries: StateFlow<Map<String, PeopleUi>> = _summaries

    suspend fun summarizeCharacter(
        source: AiSource,
        title: String,
        author: String,
        bookKey: String,
        card: CharacterCard.View,
    ) {
        val name = card.character.name
        val current = _summaries.value[name] ?: PeopleUi(card = card, checked = true)
        val generator = engine.chat(source, feature = "character_summary", bookKey = bookKey)
        val key = AiCacheKeys.of(
            "character_summary", name, card.character.appearances.toString(), generator.cacheTag, PromptVersions.EXPLAIN,
        )
        val cached = cache.get(key)
        if (cached != null) {
            _summaries.value += name to current.copy(summary = cached, summaryLoading = false, summaryFromCache = true)
            return
        }
        _summaries.value += name to current.copy(summary = "", summaryLoading = true, summaryError = null)
        val text = StringBuilder()
        var failure: AiChunk.Failed? = null
        generator.stream(ReadPrompts.characterSummaryMessages(title, author, card)).collect { chunk ->
            when (chunk) {
                is AiChunk.Text -> {
                    text.append(chunk.text)
                    _summaries.value += name to current.copy(summary = text.toString(), summaryLoading = true)
                }
                is AiChunk.Failed -> failure = chunk
                is AiChunk.Stalled -> {}
                AiChunk.Done -> {}
            }
        }
        _summaries.value += name to current.copy(
            summary = text.toString(), summaryLoading = false, summaryError = failure?.message,
        )
        if (failure == null && text.isNotBlank()) cache.put(key, "character_summary", text.toString())
    }

    suspend fun saveNote(
        bookId: String,
        text: String,
        cite: CiteRef?,
        quote: String,
        href: String,
        chapterTitle: String,
    ) {
        if (text.isBlank()) return
        val locator = if (href.isBlank()) "" else Excerpts.tagLocator(
            com.booknext.app.ai.MiniJson.write(
                linkedMapOf(
                    "href" to href,
                    "type" to "application/xhtml+xml",
                    "locations" to mapOf("progression" to (cite?.progression ?: 0.0)),
                    "text" to mapOf("highlight" to quote.take(80)),
                ),
            ),
            chapterTitle,
            null,
        )
        val menu = SelectionMenuPrefs(context)
        annotations.upsert(
            AnnotationEntity(
                id = UUID.randomUUID().toString(),
                bookId = bookId,
                locatorJson = locator,
                type = menu.lastKind.key,
                color = menu.lastColor.color,
                note = text.trim(),
                selectedText = quote.trim().take(300),
                source = "ai",
            ),
        )
    }
}
