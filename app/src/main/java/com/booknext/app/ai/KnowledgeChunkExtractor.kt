package com.booknext.app.ai

/**
 * 调用一个已选好的生成器做 V2 分块抽取。这里只负责一次调用、解析和基本校验；
 * 拆分重试、逐章事务写入、实体归并由上层流水线负责。
 */
object KnowledgeChunkExtractor {
    data class Result(
        val draft: KnowledgeChunkDraft?,
        val failed: Boolean,
        val formatMismatch: Boolean = false,
        val errorMessage: String? = null,
        val raw: String = "",
    )

    suspend fun extract(
        generator: TextGenerator,
        title: String,
        author: String,
        chapters: List<BookChapter>,
        includeBlockSummary: Boolean,
    ): Result {
        if (chapters.isEmpty()) return Result(null, failed = true, errorMessage = "没有待抽取章节")
        val complete = generator.complete(
            KnowledgeChunkPrompts.messages(title, author, chapters, includeBlockSummary),
            maxTokens = if (includeBlockSummary) 2400 else 2000,
            temperature = ChapterExtractor.TEMPERATURE,
        )
        if (complete != null) {
            val value = complete.getOrElse { error ->
                return Result(null, failed = true, errorMessage = error.message ?: "模型请求失败")
            }
            if (value.isBlank()) {
                return Result(null, failed = true, errorMessage = "模型返回空内容，未生成任何章节知识")
            }
            return parseResult(value, chapters, includeBlockSummary)
        }
        val raw = StringBuilder()
        var failure: String? = null
        generator.stream(
            KnowledgeChunkPrompts.messages(title, author, chapters, includeBlockSummary),
            maxTokens = if (includeBlockSummary) 2400 else 2000,
            temperature = ChapterExtractor.TEMPERATURE,
        ).collect { chunk ->
            when (chunk) {
                is AiChunk.Text -> raw.append(chunk.text)
                is AiChunk.Failed -> failure = chunk.message
                AiChunk.Done -> Unit
                is AiChunk.Stalled -> Unit
            }
        }
        if (failure != null) {
            return Result(null, failed = true, errorMessage = failure, raw = raw.toString())
        }
        if (raw.isBlank()) {
            return Result(null, failed = true, errorMessage = "模型返回空内容，未生成任何章节知识")
        }
        return parseResult(raw.toString(), chapters, includeBlockSummary)
    }

    private fun parseResult(raw: String, chapters: List<BookChapter>, includeBlockSummary: Boolean): Result {
        val formatMismatch = raw.isNotBlank() && !raw.contains("<CH", ignoreCase = true)
        val draft = KnowledgeChunkPrompts.parse(raw, chapters.map { it.index })
        val evidenceIssues = draft.chapters.flatMap { chapter ->
            val source = chapters.firstOrNull { it.index == chapter.chapterIndex }?.text.orEmpty()
            buildList {
                if (!KnowledgeEvidenceMatcher.verify(source, chapter.summaryEvidence).found) {
                    add("章节 ${chapter.chapterIndex} SUMMARY evidence 不在原文")
                }
                chapter.events.forEach {
                    if (!KnowledgeEvidenceMatcher.verify(source, it.quote).found) add("章节 ${chapter.chapterIndex} EVENT evidence 不在原文")
                }
                (chapter.characters + chapter.places + chapter.factions + chapter.items).forEach {
                    if (!KnowledgeEvidenceMatcher.verify(source, it.evidence).found) add("章节 ${chapter.chapterIndex} ${it.name} evidence 不在原文")
                }
            }
        }
        val issues = draft.issues + evidenceIssues
        return Result(
            draft = draft.copy(issues = issues),
            failed = issues.isNotEmpty() || formatMismatch,
            formatMismatch = formatMismatch,
            errorMessage = (issues + if (formatMismatch) listOf("模型没有返回 V2 分章格式") else emptyList())
                .takeIf { it.isNotEmpty() }?.joinToString("；"),
            raw = raw,
        )
    }
}
