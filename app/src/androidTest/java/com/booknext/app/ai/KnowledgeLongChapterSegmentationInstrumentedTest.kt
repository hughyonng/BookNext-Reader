package com.booknext.app.ai

import android.content.Context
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

/** 《天龙八部》超长章节压力评测。默认跳过，只读正文并写 JSON，不写正式知识库。 */
@RunWith(AndroidJUnit4::class)
class KnowledgeLongChapterSegmentationInstrumentedTest {
    @Test
    fun extractLongChaptersWithSegmentMerge() {
        runBlocking {
            val args = InstrumentationRegistry.getArguments()
            assumeTrue(args.getString("knowledgeLongEval") == "1")
            val context = ApplicationProvider.getApplicationContext<Context>()
            val entry = EntryPointAccessors.fromApplication(context, KnowledgeEvaluationEntryPoint::class.java)
            val book = entry.books().getById(BOOK_ID) ?: error("评测书籍不存在：$BOOK_ID")
            val chapters = entry.content().load(BOOK_ID).associateBy { it.index }
            val requested = args.getString("chapters")
                .orEmpty()
                .split(',')
                .mapNotNull(String::trim)
                .filter(String::isNotBlank)
                .map(String::toInt)
                .ifEmpty { DEFAULT_CHAPTERS }
            assertTrue("正文缺少评测章节", requested.all(chapters::containsKey))

            val providerOverride = args.getString("provider").orEmpty().trim()
            val selection = if (providerOverride.isBlank()) {
                entry.settings().modelSelection(AiSurface.KNOWLEDGE)
            } else {
                entry.settings().onlineModelOptions()
                    .firstOrNull { it.selection.providerId == providerOverride }
                    ?.takeIf { it.available }
                    ?.selection
                    ?: error("在线服务不可用：$providerOverride")
            }
            val generator = entry.engine().knowledge(
                selection = selection,
                feature = ChapterExtractor.FEATURE,
                bookKey = BOOK_ID,
            )
            val outputDir = File(context.getExternalFilesDir(null), "knowledge-long-eval").apply { mkdirs() }
            val output = File(
                outputDir,
                "knowledge-long-${selection.providerId}-${System.currentTimeMillis()}.json",
            )
            val root = JSONObject()
                .put("bookId", BOOK_ID)
                .put("title", book.title)
                .put("model", generator.label)
                .put("promptVersion", KnowledgeChunkPrompts.PROMPT_VERSION)
            val rows = JSONArray()
            root.put("chapters", rows)

            requested.forEach { index ->
                val chapter = chapters.getValue(index)
                val plan = KnowledgeChapterSegmenter.plan(chapter, generator)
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
                    .put("segmentChars", KnowledgeChapterSegmenter.segmentChars(generator))
                    .put("segmentCount", plan.segments.size)
                    .put("durationMs", System.currentTimeMillis() - startedAt)
                result.onSuccess { value ->
                    val draft = value.draft?.chapters?.firstOrNull { it.chapterIndex == index }
                    row.put("resultCategory", value.resultCategory)
                    row.put("failureType", value.failureType.name)
                    row.put("failed", value.failed)
                    row.put("finishReason", value.finishReason)
                    row.put("error", value.errorMessage)
                    row.put("eventCount", draft?.events?.size ?: 0)
                    row.put("characterCount", draft?.characters?.size ?: 0)
                    row.put("itemCount", draft?.items?.size ?: 0)
                    row.put("eventsConfirmedEmpty", draft?.eventsConfirmedEmpty == true)
                    row.put("haveEventsMarker", value.raw.contains("<EVENT", ignoreCase = true))
                }.onFailure { error ->
                    row.put("exception", error.stackTraceToString())
                }
                rows.put(row)
                output.writeText(root.toString(2), Charsets.UTF_8)
            }
            root.put(
                "summary",
                JSONObject()
                    .put("chapters", rows.length())
                    .put(
                        "failed",
                        (0 until rows.length()).count { rows.getJSONObject(it).optBoolean("failed") },
                    ),
            )
            output.writeText(root.toString(2), Charsets.UTF_8)
            android.util.Log.i(TAG, "长章评测结果：${output.absolutePath}")
        }
    }

    private companion object {
        const val TAG = "KnowledgeLongChapterEval"
        const val BOOK_ID = "local_e835943480fb5c8e"
        val DEFAULT_CHAPTERS = listOf(5, 10, 19, 26, 30)
    }
}
