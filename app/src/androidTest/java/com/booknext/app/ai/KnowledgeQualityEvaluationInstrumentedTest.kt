package com.booknext.app.ai

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import kotlinx.coroutines.delay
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
 *   -e provider siliconflow \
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
        val requestedBookId = args.getString("bookId").orEmpty().trim().ifBlank { DEFAULT_BOOK_ID }
        val goldenAsset = args.getString("golden").orEmpty().trim().ifBlank { DEFAULT_GOLDEN_ASSET }
        val golden = loadGoldenDataset(goldenAsset)
        assertTrue(
            "金标书籍与请求书籍不一致：${golden.bookId} / $requestedBookId",
            golden.bookId.isBlank() || golden.bookId == requestedBookId,
        )
        val book = entry.books().getById(requestedBookId)
            ?: error("评测书籍不存在：$requestedBookId")
        val chapters = entry.content().load(requestedBookId).associateBy { it.index }
        val goldenChapters = golden.chapters
        val goldenByChapter = goldenChapters.associateBy { it.chapterIndex }
        val requested = args.getString("chapters")
            .orEmpty()
            .split(',')
            .mapNotNull(String::trim)
            .filter(String::isNotBlank)
            .map(String::toInt)
            .ifEmpty { goldenChapters.map { it.chapterIndex } }
        val missing = requested.filter { it !in chapters }
        assertTrue("正文缺少评测章节：$missing", missing.isEmpty())

        val providerOverride = args.getString("provider").orEmpty().trim()
        val selection = if (providerOverride.isBlank()) {
            entry.settings().modelSelection(AiSurface.KNOWLEDGE)
        } else {
            val option = entry.settings().onlineModelOptions()
                .firstOrNull { it.selection.providerId == providerOverride }
                ?: error("找不到在线服务：$providerOverride")
            assertTrue("$providerOverride 不可用：${option.unavailableReason}", option.available)
            option.selection.copy(
                model = args.getString("model").orEmpty().trim().ifBlank { option.selection.model },
            )
        }
        assertTrue("知识库评测必须使用已配置的在线模型", selection.source == AiSource.CLOUD)
        assertTrue("评测模型当前不可用：${selection.key}", entry.engine().usable(selection))
        val generator = entry.engine().knowledge(
            selection = selection,
            feature = ChapterExtractor.FEATURE,
            bookKey = requestedBookId,
        )
        val buildMode = args.getString("mode")
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?.let(KnowledgeBuildMode::parse)
            ?: entry.settings().knowledgeBuildMode()
        val narrator = runCatching {
            KnowledgeNarratorProbe.detect(
                generator = generator,
                title = book.title,
                author = book.author,
                chapters = requested.take(3).map(chapters::getValue),
            )
        }.getOrNull()
        val outputDir = File(context.getExternalFilesDir(null), "knowledge-eval").apply { mkdirs() }
        val output = File(
            outputDir,
            "knowledge-eval-${golden.version}-${selection.providerId}-${buildMode.key}-${System.currentTimeMillis()}.json",
        )
        val root = JSONObject()
            .put("bookId", requestedBookId)
            .put("title", book.title)
            .put("author", book.author)
            .put("model", generator.label)
            .put("selection", selection.key)
            .put("promptVersion", KnowledgeChunkPrompts.PROMPT_VERSION)
            .put("localPromptVersion", KnowledgeLocalPass.PROMPT_VERSION)
            .put("schemaVersion", KnowledgeChunkPrompts.SCHEMA_VERSION)
            .put("goldenVersion", golden.version)
            .put("goldenAsset", goldenAsset)
            .put("providerOverride", providerOverride)
            .put("buildMode", buildMode.key)
            .put(
                "narrator",
                narrator?.let {
                    JSONObject()
                        .put("name", it.name)
                        .put("chapterIndex", it.chapterIndex)
                        .put("evidence", it.evidence)
                },
            )
        val results = JSONArray()
        root.put("chapters", results)
        val evaluated = LinkedHashMap<Int, KnowledgeGoldenEvaluation.ExtractedChapter>()
        val requestedGolden = ArrayList<KnowledgeGoldenEvaluation.GoldenChapter>()

        requested.forEach { index ->
            val chapter = chapters.getValue(index)
            Log.i(TAG, "开始评测章节 $index ${chapter.title}")
            val startedAt = System.currentTimeMillis()
            val result = runCatching {
                extractChapterForEvaluation(
                    generator = generator,
                    buildMode = buildMode,
                    title = book.title,
                    author = book.author,
                    chapter = chapter,
                )
            }
            val row = JSONObject()
                .put("chapterIndex", index)
                .put("title", chapter.title)
                .put("sourceChars", chapter.text.length)
                .put("durationMs", System.currentTimeMillis() - startedAt)
            result.onSuccess { value ->
                val draft = value.draft
                val finalEvents = draft?.events.orEmpty()
                val resultCategory = value.resultCategory
                val failed = value.failed
                val failedChapterIds = value.failedChapterIds
                val failureType = value.failureType
                val refinementInfo = value.refinement
                val resolvedParticipants = finalEvents.map { event ->
                    EventParticipantResolver.resolve(
                        event = event,
                        characters = draft?.characters.orEmpty(),
                        narrator = narrator,
                    ).names
                }
                val events = JSONArray()
                finalEvents.forEachIndexed { eventIndex, event ->
                    events.put(
                        JSONObject()
                            .put("text", event.text)
                            .put("evidence", event.quote)
                            .put("modelParticipants", JSONArray(event.participants))
                            .put("participants", JSONArray(resolvedParticipants[eventIndex]))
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
                val quality = ItemQualityPolicy.filter(draft?.items.orEmpty(), finalEvents)
                val acceptedNames = quality.kept.mapTo(HashSet()) { it.name }
                val itemDecisions = JSONArray()
                quality.decisions.forEach { decision ->
                    itemDecisions.put(
                        JSONObject()
                            .put("name", decision.item.name)
                            .put("itemClass", decision.itemClass.name)
                            .put("importance", decision.importance.name)
                            .put("accepted", decision.accepted)
                            .put("eventBound", decision.eventBound)
                            .put("reason", decision.reason),
                    )
                }
                val extractedEvents = finalEvents.mapIndexed { eventIndex, event ->
                    KnowledgeGoldenEvaluation.ExtractedEvent(
                        index = eventIndex,
                        text = event.text,
                        evidence = event.quote,
                        participants = resolvedParticipants[eventIndex],
                        eventType = event.eventType,
                    )
                }
                val characters = JSONArray()
                draft?.characters.orEmpty().forEach { character ->
                    characters.put(
                        JSONObject()
                            .put("name", character.name)
                            .put("aliases", JSONArray(character.aliases))
                            .put("note", character.note),
                    )
                }
                narrator?.let {
                    characters.put(
                        JSONObject()
                            .put("name", it.name)
                            .put("aliases", JSONArray(listOf("我", "俺", "咱")))
                            .put("note", "全书第一人称叙述者探测"),
                    )
                }
                val extractedChapter = KnowledgeGoldenEvaluation.ExtractedChapter(
                    chapterIndex = index,
                    events = extractedEvents,
                    items = draft?.items.orEmpty().map { item ->
                        KnowledgeGoldenEvaluation.ExtractedItem(
                            name = item.name,
                            accepted = item.name in acceptedNames,
                        )
                    },
                )
                row.put("resultCategory", resultCategory)
                row.put("failureType", failureType.name)
                row.put("finishReason", value.finishReason)
                row.put("failed", failed)
                row.put("failedChapterIds", JSONArray(failedChapterIds.sorted()))
                row.put("error", value.errorMessage)
                row.put("refinement", refinementInfo)
                row.put("passes", value.passes)
                row.put("events", events)
                row.put("characters", characters)
                row.put("items", items)
                row.put("itemDecisions", itemDecisions)
                row.put(
                    "acceptedItems",
                    JSONArray(quality.kept.map { it.name }),
                )
                row.put("eventCount", events.length())
                row.put("itemCount", items.length())
                row.put("acceptedItemCount", quality.kept.size)
                goldenByChapter[index]?.let { golden ->
                    evaluated[index] = extractedChapter
                    requestedGolden += golden
                    row.put(
                        "evaluation",
                        reportToJson(
                            KnowledgeGoldenEvaluation.evaluate(
                                goldenChapters = listOf(golden),
                                extractedByChapter = mapOf(index to extractedChapter),
                            ),
                        ),
                    )
                }
            }.onFailure { error ->
                row.put("exception", error.stackTraceToString())
                goldenByChapter[index]?.let { golden ->
                    evaluated[index] = KnowledgeGoldenEvaluation.ExtractedChapter(
                        chapterIndex = index,
                        events = emptyList(),
                    )
                    requestedGolden += golden
                    row.put(
                        "evaluation",
                        reportToJson(
                            KnowledgeGoldenEvaluation.evaluate(
                                goldenChapters = listOf(golden),
                                extractedByChapter = mapOf(index to evaluated.getValue(index)),
                            ),
                        ),
                    )
                }
            }
            results.put(row)
            output.writeText(root.toString(2), Charsets.UTF_8)
            Log.i(
                TAG,
                "完成章节 $index category=${row.optString("resultCategory")} " +
                    "events=${row.optInt("eventCount")} items=${row.optInt("itemCount")}",
            )
        }
        if (requestedGolden.isNotEmpty()) {
            root.put(
                "evaluation",
                reportToJson(
                    KnowledgeGoldenEvaluation.evaluate(
                        goldenChapters = requestedGolden,
                        extractedByChapter = evaluated,
                    ),
                ),
            )
        }
        output.writeText(root.toString(2), Charsets.UTF_8)
        Log.i(TAG, "评测结果：${output.absolutePath}")
        }
    }

    private fun loadGoldenDataset(asset: String): GoldenDataset {
        val context = InstrumentationRegistry.getInstrumentation().context
        val root = context.assets.open(asset).bufferedReader(Charsets.UTF_8).use { reader ->
            JSONObject(reader.readText())
        }
        val chapters = root.getJSONArray("chapters")
        val parsedChapters = buildList(chapters.length()) {
            for (chapterPosition in 0 until chapters.length()) {
                val chapter = chapters.getJSONObject(chapterPosition)
                val events = chapter.getJSONArray("events")
                val items = chapter.getJSONArray("items")
                add(
                    KnowledgeGoldenEvaluation.GoldenChapter(
                        chapterIndex = chapter.getInt("chapterIndex"),
                        title = chapter.getString("title"),
                        events = buildList(events.length()) {
                            for (eventPosition in 0 until events.length()) {
                                val event = events.getJSONObject(eventPosition)
                                add(
                                    KnowledgeGoldenEvaluation.GoldenEvent(
                                        id = event.getString("id"),
                                        importance = KnowledgeGoldenEvaluation.EventImportance.valueOf(
                                            event.getString("importance"),
                                        ),
                                        summary = event.getString("summary"),
                                        evidenceAnchors = event.getJSONArray("evidenceAnchors").stringList(),
                                        matchTerms = event.optJSONArray("matchTerms").stringList(),
                                        participantGroups = event.optJSONArray("participantGroups")
                                            .participantGroups(),
                                    ),
                                )
                            }
                        },
                        items = buildList(items.length()) {
                            for (itemPosition in 0 until items.length()) {
                                val item = items.getJSONObject(itemPosition)
                                add(
                                    KnowledgeGoldenEvaluation.GoldenItem(
                                        id = item.getString("id"),
                                        importance = KnowledgeGoldenEvaluation.ItemImportance.valueOf(
                                            item.getString("importance"),
                                        ),
                                        name = item.getString("name"),
                                        aliases = item.optJSONArray("aliases").stringList().toSet(),
                                    ),
                                )
                            }
                        },
                    ),
                )
            }
        }
        return GoldenDataset(
            version = root.getString("version"),
            bookId = root.optString("bookId"),
            chapters = parsedChapters,
        )
    }

    private suspend fun extractChapterForEvaluation(
        generator: TextGenerator,
        buildMode: KnowledgeBuildMode,
        title: String,
        author: String,
        chapter: BookChapter,
    ): ChapterEvaluationExtraction = if (buildMode.usesMultiPass(generator.isLocal)) {
        extractChapterInSpeedMode(generator, title, author, chapter)
    } else {
        extractChapterInEfficiencyMode(generator, title, author, chapter)
    }

    private suspend fun extractChapterInEfficiencyMode(
        generator: TextGenerator,
        title: String,
        author: String,
        chapter: BookChapter,
    ): ChapterEvaluationExtraction {
        val value = KnowledgeChunkExtractor.extract(
            generator = generator,
            title = title,
            author = author,
            chapters = listOf(chapter),
            includeBlockSummary = false,
            forceEvents = true,
        )
        val confirmed = recoverPendingEvents(
            generator = generator,
            title = title,
            author = author,
            chapter = chapter,
            attempt = 1,
            result = value,
        )
        var draft = confirmed.draft?.chapters?.firstOrNull { it.chapterIndex == chapter.index }
        var failed = confirmed.failed
        var resultCategory = confirmed.resultCategory
        var failedChapterIds = confirmed.failedChapterIds
        var failureType = confirmed.failureType
        var refinementInfo: JSONObject? = null
        if (confirmed.failureType == KnowledgeCallFailure.EVENT_OVERDENSE && draft.events().size > 16) {
            val refined = refineChapterEvents(generator, title, chapter, draft, draft.events())
            refinementInfo = refined.json
            if (!refined.failed) {
                draft = draft?.copy(events = refined.events)
                resultCategory = "success_with_refinement"
                failed = false
                failedChapterIds = emptySet()
                failureType = KnowledgeCallFailure.NONE
            }
        }
        return ChapterEvaluationExtraction(
            draft = draft,
            failed = failed,
            resultCategory = resultCategory,
            failureType = failureType,
            failedChapterIds = failedChapterIds,
            finishReason = confirmed.finishReason,
            errorMessage = confirmed.errorMessage,
            refinement = refinementInfo,
            passes = JSONArray(),
        )
    }

    private suspend fun extractChapterInSpeedMode(
        generator: TextGenerator,
        title: String,
        author: String,
        chapter: BookChapter,
    ): ChapterEvaluationExtraction {
        val drafts = ArrayList<KnowledgeChapterDraft>()
        val passes = JSONArray()
        var failed = false
        var firstFailureType = KnowledgeCallFailure.NONE
        var firstError: String? = null
        var failedChapterIds = emptySet<Int>()
        var lastFinishReason: String? = null
        var knownCharacters = emptyList<String>()
        KnowledgeLocalPass.ordered().forEach { pass ->
            val completed = extractPassWithRetry(
                generator = generator,
                title = title,
                author = author,
                chapter = chapter,
                pass = pass,
                knownCharacters = knownCharacters,
            )
            val value = completed.result
            val draft = value.draft?.chapters?.firstOrNull { it.chapterIndex == chapter.index }
            if (draft != null) {
                drafts += draft
                knownCharacters = (knownCharacters + draft.characters.map { it.name }).distinct()
            }
            passes.put(
                JSONObject()
                    .put("index", pass.index)
                    .put("label", pass.label)
                    .put("resultCategory", value.resultCategory)
                    .put("failed", value.failed)
                    .put("failureType", value.failureType.name)
                    .put("finishReason", value.finishReason)
                    .put("error", value.errorMessage)
                    .put("attempts", completed.attempts),
            )
            failedChapterIds = failedChapterIds + value.failedChapterIds
            lastFinishReason = value.finishReason
            if (value.failed && value.failureType != KnowledgeCallFailure.EVENT_OVERDENSE) {
                failed = true
                if (firstFailureType == KnowledgeCallFailure.NONE) {
                    firstFailureType = value.failureType
                    firstError = value.errorMessage
                }
            }
        }
        var draft = if (drafts.isEmpty()) null else KnowledgeLocalPassMerger.merge(drafts)
        var refinementInfo: JSONObject? = null
        if (!failed && draft.events().size > 16) {
            val refined = refineChapterEvents(generator, title, chapter, draft, draft.events())
            refinementInfo = refined.json
            if (refined.failed) {
                failed = true
                firstFailureType = KnowledgeCallFailure.EVENT_UNDER_EXTRACTED
                firstError = refined.error
            } else {
                draft = draft?.copy(events = refined.events)
            }
        }
        return ChapterEvaluationExtraction(
            draft = draft,
            failed = failed,
            resultCategory = when {
                failed -> "speed_pass_failed"
                refinementInfo != null -> "success_speed_3pass_with_refinement"
                else -> "success_speed_3pass"
            },
            failureType = if (failed) firstFailureType else KnowledgeCallFailure.NONE,
            failedChapterIds = if (failed) failedChapterIds.ifEmpty { setOf(chapter.index) } else emptySet(),
            finishReason = lastFinishReason,
            errorMessage = if (failed) firstError else null,
            refinement = refinementInfo,
            passes = passes,
        )
    }

    private suspend fun extractPassWithRetry(
        generator: TextGenerator,
        title: String,
        author: String,
        chapter: BookChapter,
        pass: KnowledgeLocalPass,
        knownCharacters: List<String>,
    ): RetriedPassResult {
        var attempt = 1
        while (true) {
            val extracted = KnowledgeChunkExtractor.extract(
                generator = generator,
                title = title,
                author = author,
                chapters = listOf(chapter),
                includeBlockSummary = false,
                attempt = attempt,
                forceEvents = true,
                localPass = pass,
                knownCharacters = knownCharacters,
            )
            val result = recoverPendingEvents(
                generator = generator,
                title = title,
                author = author,
                chapter = chapter,
                attempt = attempt,
                result = extracted,
            )
            if (!result.failed) return RetriedPassResult(result, attempt)
            val action = KnowledgeRetryPolicy.action(
                failure = result.failureType,
                attempt = attempt,
                hasFailedChapters = true,
            )
            val retryable = action == KnowledgeFailureAction.RETRY_SAME_BATCH ||
                action == KnowledgeFailureAction.RETRY_FAILED_CHAPTERS
            if (!retryable || attempt >= KnowledgeRetryPolicy.MAX_CHAPTER_ATTEMPTS) {
                return RetriedPassResult(result, attempt)
            }
            delay(KnowledgeRetryPolicy.retryDelayMs(attempt, result.failureType))
            attempt++
        }
    }

    private suspend fun recoverPendingEvents(
        generator: TextGenerator,
        title: String,
        author: String,
        chapter: BookChapter,
        attempt: Int,
        result: KnowledgeChunkExtractor.Result,
    ): KnowledgeChunkExtractor.Result {
        val eventPartial = result.eventStates[chapter.index] == KnowledgeExtractionCompletion.PARTIAL
        val chapterPartial = result.chapterStates[chapter.index]?.status == KnowledgeExtractionCompletion.PARTIAL
        if (!result.failed || !eventPartial || !chapterPartial) return result
        val presence = runCatching {
            KnowledgeChunkExtractor.confirmEventPresence(
                generator = generator,
                title = title,
                author = author,
                chapter = chapter,
                attempt = attempt,
            )
        }.getOrNull() ?: return result
        return when (presence.status) {
            KnowledgeChunkExtractor.EventPresence.NONE ->
                KnowledgeEventConfirmationPolicy.applyNoEvents(result, chapter.index)
            KnowledgeChunkExtractor.EventPresence.PRESENT -> {
                val candidates = runCatching {
                    KnowledgeChunkExtractor.extractEventCandidates(
                        generator = generator,
                        title = title,
                        author = author,
                        chapter = chapter,
                        attempt = attempt,
                    )
                }.getOrNull() ?: return result
                when {
                    candidates.events.isNotEmpty() ->
                        KnowledgeEventConfirmationPolicy.applyEvents(result, chapter.index, candidates.events)
                    candidates.confirmedEmpty ->
                        KnowledgeEventConfirmationPolicy.applyNoEvents(result, chapter.index)
                    else -> result
                }
            }
            KnowledgeChunkExtractor.EventPresence.UNKNOWN -> result
        }
    }

    private suspend fun refineChapterEvents(
        generator: TextGenerator,
        title: String,
        chapter: BookChapter,
        draft: KnowledgeChapterDraft?,
        events: List<KnowledgeEvidenceCandidate>,
    ): RefinedEvents {
        val density = KnowledgeEventDensityPolicy.evaluate(chapter.text.length, events.size)
        val refined = KnowledgeEventRefiner.refine(
            generator = generator,
            bookTitle = title,
            chapter = chapter,
            chapterSummary = draft?.summary.orEmpty(),
            candidates = events,
            softMax = density.softMax,
            attempt = 1,
        )
        return RefinedEvents(
            events = if (refined.confirmedEmpty) emptyList() else refined.events,
            failed = refined.failed,
            error = refined.errorMessage,
            json = JSONObject()
                .put("rawEventCount", events.size)
                .put("failed", refined.failed)
                .put("finishReason", refined.finishReason)
                .put("error", refined.errorMessage),
        )
    }

    private fun KnowledgeChapterDraft?.events(): List<KnowledgeEvidenceCandidate> =
        this?.events.orEmpty()

    private data class ChapterEvaluationExtraction(
        val draft: KnowledgeChapterDraft?,
        val failed: Boolean,
        val resultCategory: String,
        val failureType: KnowledgeCallFailure,
        val failedChapterIds: Set<Int>,
        val finishReason: String?,
        val errorMessage: String?,
        val refinement: JSONObject?,
        val passes: JSONArray,
    )

    private data class RefinedEvents(
        val events: List<KnowledgeEvidenceCandidate>,
        val failed: Boolean,
        val error: String?,
        val json: JSONObject,
    )

    private data class RetriedPassResult(
        val result: KnowledgeChunkExtractor.Result,
        val attempts: Int,
    )

    private data class GoldenDataset(
        val version: String,
        val bookId: String,
        val chapters: List<KnowledgeGoldenEvaluation.GoldenChapter>,
    )

    private fun reportToJson(report: KnowledgeGoldenEvaluation.Report): JSONObject {
        val chapters = JSONArray()
        report.chapters.forEach { chapter ->
            val matches = JSONArray()
            chapter.matches.forEach { match ->
                matches.put(
                    JSONObject()
                        .put("extractedIndex", match.extractedIndex)
                        .put("goldenEventId", match.goldenEventId)
                        .put("importance", match.importance.name)
                        .put("participantsComplete", match.participantsComplete),
                )
            }
            val itemMatches = JSONArray()
            chapter.itemMatches.forEach { match ->
                itemMatches.put(
                    JSONObject()
                        .put("extractedName", match.extractedName)
                        .put("goldenItemId", match.goldenItemId),
                )
            }
            val unmatchedEvents = JSONArray()
            chapter.unmatchedExtractedEvents.forEach { event ->
                unmatchedEvents.put(
                    JSONObject()
                        .put("index", event.index)
                        .put("text", event.text)
                        .put("evidence", event.evidence)
                        .put("participants", JSONArray(event.participants)),
                )
            }
            chapters.put(
                JSONObject()
                    .put("chapterIndex", chapter.chapterIndex)
                    .put("extractedEvents", chapter.extractedEvents)
                    .put("acceptedEvents", chapter.acceptedEvents)
                    .put("expectedCoreEvents", chapter.expectedCoreEvents)
                    .put("matchedCoreEvents", chapter.matchedCoreEvents)
                    .put("expectedSceneEvents", chapter.expectedSceneEvents)
                    .put("matchedSceneEvents", chapter.matchedSceneEvents)
                    .put("coreRecall", chapter.coreRecall)
                    .put("corePrecision", chapter.corePrecision)
                    .put("coreF1", chapter.coreF1)
                    .put("eventAcceptancePrecision", chapter.eventAcceptancePrecision)
                    .put("eventNoiseRate", chapter.eventNoiseRate)
                    .put("microActionCount", chapter.microActionCount)
                    .put("microActionRate", chapter.microActionRate)
                    .put("requiredParticipantAccuracy", chapter.requiredParticipantAccuracy)
                    .put("expectedKeyItems", chapter.expectedKeyItems)
                    .put("matchedKeyItems", chapter.matchedKeyItems)
                    .put("acceptedItems", chapter.acceptedItems)
                    .put("keyItemRecall", chapter.keyItemRecall)
                    .put("keyItemPrecision", chapter.keyItemPrecision)
                    .put("matches", matches)
                    .put("itemMatches", itemMatches)
                    .put("missedCoreEventIds", JSONArray(chapter.missedCoreEventIds))
                    .put("unmatchedExtractedEvents", unmatchedEvents)
                    .put("unmatchedAcceptedItems", JSONArray(chapter.unmatchedAcceptedItems)),
            )
        }
        return JSONObject()
            .put("chapters", chapters)
            .put("extractedEvents", report.extractedEvents)
            .put("acceptedEvents", report.acceptedEvents)
            .put("expectedCoreEvents", report.expectedCoreEvents)
            .put("matchedCoreEvents", report.matchedCoreEvents)
            .put("expectedSceneEvents", report.expectedSceneEvents)
            .put("matchedSceneEvents", report.matchedSceneEvents)
            .put("coreRecall", report.coreRecall)
            .put("corePrecision", report.corePrecision)
            .put("coreF1", report.coreF1)
            .put("eventAcceptancePrecision", report.eventAcceptancePrecision)
            .put("eventNoiseRate", report.eventNoiseRate)
            .put("microActionCount", report.microActionCount)
            .put("microActionRate", report.microActionRate)
            .put("requiredParticipantAccuracy", report.requiredParticipantAccuracy)
            .put("expectedKeyItems", report.expectedKeyItems)
            .put("matchedKeyItems", report.matchedKeyItems)
            .put("acceptedItems", report.acceptedItems)
            .put("keyItemRecall", report.keyItemRecall)
            .put("keyItemPrecision", report.keyItemPrecision)
    }

    private fun JSONArray?.stringList(): List<String> {
        if (this == null) return emptyList()
        return buildList(length()) {
            for (index in 0 until length()) add(getString(index))
        }
    }

    private fun JSONArray?.participantGroups(): List<Set<String>> {
        if (this == null) return emptyList()
        return buildList(length()) {
            for (index in 0 until length()) {
                add(getJSONArray(index).stringList().toSet())
            }
        }
    }

    private companion object {
        const val TAG = "KnowledgeQualityEval"
        const val DEFAULT_BOOK_ID = "local_2442b7329a54b4ae"
        const val DEFAULT_GOLDEN_ASSET = "knowledge-golden/xumao-v1.json"
    }
}
