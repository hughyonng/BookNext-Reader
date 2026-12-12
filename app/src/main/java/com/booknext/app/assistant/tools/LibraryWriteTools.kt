package com.booknext.app.assistant.tools

import com.booknext.app.ai.access.EgressTier
import com.booknext.app.ai.access.ToolRisk
import com.booknext.app.assistant.tool.AppToolDefinition
import com.booknext.app.assistant.tool.AppToolException
import com.booknext.app.assistant.tool.AppToolResult
import com.booknext.app.assistant.tool.AppUndoToken
import com.booknext.app.assistant.tool.ToolParameterSpec
import com.booknext.app.assistant.tool.ToolValueType
import com.booknext.app.assistant.tool.booleanArg
import com.booknext.app.assistant.tool.stringArg
import com.booknext.app.data.repository.BookRepository
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LibraryWriteTools @Inject constructor(
    private val books: BookRepository,
) {
    val definitions: List<AppToolDefinition> = listOf(
        AppToolDefinition(
            name = "library.setFavorite",
            description = "设置指定书是否收藏。",
            parameters = listOf(
                ToolParameterSpec("bookId", ToolValueType.STRING, required = true),
                ToolParameterSpec("favorite", ToolValueType.BOOLEAN, required = true),
            ),
            risk = ToolRisk.SAFE_MUTATION,
            egressTier = EgressTier.T1,
            approvalSummary = { args ->
                if (args["favorite"] == true) "是否把这本书加入收藏？" else "是否取消这本书的收藏？"
            },
        ) { args, _ ->
            val bookId = args.stringArg("bookId")
            val favorite = args.booleanArg("favorite")
            val book = books.getById(bookId)
                ?: throw AppToolException("BOOK_NOT_FOUND", "找不到这本书")
            val previous = book.isFavorite
            books.setFavorite(bookId, favorite)
            AppToolResult(
                data = mapOf("bookId" to bookId, "favorite" to favorite),
                message = if (favorite) "已收藏《${book.title}》" else "已取消收藏《${book.title}》",
                egressTier = EgressTier.T1,
                changedState = true,
                undo = AppUndoToken(
                    id = "undo-" + UUID.randomUUID().toString().take(12),
                    label = "撤销收藏修改",
                ) {
                    books.setFavorite(bookId, previous)
                    if (previous) "已恢复收藏《${book.title}》" else "已恢复为未收藏"
                },
            )
        },
        AppToolDefinition(
            name = "library.setCategory",
            description = "修改指定书的分类。",
            parameters = listOf(
                ToolParameterSpec("bookId", ToolValueType.STRING, required = true),
                ToolParameterSpec("category", ToolValueType.STRING, required = true),
            ),
            risk = ToolRisk.SAFE_MUTATION,
            egressTier = EgressTier.T1,
            approvalSummary = { args ->
                "是否把这本书移动到分类「${args["category"] ?: ""}」？"
            },
        ) { args, _ ->
            val bookId = args.stringArg("bookId")
            val category = args.stringArg("category")
            val book = books.getById(bookId)
                ?: throw AppToolException("BOOK_NOT_FOUND", "找不到这本书")
            val previous = book.category
            books.updateCategory(bookId, category)
            AppToolResult(
                data = mapOf("bookId" to bookId, "category" to category),
                message = "已把《${book.title}》移到「$category」",
                egressTier = EgressTier.T1,
                changedState = true,
                undo = AppUndoToken(
                    id = "undo-" + UUID.randomUUID().toString().take(12),
                    label = "撤销分类修改",
                ) {
                    books.updateCategory(bookId, previous)
                    if (previous.isBlank()) "已恢复为未分类" else "已恢复为「$previous」"
                },
            )
        },
    )
}
