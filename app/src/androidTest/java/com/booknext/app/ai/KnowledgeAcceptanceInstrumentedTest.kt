package com.booknext.app.ai

import android.content.ContextWrapper
import android.os.Debug
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.booknext.app.data.repository.KnowledgeAccessScope
import com.booknext.app.data.repository.KnowledgePassageStore
import com.booknext.app.data.repository.KnowledgeFtsMode
import com.booknext.app.data.repository.KnowledgeRetrievalProfiles
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 仅显式传入题集及 SHA-256 才执行。普通测试不读取锁定题，不调用模型，不修改生产索引。 */
@RunWith(AndroidJUnit4::class)
class KnowledgeAcceptanceInstrumentedTest {
    /** 显式核对当前生产库中的可见 evidence 是否能回查到完整章节原文。 */
    @Test
    fun verifyEvidenceAgainstChapters(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("kbAuditEvidence") == "1")
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            ctx.applicationContext,
            KnowledgeEvaluationEntryPoint::class.java,
        )
        var total = 0
        var mismatches = 0
        for (entity in entry.books().observeAll().first()) {
            val chapters = entry.content().load(entity.bookId).associateBy { it.index }
            if (chapters.isEmpty()) continue
            val snapshot = entry.knowledgeRead().snapshot(
                KnowledgeAccessScope(entity.bookId, chapters.keys.max(), includeLowTrust = true),
            )
            var bookTotal = 0
            var bookMismatch = 0
            for (evidence in snapshot.evidence) {
                val chapter = chapters[evidence.chapterIndex]
                val valid = chapter != null &&
                    evidence.charStart >= 0 &&
                    evidence.charEnd <= chapter.text.length &&
                    evidence.charEnd > evidence.charStart &&
                    chapter.text.substring(evidence.charStart.toInt(), evidence.charEnd.toInt()) == evidence.quoteText
                if (!valid) {
                    bookMismatch++
                    Log.e(
                        "BookNextAcceptance",
                        "EVIDENCE_MISMATCH book=${entity.title} id=${evidence.evidenceId} " +
                            "chapter=${evidence.chapterIndex} start=${evidence.charStart} end=${evidence.charEnd}",
                    )
                }
            }
            bookTotal += snapshot.evidence.size
            total += bookTotal
            mismatches += bookMismatch
            Log.i(
                "BookNextAcceptance",
                "EVIDENCE_AUDIT book=${entity.title} total=$bookTotal mismatches=$bookMismatch",
            )
        }
        Log.i("BookNextAcceptance", "EVIDENCE_AUDIT_TOTAL total=$total mismatches=$mismatches")
        check(mismatches == 0) { "有 $mismatches 条可见 evidence 无法回查完整章节" }
    }

    /** 显式重建当前五本书的生产 passage 索引，用于验收前让设备索引达到当前 chunker 版本。 */
    @Test
    fun rebuildPassageIndex(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("kbRebuild") == "1")
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            ctx.applicationContext,
            KnowledgeEvaluationEntryPoint::class.java,
        )
        val store = KnowledgePassageStore(ctx)
        val labels = setOf("活着", "百年孤独", "白夜行", "白鹿原", "天龙八部")
        for (entity in entry.books().observeAll().first()) {
            val label = labels.firstOrNull { entity.title.contains(it) } ?: continue
            val chapters = entry.content().load(entity.bookId)
            val identities = entry.buildStates().identitiesFor(entity.bookId)
            val count = store.indexBook(entity.bookId, chapters, identities)
            Log.i("BookNextAcceptance", "REBUILD book=$label passages=$count chapters=${chapters.size}")
        }
    }

    @Test
    fun passageIndexLifecycle(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("kbLifecycle") == "1")
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            ctx.applicationContext,
            KnowledgeEvaluationEntryPoint::class.java,
        )
        val cacheRoot = File(ctx.cacheDir, "kb-lifecycle-" + System.currentTimeMillis())
        check(cacheRoot.mkdirs()) { "无法创建临时生命周期目录" }
        val tempContext = object : ContextWrapper(ctx) {
            override fun getFilesDir(): File = cacheRoot
        }
        val store = KnowledgePassageStore(tempContext)
        val report = File(ctx.filesDir, "kb-lifecycle-" + System.currentTimeMillis() + ".json")
        val books = entry.books().observeAll().first()
        val labels = linkedSetOf("活着", "百年孤独", "白夜行", "白鹿原", "天龙八部")
        val rows = JSONArray()
        try {
            for (entity in books) {
                val label = labels.firstOrNull { entity.title.contains(it) } ?: continue
                val chapters = entry.content().load(entity.bookId)
                if (chapters.isEmpty()) continue
                val identities = entry.buildStates().identitiesFor(entity.bookId)
                if (identities.isEmpty()) continue
                val queries = lifecycleQueries(label, chapters)

                store.indexBook(entity.bookId, chapters, identities)
                val baselineState = store.indexState(entity.bookId)
                val baselineRanking = lifecycleRanking(store, entity.bookId, queries)
                check(store.indexBook(entity.bookId, chapters, identities) == 0) {
                    "$label 重复索引不是幂等操作"
                }
                val retryState = store.indexState(entity.bookId)
                check(retryState == baselineState) { "$label 重试后索引元数据变化" }

                store.deleteBook(entity.bookId)
                val cleared = store.indexState(entity.bookId)
                check(!cleared.exists && cleared.actualPassageCount == 0 &&
                    cleared.chapterCount == 0 && cleared.sourceCount == 0) {
                    "$label 清空后仍有残留索引"
                }
                store.indexBook(entity.bookId, chapters, identities)
                val rebuiltState = store.indexState(entity.bookId)
                val rebuiltRanking = lifecycleRanking(store, entity.bookId, queries)
                check(rebuiltState == baselineState) { "$label 清空重建后的索引元数据不一致" }
                check(rebuiltRanking == baselineRanking) { "$label 清空重建后的排名不一致" }

                val targetIdentity = identities.firstOrNull { identity ->
                    val chapter = chapters.firstOrNull { it.index == identity.chapterIndex }
                    chapter != null && chapter.text.isNotBlank() &&
                        ChapterSourcePolicy.isKnowledgeIndexable(ChapterSourceClassifier.classify(chapter).kind)
                }
                check(targetIdentity != null) { "$label 找不到可更新的正文章节" }
                val original = chapters.first { it.index == targetIdentity.chapterIndex }
                val updatedText = original.text + "\n第四轮索引一致性检查。"
                val updatedChapters = chapters.map {
                    if (it.index == original.index) it.copy(text = updatedText) else it
                }
                val updatedHash = ChapterIdentityPlanner.run {
                    sha256(normalizeForIdentity(updatedText))
                }
                val updatedIdentities = identities.map {
                    if (it.chapterIndex == original.index) {
                        it.copy(
                            normalizedContentHash = updatedHash,
                            normalizedCharCount = updatedText.length,
                        )
                    } else {
                        it
                    }
                }
                val changedCount = store.indexBook(entity.bookId, updatedChapters, updatedIdentities)
                check(changedCount > 0) { "$label 章节更新后没有增量写入" }
                val incrementalState = store.indexState(entity.bookId)
                val incrementalRanking = lifecycleRanking(store, entity.bookId, queries)

                store.deleteBook(entity.bookId)
                store.indexBook(entity.bookId, updatedChapters, updatedIdentities)
                val fullState = store.indexState(entity.bookId)
                val fullRanking = lifecycleRanking(store, entity.bookId, queries)
                check(fullState == incrementalState) { "$label 增量更新与完整重建元数据不一致" }
                check(fullRanking == incrementalRanking) { "$label 增量更新与完整重建排名不一致" }

                rows.put(
                    JSONObject()
                        .put("book", label)
                        .put("passages", baselineState.actualPassageCount)
                        .put("chapters", baselineState.chapterCount)
                        .put("chunkerVersion", baselineState.chunkerVersion)
                        .put("cleared", !cleared.exists && cleared.actualPassageCount == 0)
                        .put("rebuildEqual", rebuiltState == baselineState && rebuiltRanking == baselineRanking)
                        .put("incrementalPassages", changedCount)
                        .put("incrementalEqual", fullState == incrementalState && fullRanking == incrementalRanking),
                )
                Log.i(
                    "BookNextAcceptance",
                    "LIFECYCLE book=$label passages=${baselineState.actualPassageCount} " +
                        "clear=true rebuild=true incremental=true",
                )
            }
            report.writeText(JSONObject().put("rows", rows).toString(2))
            Log.i("BookNextAcceptance", report.name)
        } finally {
            cacheRoot.deleteRecursively()
        }
    }

    @Test
    fun retrievalStability(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("kbStability") == "1")
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            ctx.applicationContext,
            KnowledgeEvaluationEntryPoint::class.java,
        )
        val service = entry.knowledgePassages()
        val books = entry.books().observeAll().first()
        val labels = linkedSetOf("活着", "百年孤独", "白夜行", "白鹿原", "天龙八部")
        data class StabilityCase(val bookId: String, val bound: Int, val query: String, val spoiler: Boolean)
        val cases = ArrayList<StabilityCase>()
        for (entity in books) {
            val label = labels.firstOrNull { entity.title.contains(it) } ?: continue
            val chapters = entry.content().load(entity.bookId)
            if (chapters.isEmpty()) continue
            val maxChapter = chapters.maxOf { it.index }
            KnowledgeRetrievalGoldenSet.queries.filter { it.bookLabel == label }
                .forEach { query ->
                    cases += StabilityCase(
                        bookId = entity.bookId,
                        bound = query.visibleThrough ?: maxChapter,
                        query = query.query,
                        spoiler = query.expectedChapter == null,
                    )
                }
        }
        check(cases.isNotEmpty()) { "没有可用的稳定性测试题" }
        val sequence = List(100) { cases[it % cases.size] }
        val firstRanks = HashMap<String, List<String>>()
        val timings = ArrayList<Double>()
        val nativeBefore = Debug.getNativeHeapAllocatedSize()
        val pssBefore = Debug.getPss()
        val usedBefore = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
        sequence.distinctBy { Triple(it.bookId, it.bound, it.query) }.forEach { case ->
            val warm = service.searchKnowledgeOnlyDetailed(
                bookId = case.bookId,
                query = case.query,
                maxVisibleChapterIndex = case.bound,
                limit = 8,
                mode = KnowledgeFtsMode.PURE,
            )
            check(!case.spoiler || warm.result.hits.all { it.chapterIndex <= case.bound }) {
                "稳定性预热出现防剧透越界"
            }
        }
        for (case in sequence) {
            val started = System.nanoTime()
            val result = service.searchKnowledgeOnlyDetailed(
                bookId = case.bookId,
                query = case.query,
                maxVisibleChapterIndex = case.bound,
                limit = 8,
                mode = KnowledgeFtsMode.PURE,
            )
            val elapsed = (System.nanoTime() - started) / 1_000_000.0
            timings += elapsed
            val ids = result.ranked?.hits.orEmpty().map { it.passageId }
            val key = "${case.bookId}|${case.bound}|${case.query}"
            val previous = firstRanks.putIfAbsent(key, ids)
            check(previous == null || previous == ids) { "稳定性测试中排名发生变化" }
            check(!case.spoiler || result.result.hits.all { it.chapterIndex <= case.bound }) {
                "稳定性测试出现防剧透越界"
            }
        }
        val sorted = timings.sorted()
        fun percentile(fraction: Double): Double =
            sorted[((sorted.size - 1) * fraction).roundToInt()]
        val pssAfter = Debug.getPss()
        val nativeAfter = Debug.getNativeHeapAllocatedSize()
        val usedAfter = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
        val report = File(ctx.filesDir, "kb-stability-" + System.currentTimeMillis() + ".json")
        report.writeText(
            JSONObject()
                .put("queries", timings.size)
                .put("p50Ms", percentile(0.50))
                .put("p95Ms", percentile(0.95))
                .put("p99Ms", percentile(0.99))
                .put("maxMs", sorted.last())
                .put("avgMs", timings.average())
                .put("pssDeltaKb", pssAfter - pssBefore)
                .put("nativeHeapDeltaBytes", nativeAfter - nativeBefore)
                .put("javaHeapDeltaBytes", usedAfter - usedBefore)
                .put("deterministic", true)
                .toString(2),
        )
        Log.i(
            "BookNextAcceptance",
            "STABILITY queries=100 p50=${percentile(0.50)} p95=${percentile(0.95)} " +
                "p99=${percentile(0.99)} pssDeltaKb=${pssAfter - pssBefore}",
        )
        Log.i("BookNextAcceptance", report.name)
    }

    @Test
    fun passageAcceptance(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val file = args.getString("kbSet").orEmpty()
        assumeTrue(file.isNotEmpty())
        require(Regex("""(candidate|blind|frozen|internal)-(pilot|release)-(dev|locked)\.json""").matches(file))
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val raw = File(ctx.filesDir, file).readText()
        val hash = ChapterIdentityPlanner.sha256(raw)
        require(hash == args.getString("kbSha256")) { "题集指纹不一致" }
        val rows = JSONArray(raw)
        require(rows.length() == if ("pilot" in file) 120 else 160)
        val caseFilter = args.getString("kbCase").orEmpty()
        val entry = EntryPointAccessors.fromApplication(ctx.applicationContext, KnowledgeEvaluationEntryPoint::class.java)
        val service = entry.knowledgePassages()
        val profile = KnowledgeRetrievalProfiles.PRODUCTION
        val report = File(ctx.filesDir, "kb-" + System.currentTimeMillis() + ".jsonl")
        val exportBranchCandidates = args.getString("kbBranchCandidates").orEmpty() == "1"
        val allCases = (0 until rows.length()).map(rows::getJSONObject)
        val filters = caseFilter.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val cases = if (filters.isEmpty()) allCases else allCases.filter { it.getString("id") in filters }
        if (filters.isEmpty()) {
            val perKind = cases.groupingBy { it.getString("category") }.eachCount()
            val expectedCounts = parseExpectedCategoryCounts(args.getString("kbCounts").orEmpty())
            if (expectedCounts.isEmpty()) {
                check(perKind.size == 8 && perKind.values.all { it == rows.length() / 8 })
            } else {
                check(perKind == expectedCounts) {
                    "题型配额不一致: expected=$expectedCounts actual=$perKind"
                }
            }
        } else {
            check(cases.isNotEmpty()) { "kbCase 没有匹配任何题目" }
        }
        report.bufferedWriter().use { out ->
            for ((book, group) in cases.groupBy { it.getString("bookId") }) {
                val chapters = entry.content().load(book).associateBy { it.index }
                val orderedChapters = chapters.values.sortedBy { it.index }
                val chapterNumberIndex = ChapterNumbering.resolve(orderedChapters).indexByNumber
                val ids = entry.buildStates().identitiesFor(book).associateBy { it.chapterIndex }
                val rawHash = chapters.mapValues { ChapterIdentityPlanner.sha256(it.value.text) }
                val corpusHash = ChapterIdentityPlanner.sha256(rawHash.toSortedMap().toString())
                for (row in group) {
                    if (file.startsWith("frozen")) require(row.getBoolean("reviewed"))
                    val bound = row.getInt("visibleThrough")
                    val prompt = row.getString("question")
                    val marks = row.getJSONArray("requiredEvidence")
                    val proof = (0 until marks.length()).map(marks::getJSONObject)
                    for (p in proof) {
                        val ch = p.getInt("chapterIndex")
                        val id = ids.getValue(ch)
                        val text = chapters.getValue(ch).text
                        val quote = p.getString("quote")
                        val span = p.getJSONArray("span")
                        check(ch <= bound && id.stableChapterId == p.getString("stableChapterId") &&
                            id.normalizedContentHash == p.getString("chapterHash") &&
                            text.indexOf(quote) == span.getInt(0) && text.lastIndexOf(quote) == span.getInt(0) &&
                            text.substring(span.getInt(0), span.getInt(1)) == quote) { "金标或版本失效 " + row.getString("id") }
                    }
                    val snapshot = entry.knowledgeRead().snapshot(KnowledgeAccessScope(book, bound, true))
                    for (mode in listOf("FTS", "FTS_ALIAS")) {
                        val ftsMode = if (mode == "FTS") KnowledgeFtsMode.PURE else KnowledgeFtsMode.ALIAS
                        suspend fun search() = service.searchKnowledgeOnlyDetailed(
                            bookId = book,
                            query = prompt,
                            maxVisibleChapterIndex = bound,
                            limit = profile.resultLimit,
                            mode = ftsMode,
                            aliasSnapshot = if (mode == "FTS") null else snapshot,
                            includeBranchCandidates = exportBranchCandidates,
                            chapterNumberIndex = chapterNumberIndex,
                            knowledgeSnapshot = snapshot,
                        )
                        val first = search()
                        val start = System.nanoTime()
                        val outcome = search()
                        val ms = (System.nanoTime() - start) / 1e6
                        val firstIds = first.ranked?.hits.orEmpty().map { it.passageId }
                        val hits = outcome.ranked?.hits.orEmpty()
                        val returned = outcome.result.hits
                        check(firstIds == hits.map { it.passageId }) { "重复查询排名发生变化" }
                        check(returned.map { it.passageId } == hits.take(profile.resultLimit).map { it.passageId }) {
                            "服务层 top8 与共享 FTS 计划不一致 " + row.getString("id")
                        }
                        check(hits.all { hit ->
                            val id = ids[hit.chapterIndex]
                            val chapter = chapters[hit.chapterIndex]
                            hit.bookId == book && hit.chapterIndex <= bound && id?.stableChapterId == hit.stableChapterId &&
                                id.normalizedContentHash == hit.chapterHash && chapter != null &&
                                ChapterSourcePolicy.isKnowledgeIndexable(ChapterSourceClassifier.classify(chapter).kind) &&
                                chapter.text.substring(hit.charStart,hit.charEnd) == hit.original
                        }) { "过期索引或越界候选 " + row.getString("id") }
                        val ranks = proof.map { p ->
                            val span = p.getJSONArray("span")
                            hits.indexOfFirst { h -> h.chapterIndex == p.getInt("chapterIndex") &&
                                h.charStart <= span.getInt(0) && h.charEnd >= span.getInt(1) } + 1
                        }
                        val chaptersHit = hits.indexOfFirst { hit -> proof.any { it.getInt("chapterIndex") == hit.chapterIndex } } + 1
                        val diagnostics = outcome.ranked?.diagnostics
                        val branchDiagnostics = JSONArray()
                        diagnostics?.branches?.forEach { branch ->
                            val branchProof = branch.conditionIndex?.let { proof.getOrNull(it) }
                            val rawGoldRank = if (branchProof == null || branch.candidates.isEmpty()) {
                                null
                            } else {
                                val span = branchProof.getJSONArray("span")
                                val chapter = branchProof.getInt("chapterIndex")
                                branch.candidates.indexOfFirst { candidate ->
                                    candidate.chapterIndex == chapter &&
                                        candidate.charStart <= span.getInt(0) &&
                                        candidate.charEnd >= span.getInt(1)
                                } + 1
                            }
                            val acceptedGoldRank = if (branchProof == null || branch.candidates.isEmpty()) {
                                null
                            } else {
                                val span = branchProof.getJSONArray("span")
                                val chapter = branchProof.getInt("chapterIndex")
                                branch.candidates.filter { it.accepted }.indexOfFirst { candidate ->
                                    candidate.chapterIndex == chapter &&
                                        candidate.charStart <= span.getInt(0) &&
                                        candidate.charEnd >= span.getInt(1)
                                } + 1
                            }
                            val candidateDiagnostics = JSONArray()
                            branch.candidates.forEach { candidate ->
                                candidateDiagnostics.put(
                                    JSONObject()
                                        .put("rank", candidate.rank)
                                        .put("passageId", candidate.passageId)
                                        .put("stableChapterId", candidate.stableChapterId)
                                        .put("chapterIndex", candidate.chapterIndex)
                                        .put("charStart", candidate.charStart)
                                        .put("charEnd", candidate.charEnd)
                                        .put("chapterLength", candidate.chapterLength)
                                        .put("accepted", candidate.accepted)
                                        .put("original", candidate.original),
                                )
                            }
                            branchDiagnostics.put(
                                JSONObject()
                                    .put("id", branch.id)
                                    .put("role", branch.role.name)
                                    .put("conditionIndex", branch.conditionIndex ?: JSONObject.NULL)
                                    .put("queryText", branch.queryText)
                                    .put("limit", branch.limit)
                                    .put("returned", branch.returned)
                                    .put("accepted", branch.accepted)
                                    .put("uniqueReturned", branch.uniqueReturned)
                                    .put("elapsedMs", branch.elapsedMs)
                                    .put("rawCandidateIds", JSONArray(branch.rawCandidateIds))
                                    .put("acceptedCandidateIds", JSONArray(branch.acceptedCandidateIds))
                                    .put("rawGoldRank", rawGoldRank ?: JSONObject.NULL)
                                    .put("acceptedGoldRank", acceptedGoldRank ?: JSONObject.NULL)
                                    .put("candidates", candidateDiagnostics),
                            )
                        }
                        val conditionDiagnostics = JSONArray()
                        diagnostics?.conditions?.forEach { condition ->
                            conditionDiagnostics.put(
                                JSONObject()
                                    .put("conditionIndex", condition.conditionIndex)
                                    .put("selectedPassageId", condition.selectedPassageId ?: JSONObject.NULL)
                                    .put("branchRank", condition.branchRank ?: JSONObject.NULL)
                                    .put("coreMatched", condition.coreMatched),
                            )
                        }
                        val line = JSONObject().put("id",row.getString("id")).put("category",row.getString("category"))
                            .put("mode",mode).put("book",book).put("bookTitle",row.optString("bookTitle", ""))
                            .put("visibleThrough",bound)
                            .put("dataset",file).put("sha256",hash).put("corpus",corpusHash).put("device",Build.MODEL)
                            .put("expanded",mode == "FTS_ALIAS" && diagnostics?.expanded == true)
                            .put("planKind",diagnostics?.planKind?.name ?: "UNAVAILABLE")
                            .put("conditionCount",diagnostics?.conditionCount ?: 0)
                            .put("branchCount",diagnostics?.branches?.size ?: 0)
                            .put("rawCandidateCount",diagnostics?.rawCandidateCount ?: 0)
                            .put("uniqueCandidateCount",diagnostics?.uniqueCandidateCount ?: 0)
                            .put("candidateCount",diagnostics?.candidateCount ?: hits.size)
                            .put("duplicateOccurrences",diagnostics?.duplicateOccurrences ?: 0)
                            .put("nearDuplicatesDropped",diagnostics?.nearDuplicatesDropped ?: 0)
                            .put("acceptedAliases",JSONArray(diagnostics?.acceptedAliases.orEmpty()))
                            .put("rejectedAliasCounts",JSONObject(
                                diagnostics?.rejectedAliasCounts.orEmpty().mapKeys { it.key.name } as Map<*, *>,
                            ))
                            .put("branches",branchDiagnostics)
                            .put("conditionSelections",conditionDiagnostics)
                            .put("stageTimings",JSONObject()
                                .put("planMs",diagnostics?.stageTimings?.planMs ?: 0.0)
                                .put("sqlMs",diagnostics?.stageTimings?.sqlMs ?: 0.0)
                                .put("sourceLoadMs",diagnostics?.stageTimings?.sourceLoadMs ?: 0.0)
                                .put("attachMs",diagnostics?.stageTimings?.attachMs ?: 0.0)
                                .put("mergeMs",diagnostics?.stageTimings?.mergeMs ?: 0.0))
                            .put("chapterRank",chaptersHit).put("conditionRanks",JSONArray(ranks))
                            .put("complete8",ranks.isNotEmpty() && ranks.all { it in 1..8 })
                            .put("candidateIds",JSONArray(hits.map { it.passageId })).put("warmMs",ms)
                            .put("stage",when {
                                ranks.isEmpty() -> "scope_only"
                                0 in ranks -> "missing_candidate"
                                ranks.any { it > profile.resultLimit } -> "below_cutoff"
                                else -> "returned"
                            })
                        out.appendLine(line.toString())
                    }
                }
            }
        }
        android.util.Log.i("BookNextAcceptance", report.name)
        Unit
    }

    private fun parseExpectedCategoryCounts(raw: String): Map<String, Int> {
        if (raw.isBlank()) return emptyMap()
        return raw.split(',').associate { item ->
            val parts = item.split(':', limit = 2)
            require(parts.size == 2) { "kbCounts 项格式错误: $item" }
            val count = requireNotNull(parts[1].trim().toIntOrNull()) { "kbCounts 数量错误: $item" }
            require(count >= 0) { "kbCounts 数量错误: $item" }
            parts[0].trim() to count
        }
    }

    private fun lifecycleQueries(label: String, chapters: List<BookChapter>): List<Pair<Int, String>> =
        KnowledgeRetrievalGoldenSet.queries
            .filter { it.bookLabel == label }
            .map { query ->
                (query.visibleThrough ?: chapters.maxOf { it.index }) to query.query
            }

    private suspend fun lifecycleRanking(
        store: KnowledgePassageStore,
        bookId: String,
        queries: List<Pair<Int, String>>,
    ): List<String> = queries.map { (bound, query) ->
        val result = store.rankedWithDiagnostics(
            bookId = bookId,
            query = query,
            maxChapter = bound,
            depth = KnowledgeRetrievalProfiles.PRODUCTION.ftsCandidateDepth(),
            mode = KnowledgeFtsMode.PURE,
        )
        "$bound|$query|" + result.hits.joinToString(",") { it.passageId }
    }
}
