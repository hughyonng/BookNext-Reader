package com.booknext.app.assistant.tools

import com.booknext.app.ai.access.EgressTier
import com.booknext.app.ai.access.ToolRisk
import com.booknext.app.ai.AiSource
import com.booknext.app.assistant.tool.AppToolDefinition
import com.booknext.app.assistant.tool.AppToolException
import com.booknext.app.assistant.tool.AppToolResult
import com.booknext.app.assistant.tool.ToolParameterSpec
import com.booknext.app.assistant.tool.ToolValueType
import com.booknext.app.assistant.tool.ToolExecutionContext
import com.booknext.app.assistant.tool.optionalStringArg
import com.booknext.app.assistant.tool.stringArg
import com.booknext.app.data.repository.BookShelfFilter
import com.booknext.app.data.repository.LibraryQueryService
import com.booknext.app.assistant.runtime.BookPolicySource
import com.booknext.app.ai.BookAiPolicy
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LibraryTools @Inject constructor(
    private val library: LibraryQueryService,
    private val policies: BookPolicySource,
) {
    val definitions: List<AppToolDefinition> = listOf(
        AppToolDefinition(
            name = "library.findBooks",
            description = "在本地书架按书名或作者查找书籍，只返回少量书目元数据。",
            parameters = listOf(
                ToolParameterSpec("query", ToolValueType.STRING, required = true, description = "书名、作者或简称"),
                ToolParameterSpec(
                    "filter",
                    ToolValueType.ENUM,
                    description = "书架筛选",
                    enumValues = BookShelfFilter.entries.map { it.name.lowercase() },
                ),
            ),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T1,
        ) { args, context ->
            val filter = when (args.optionalStringArg("filter")) {
                "favorite" -> BookShelfFilter.FAVORITE
                "finished" -> BookShelfFilter.FINISHED
                else -> BookShelfFilter.ALL
            }
            val books = library.find(args.stringArg("query"), filter)
                .filter { visibleTo(it.bookId, context.source) }
            AppToolResult(
                data = mapOf("books" to books.map { it.toMap() }),
                message = if (books.isEmpty()) "没有找到匹配的书" else "找到 ${books.size} 本候选",
                egressTier = EgressTier.T1,
            )
        },
        AppToolDefinition(
            name = "library.recentBooks",
            description = "读取最近阅读的少量书籍。",
            parameters = listOf(
                ToolParameterSpec("limit", ToolValueType.INTEGER, description = "最多 5 本"),
            ),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T1,
        ) { args, context ->
            val limit = (args["limit"] as? Number)?.toInt() ?: 5
            val books = library.recent(limit)
                .filter { visibleTo(it.bookId, context.source) }
            AppToolResult(
                data = mapOf("books" to books.map { it.toMap() }),
                message = if (books.isEmpty()) {
                    "没有最近阅读记录"
                } else {
                    "找到 ${books.size} 本最近阅读的书籍"
                },
                egressTier = EgressTier.T1,
            )
        },
        AppToolDefinition(
            name = "library.getProgress",
            description = "读取指定书的阅读进度和基础书目信息。",
            parameters = listOf(
                ToolParameterSpec("bookId", ToolValueType.STRING, required = true, description = "本地书 ID"),
            ),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T1,
        ) { args, _ ->
            val book = library.progress(args.stringArg("bookId"))
                ?: throw AppToolException("NOT_FOUND", "找不到这本书")
            AppToolResult(
                data = mapOf("book" to book.toMap()),
                message = "《${book.title}》已读 ${(book.readingPercent * 100).toInt()}%",
                egressTier = EgressTier.T1,
            )
        },
    )

    private fun visibleTo(bookId: String, source: AiSource): Boolean =
        isVisibleTo(policies.policy(bookId), source)

    internal companion object {
        fun isVisibleTo(policy: BookAiPolicy, source: AiSource): Boolean = when (policy) {
            BookAiPolicy.FOLLOW_GLOBAL -> true
            BookAiPolicy.LOCAL_ONLY -> source == AiSource.LOCAL
            BookAiPolicy.OFF -> false
        }
    }
}
