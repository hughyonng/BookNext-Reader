package com.booknext.app.assistant.tools

import com.booknext.app.ai.access.EgressTier
import com.booknext.app.ai.access.ToolRisk
import com.booknext.app.assistant.nav.UiIntent
import com.booknext.app.assistant.tool.AppToolDefinition
import com.booknext.app.assistant.tool.AppToolResult
import com.booknext.app.assistant.tool.ToolParameterSpec
import com.booknext.app.assistant.tool.ToolValueType
import com.booknext.app.assistant.tool.optionalStringArg
import com.booknext.app.assistant.tool.stringArg
import com.booknext.app.assistant.tool.AppToolException
import com.booknext.app.data.repository.LibraryQueryService
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NavigationTools @Inject constructor(
    private val library: LibraryQueryService,
) {
    val definitions: List<AppToolDefinition> = listOf(
        AppToolDefinition(
            name = "app.openBookByTitle",
            description = "按书名、作者或简称直接查找并打开唯一匹配的书；有多个候选时只返回候选，不自动打开。",
            parameters = listOf(
                ToolParameterSpec("query", ToolValueType.STRING, required = true, description = "书名、作者或简称"),
            ),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T1,
        ) { args, _ ->
            val query = args.stringArg("query")
            val books = library.find(query)
            when (books.size) {
                0 -> throw AppToolException(
                    "BOOK_NOT_FOUND",
                    "没有找到与“$query”匹配的书",
                )
                1 -> {
                    val book = books.single()
                    AppToolResult(
                        data = mapOf(
                            "bookId" to book.bookId,
                            "title" to book.title,
                            "author" to book.author,
                            "openComplete" to true,
                        ),
                        message = "已打开《${book.title}》",
                        egressTier = EgressTier.T1,
                        uiIntent = UiIntent.OpenBook(book.bookId),
                    )
                }
                else -> AppToolResult(
                    data = mapOf("books" to books.map { it.toMap() }),
                    message = "找到多个候选，请让用户选择",
                    egressTier = EgressTier.T1,
                )
            }
        },
        AppToolDefinition(
            name = "app.openBook",
            description = "按本地 bookId 打开阅读页。",
            parameters = listOf(
                ToolParameterSpec("bookId", ToolValueType.STRING, required = true),
            ),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T1,
        ) { args, _ ->
            val bookId = args.stringArg("bookId")
            val book = library.progress(bookId)
                ?: throw AppToolException(
                    "BOOK_NOT_FOUND",
                    "找不到 bookId=$bookId。请先通过 library.findBooks 或 library.recentBooks 获取真实 bookId，再原样调用。",
                )
            AppToolResult(
                data = mapOf(
                    "bookId" to book.bookId,
                    "title" to book.title,
                ),
                message = "准备打开《${book.title}》",
                egressTier = EgressTier.T1,
                uiIntent = UiIntent.OpenBook(bookId),
            )
        },
        AppToolDefinition(
            name = "app.openKnowledge",
            description = "打开知识库中心，或打开指定书的知识库详情。",
            parameters = listOf(
                ToolParameterSpec("bookId", ToolValueType.STRING),
            ),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T1,
        ) { args, _ ->
            AppToolResult(
                message = "准备打开知识库",
                egressTier = EgressTier.T1,
                uiIntent = UiIntent.OpenKnowledge(args.optionalStringArg("bookId")),
            )
        },
        AppToolDefinition(
            name = "app.openSettings",
            description = "打开设置页。",
            parameters = listOf(
                ToolParameterSpec("section", ToolValueType.STRING),
            ),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T0,
        ) { args, _ ->
            AppToolResult(
                message = "准备打开设置",
                egressTier = EgressTier.T0,
                uiIntent = UiIntent.OpenSettings(args.optionalStringArg("section")),
            )
        },
    )
}
