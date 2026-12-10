package com.booknext.app.ai

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 默认跳过。只读取真实 API 配置和书籍正文，运行指定章节后写评测 JSON，
 * 不调用 KnowledgeV2Writer，因此不会覆盖正式知识库。
 *
 * adb shell am instrument -w \
 *   -e knowledgeEval 1 \
 *   -e chapters 6,9,12,15,26,31,42,48,50,52 \
 *   com.booknext.app.test/androidx.test.runner.AndroidJUnitRunner
 */
@RunWith(AndroidJUnit4::class)
class KnowledgeQualityEvaluationInstrumentedTest {
    @Test
    fun extractSelectedSectionsWithConfiguredKnowledgeModel() {
        runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("knowledgeEval") == "1")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val entry = EntryPointAccessors.fromApplication(context, KnowledgeEvaluationEntryPoint::class.java)
        val book = entry.books().getById(BOOK_ID)
            ?: error("评测书籍不存在：$BOOK_ID")
        val chapters = entry.content().load(BOOK_ID).associateBy { it.index }
        val requested = args.getString("chapters")
            .orEmpty()
            .split(',')
            .mapNotNull(String::trim)
            .filter(String::isNotBlank)
            .map(String::toInt)
            .ifEmpty { DEFAULT_CHAPTERS }
        val missing = requested.filter { it !in chapters }
        assertTrue("正文缺少评测章节：$missing", missing.isEmpty())

        val selection = entry.settings().modelSelection(AiSurface.KNOWLEDGE)
        assertTrue("知识库评测必须使用已配置的在线模型", selection.source == AiSource.CLOUD)
        val generator = entry.engine().knowledge(
            selection = selection,
            feature = ChapterExtractor.FEATURE,
            bookKey = BOOK_ID,
        )
        val outputDir = File(context.getExternalFilesDir(null), "knowledge-eval").apply { mkdirs() }
        val output = File(outputDir, "knowledge-eval-v7-${System.currentTimeMillis()}.json")
        val root = JSONObject()
            .put("bookId", BOOK_ID)
            .put("title", book.title)
            .put("author", book.author)
            .put("model", generator.label)
            .put("selection", selection.key)
            .put("promptVersion", KnowledgeChunkPrompts.PROMPT_VERSION)
            .put("schemaVersion", KnowledgeChunkPrompts.SCHEMA_VERSION)
        val results = JSONArray()
        root.put("chapters", results)

        requested.forEach { index ->
            val chapter = chapters.getValue(index)
            Log.i(TAG, "开始评测章节 $index ${chapter.title}")
            val startedAt = System.currentTimeMillis()
            val result = runCatching {
                KnowledgeChunkExtractor.extract(
                    generator = generator,
                    title = book.title,
                    author = book.author,
                    chapters = listOf(chapter),
                    includeBlockSummary = false,
                    forceEvents = true,
                )
            }
            val row = JSONObject()
                .put("chapterIndex", index)
                .put("title", chapter.title)
                .put("sourceChars", chapter.text.length)
                .put("durationMs", System.currentTimeMillis() - startedAt)
            result.onSuccess { value ->
                val draft = value.draft?.chapters?.firstOrNull { it.chapterIndex == index }
                var finalEvents = draft?.events.orEmpty()
                var resultCategory = value.resultCategory
                var failed = value.failed
                var failedChapterIds = value.failedChapterIds
                var failureType = value.failureType
                var refinementInfo: JSONObject? = null
                if (value.failureType == KnowledgeCallFailure.EVENT_OVERDENSE && finalEvents.size > 16) {
                    val density = KnowledgeEventDensityPolicy.evaluate(chapter.text.length, finalEvents.size)
                    val refined = KnowledgeEventRefiner.refine(
                        generator = generator,
                        bookTitle = book.title,
                        chapter = chapter,
                        chapterSummary = draft?.summary.orEmpty(),
                        candidates = finalEvents,
                        softMax = density.softMax,
                        attempt = 1,
                    )
                    refinementInfo = JSONObject()
                        .put("rawEventCount", finalEvents.size)
                        .put("failed", refined.failed)
                        .put("finishReason", refined.finishReason)
                        .put("error", refined.errorMessage)
                    if (!refined.failed) {
                        finalEvents = if (refined.confirmedEmpty) emptyList() else refined.events
                        resultCategory = "success_with_refinement"
                        failed = false
                        failedChapterIds = emptySet()
                        failureType = KnowledgeCallFailure.NONE
                    }
                }
                val events = JSONArray()
                finalEvents.forEach { event ->
                    events.put(
                        JSONObject()
                            .put("text", event.text)
                            .put("evidence", event.quote)
                            .put("participants", JSONArray(event.participants))
                            .put("eventType", event.eventType)
                            .put("importance", event.importance),
                    )
                }
                val items = JSONArray()
                draft?.items.orEmpty().forEach { item ->
                    items.put(
                        JSONObject()
                            .put("name", item.name)
                            .put("note", item.note),
                    )
                }
                row.put("resultCategory", resultCategory)
                row.put("failureType", failureType.name)
                row.put("finishReason", value.finishReason)
                row.put("failed", failed)
                row.put("failedChapterIds", JSONArray(failedChapterIds.sorted()))
                row.put("error", value.errorMessage)
                row.put("refinement", refinementInfo)
                row.put("events", events)
                row.put("items", items)
                row.put("eventCount", events.length())
                row.put("itemCount", items.length())
            }.onFailure { error ->
                row.put("exception", error.stackTraceToString())
            }
            results.put(row)
            output.writeText(root.toString(2), Charsets.UTF_8)
            Log.i(
                TAG,
                "完成章节 $index category=${row.optString("resultCategory")} " +
                    "events=${row.optInt("eventCount")} items=${row.optInt("itemCount")}",
            )
        }
        Log.i(TAG, "评测结果：${output.absolutePath}")
        }
    }

    private companion object {
        const val TAG = "KnowledgeQualityEval"
        const val BOOK_ID = "local_2442b7329a54b4ae"
        val DEFAULT_CHAPTERS = listOf(6, 9, 12, 15, 26, 31, 42, 48, 50, 52)
    }
}
