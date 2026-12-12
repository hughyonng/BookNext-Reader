package com.booknext.app.assistant.tool

import com.booknext.app.assistant.runtime.AppSurface
import com.booknext.app.assistant.tools.KnowledgeStatusTools
import com.booknext.app.assistant.tools.LibraryTools
import com.booknext.app.assistant.tools.NavigationTools
import com.booknext.app.assistant.tools.BookQaTools
import com.booknext.app.assistant.tools.LibraryWriteTools
import com.booknext.app.assistant.tools.MemoryTools
import com.booknext.app.assistant.tools.ReaderStyleTools
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppToolRegistry private constructor(
    private val values: Map<String, AppToolDefinition>,
) {
    @Inject
    constructor(
        library: LibraryTools,
        navigation: NavigationTools,
        knowledge: KnowledgeStatusTools,
        bookQa: BookQaTools,
        libraryWrite: LibraryWriteTools,
        readerStyle: ReaderStyleTools,
        memory: MemoryTools,
    ) : this(
        definitionsOf(
            library.definitions +
                navigation.definitions +
                knowledge.definitions +
                bookQa.definitions +
                libraryWrite.definitions +
                readerStyle.definitions +
                memory.definitions,
        ),
    )

    internal constructor(definitions: List<AppToolDefinition>) : this(definitionsOf(definitions))

    fun find(name: String): AppToolDefinition? = values[name]

    fun available(surface: AppSurface): List<AppToolDefinition> =
        values.values.filter { surface in it.surfaces }

    private companion object {
        fun definitionsOf(definitions: List<AppToolDefinition>): Map<String, AppToolDefinition> {
            val values = definitions.associateBy { it.name }
            require(values.size == definitions.size) { "Duplicate app tool name" }
            return values
        }
    }
}
