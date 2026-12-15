package com.booknext.app.domain.bookqa

import com.booknext.app.ai.AiCorpus
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.BookAiPolicy
import com.booknext.app.ai.CharacterCard
import com.booknext.app.ai.ChatMessage
import com.booknext.app.ai.CiteRef
import com.booknext.app.ai.KnowledgeCite
import com.booknext.app.ai.Passage
import com.booknext.app.ai.ReadPrompts
import com.booknext.app.ai.TextGenerator

enum class AskBookMode {
    READER_CONTEXT,
    BACKGROUND_KNOWLEDGE,
}

data class AskBookRequest(
    val bookId: String,
    val title: String,
    val author: String,
    val question: String,
    val modelQuestion: String = question,
    val searchHint: String = question,
    val mode: AskBookMode,
    val snapshot: AiCorpus.Snapshot?,
    val source: AiSource,
    val bookPolicy: BookAiPolicy,
    val guardEnabled: Boolean,
    val maxVisibleChapterIndex: Int,
    val history: List<Pair<String, String>>,
    val generator: TextGenerator,
    val tool: ReadPrompts.Tool? = null,
    val force: Boolean = false,
)

data class AskBookResult(
    val answer: String,
    val excerpts: List<Passage> = emptyList(),
    val citations: List<CiteRef> = emptyList(),
    val citesAreRefs: Boolean = false,
    val knowledgeCites: List<KnowledgeCite> = emptyList(),
    val scope: String = "",
    val fromCache: Boolean = false,
    val overviewInsufficient: Boolean = false,
    val engine: String = "",
    val knowledgeComplete: Boolean = true,
    val allowModelSupplement: Boolean = false,
)

sealed interface AskBookEvent {
    data class Started(val engine: String) : AskBookEvent

    data class ContextReady(
        val scope: String = "",
        val people: List<CharacterCard.View> = emptyList(),
        val willGenerate: Boolean,
    ) : AskBookEvent

    data class TextDelta(val text: String) : AskBookEvent
    data class Completed(val result: AskBookResult) : AskBookEvent
    data class Failed(val message: String) : AskBookEvent
}

data class AskMaterial(
    val messages: List<ChatMessage>,
    val excerpts: List<Passage>,
    val overviewInsufficient: Boolean,
    val knowledgeCites: List<KnowledgeCite> = emptyList(),
    val scope: String = "",
    val knowledgeComplete: Boolean = true,
    val allowModelSupplement: Boolean = false,
    val lastWholeChapter: Int? = null,
)

data class ToolMaterial(
    val messages: List<ChatMessage>,
    val scope: String,
    val people: List<CharacterCard.View> = emptyList(),
    val cacheKeyPart: String,
    val knowledgeCites: List<KnowledgeCite> = emptyList(),
)

/** Material gathering is separated from generation so it can be characterized without a model. */
interface BookQaMaterialSource {
    suspend fun ask(
        question: String,
        snap: AiCorpus.Snapshot,
        title: String,
        author: String,
        guard: Boolean,
        history: List<Pair<String, String>>,
        bookKey: String,
        searchHint: String = question,
    ): AskMaterial

    suspend fun tool(
        tool: ReadPrompts.Tool,
        snap: AiCorpus.Snapshot,
        title: String,
        author: String,
        guard: Boolean,
        bookKey: String,
    ): ToolMaterial?
}

/** Materials available without opening or re-parsing the book file. */
interface BackgroundBookMaterialSource {
    suspend fun ask(
        bookId: String,
        title: String,
        author: String,
        question: String,
        guard: Boolean,
        maxVisibleChapterIndex: Int,
        history: List<Pair<String, String>>,
        searchHint: String = question,
    ): AskMaterial
}
