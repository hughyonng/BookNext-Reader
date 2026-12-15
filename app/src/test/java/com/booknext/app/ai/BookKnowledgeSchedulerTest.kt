package com.booknext.app.ai

import com.booknext.app.data.local.db.BookKnowledgeRevisionDao
import com.booknext.app.data.local.db.ChapterCharacterDao
import com.booknext.app.data.local.db.ChapterCharacterEntity
import com.booknext.app.data.local.db.ChapterKnowledgeStatusDao
import com.booknext.app.data.local.db.ChapterKnowledgeStatusEntity
import com.booknext.app.data.local.db.ChapterLayerSummaryDao
import com.booknext.app.data.local.db.ChapterLayerSummaryEntity
import com.booknext.app.data.local.db.ChapterPlaceDao
import com.booknext.app.data.local.db.ChapterPlaceEntity
import com.booknext.app.data.local.db.ChapterSummaryDao
import com.booknext.app.data.local.db.ChapterSummaryEntity
import com.booknext.app.data.repository.ChapterKnowledgeRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// ── B6 测试专用的内存假 DAO：Room DAO 就是纯 Kotlin interface，手写实现即可，不用起真数据库 ──

private class FakeChapterSummaryDao : ChapterSummaryDao {
    val rows = LinkedHashMap<Pair<String, Int>, ChapterSummaryEntity>()
    override suspend fun upsertAll(rows: List<ChapterSummaryEntity>) {
        rows.forEach { this.rows[it.bookId to it.chapterIndex] = it }
    }
    override suspend fun forBook(bookId: String) = rows.values.filter { it.bookId == bookId }.sortedBy { it.chapterIndex }
    override suspend fun forBookUpTo(bookId: String, uptoChapter: Int) = forBook(bookId).filter { it.chapterIndex <= uptoChapter }
    override suspend fun countForBook(bookId: String) = forBook(bookId).size
    override suspend fun clearBook(bookId: String) { rows.keys.filter { it.first == bookId }.toList().forEach { rows.remove(it) } }
}

private class FakeChapterCharacterDao : ChapterCharacterDao {
    val rows = LinkedHashMap<Triple<String, Int, String>, ChapterCharacterEntity>()
    override suspend fun clearChapter(bookId: String, chapterIndex: Int) {
        rows.keys.filter { it.first == bookId && it.second == chapterIndex }.toList().forEach { rows.remove(it) }
    }
    override suspend fun upsertAll(rows: List<ChapterCharacterEntity>) {
        rows.forEach { this.rows[Triple(it.bookId, it.chapterIndex, it.name)] = it }
    }
    override suspend fun forBook(bookId: String) = rows.values.filter { it.bookId == bookId }.sortedBy { it.chapterIndex }
    override suspend fun forBookUpTo(bookId: String, uptoChapter: Int) = forBook(bookId).filter { it.chapterIndex <= uptoChapter }
    override suspend fun clearBook(bookId: String) { rows.keys.filter { it.first == bookId }.toList().forEach { rows.remove(it) } }
}

private class FakeChapterLayerSummaryDao : ChapterLayerSummaryDao {
    val rows = LinkedHashMap<Pair<String, Int>, ChapterLayerSummaryEntity>()
    override suspend fun upsertAll(rows: List<ChapterLayerSummaryEntity>) {
        rows.forEach { this.rows[it.bookId to it.layerIndex] = it }
    }
    override suspend fun forBook(bookId: String) = rows.values.filter { it.bookId == bookId }.sortedBy { it.layerIndex }
    override suspend fun forBookUpTo(bookId: String, uptoChapter: Int) = forBook(bookId).filter { it.endChapter <= uptoChapter }
    override suspend fun layerIndicesFor(bookId: String) = forBook(bookId).map { it.layerIndex }
    override suspend fun clearBook(bookId: String) { rows.keys.filter { it.first == bookId }.toList().forEach { rows.remove(it) } }
}

private class FakeChapterPlaceDao : ChapterPlaceDao {
    val rows = LinkedHashMap<Triple<String, Int, String>, ChapterPlaceEntity>()
    override suspend fun clearChapter(bookId: String, chapterIndex: Int) {
        rows.keys.filter { it.first == bookId && it.second == chapterIndex }.toList().forEach { rows.remove(it) }
    }
    override suspend fun upsertAll(rows: List<ChapterPlaceEntity>) {
        rows.forEach { this.rows[Triple(it.bookId, it.chapterIndex, it.name)] = it }
    }
    override suspend fun forBook(bookId: String) = rows.values.filter { it.bookId == bookId }.sortedBy { it.chapterIndex }
    override suspend fun clearBook(bookId: String) { rows.keys.filter { it.first == bookId }.toList().forEach { rows.remove(it) } }
}

private class FakeChapterKnowledgeStatusDao : ChapterKnowledgeStatusDao {
    val rows = LinkedHashMap<Pair<String, Int>, ChapterKnowledgeStatusEntity>()
    override suspend fun upsertAll(rows: List<ChapterKnowledgeStatusEntity>) {
        rows.forEach { this.rows[it.bookId to it.chapterIndex] = it }
    }
    override suspend fun forBook(bookId: String) = rows.values.filter { it.bookId == bookId }.sortedBy { it.chapterIndex }
    override suspend fun forChapter(bookId: String, chapterIndex: Int) = rows[bookId to chapterIndex]
    override suspend fun zeroEventChaptersNeedingConfirmation(bookId: String) =
        rows.values.filter {
            it.bookId == bookId &&
                it.summaryStatus == "done" &&
                it.eventStatus in setOf("legacy_unknown", "failed")
        }.map { it.chapterIndex }
    override suspend fun clearChapter(bookId: String, chapterIndex: Int) { rows.remove(bookId to chapterIndex) }
    override suspend fun clearBook(bookId: String) { rows.keys.filter { it.first == bookId }.toList().forEach { rows.remove(it) } }
}

private class FakeBookKnowledgeRevisionDao : BookKnowledgeRevisionDao {
    val rows = LinkedHashMap<String, Long>()
    override suspend fun revisionFor(bookId: String) = rows[bookId]
    override suspend fun setRevision(bookId: String, revision: Long) { rows[bookId] = revision }
    override suspend fun clearBook(bookId: String) { rows.remove(bookId) }
}

/** 按内容生成回答的假生成器——从提示词里的"章节：xxx"或"范围：xxx"行取出标记塞进摘要，方便断言
 * "存下来的到底是哪一章/哪一层的结果"或"调用顺序是什么"。[failOnCalls] 可以让第几次调用失败
 * （支持多次，用于测试"连续失败超过上限才真的停摆"），用来测试 B6 的持久化重试逻辑。[lineFormat]
 * 区分两种下游解析方式：B2 逐章抽取要认"SUMMARY:"行前缀且需要"CHARS:"行才能被判定为"真正完成"
 * （[ExtractPrompts.parse]），B5 分层摘要是直接拿整段文字当摘要正文、不认任何行前缀
 * （[LayerPrompts.parse] 只去装饰，不剥 "SUMMARY:" 这种前缀）——两者材料格式不一样，假生成器也要分开
 * 模拟；lineFormat=true 时固定附带"CHARS: 无"，让生成的章节在新的 isChapterComplete 口径下被判定为
 * 真正完成（否则调度器的"已完成跳过"逻辑永远不会认为这些测试章节做完了）。 */
private class ScriptedGenerator(
    override val label: String,
    private val summaryPrefix: String,
    private val failOnCalls: Set<Int> = emptySet(),
    private val lineFormat: Boolean = true,
) : TextGenerator {
    override val cacheTag: String = "fake/$label"
    var callCount = 0
    val materialsSeen = ArrayList<String>()

    override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = flow {
        callCount++
        val content = messages.last().content
        materialsSeen.add(content)
        if (callCount in failOnCalls) { emit(AiChunk.Failed("模拟失败", false)); return@flow }
        val marker = content.lineSequence().firstOrNull { it.startsWith("章节：") || it.startsWith("范围：") }
            ?.substringAfter("：") ?: "?"
        val text = "$summaryPrefix-$marker"
        emit(AiChunk.Text(if (lineFormat) "SUMMARY: $text\nCHARS: 无" else text))
        emit(AiChunk.Done)
    }
}

/** B6：整本书知识库的后台调度——锚点优先顺序跑完逐章抽取（B2/B4）和分层摘要（B5），
 * 进度可查、持久化重试、全局单任务、用户请求可抢占。 */
class BookKnowledgeSchedulerTest {

    private fun newRepository(): Triple<ChapterKnowledgeRepository, FakeChapterSummaryDao, FakeChapterLayerSummaryDao> {
        val summaryDao = FakeChapterSummaryDao()
        val characterDao = FakeChapterCharacterDao()
        val layerDao = FakeChapterLayerSummaryDao()
        val placeDao = FakeChapterPlaceDao()
        val statusDao = FakeChapterKnowledgeStatusDao()
        val revisionDao = FakeBookKnowledgeRevisionDao()
        return Triple(ChapterKnowledgeRepository(summaryDao, characterDao, layerDao, placeDao, statusDao, revisionDao), summaryDao, layerDao)
    }

    private fun chapters(count: Int): List<BookChapter> =
        (0 until count).map { BookChapter(it, "第${it + 1}章", "这一章随便写点正文内容用来测试。") }

    /** 等到任务跑完（DONE 或 FAILED）；逐章/分层阶段跑在调度器自己的 Dispatchers.Default 协程上，
     * 测试线程只能轮询查看进度，不能直接 join 到内部的 Job（故意不暴露内部状态）。 */
    private fun awaitFinished(scheduler: BookKnowledgeScheduler, bookId: String, timeoutMs: Long = 5000): KnowledgeBuildProgress =
        runBlocking {
            withTimeout(timeoutMs) {
                var current = scheduler.progressFor(bookId)
                while (current == null || current.phase == KnowledgeBuildPhase.CHAPTERS || current.phase == KnowledgeBuildPhase.LAYERS) {
                    delay(5)
                    current = scheduler.progressFor(bookId)
                }
                current
            }
        }

    @Test fun regularBookRunsAllChaptersAndSkipsLayering() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        val chapterGen = ScriptedGenerator("本机", "摘要")
        scheduler.start("book1", "测试书", "作者", chapters(5), BookScale.REGULAR) { chapterGen }

        val finished = awaitFinished(scheduler, "book1")
        assertEquals(KnowledgeBuildPhase.DONE, finished.phase)
        assertEquals(5, finished.doneChapters)
        assertEquals(0, finished.totalLayers) // 常规书不分层

        val saved = runBlocking { repo.summariesFor("book1") }
        assertEquals(5, saved.size)
        assertEquals("摘要-第1章", saved[0].summary)
        assertEquals("摘要-第5章", saved[4].summary)
        assertEquals(5, chapterGen.callCount)
    }

    @Test fun skipsChaptersAlreadySummarized() {
        val (repo, _, _) = newRepository()
        runBlocking {
            // 用 parse 出来的结果（带 CHARS: 无）才会被新的 isChapterComplete 口径判定为真正完成
            repo.saveExtraction("book1", 0, ExtractPrompts.parse("SUMMARY: 旧摘要\nCHARS: 无"), "旧模型")
        }
        val scheduler = BookKnowledgeScheduler(repo)
        val chapterGen = ScriptedGenerator("本机", "新摘要")
        scheduler.start("book1", "测试书", "作者", chapters(3), BookScale.REGULAR) { chapterGen }

        val finished = awaitFinished(scheduler, "book1")
        assertEquals(KnowledgeBuildPhase.DONE, finished.phase)
        assertEquals(3, finished.doneChapters)
        assertEquals(2, chapterGen.callCount) // 第0章跳过，只打了第1、2章两次

        val saved = runBlocking { repo.summariesFor("book1") }
        assertEquals("旧摘要", saved.first { it.chapterIndex == 0 }.summary) // 没被新结果覆盖
    }

    @Test fun epicScaleBuildsLayersAfterAllChaptersSummarized() {
        val (repo, _, layerDao) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        val chapterGen = ScriptedGenerator("本机", "摘要")
        val layerGen = ScriptedGenerator("本机", "综合", lineFormat = false)
        // 35 章，超长篇每 30 章一层 → 两层：0..29、30..34
        scheduler.start("book1", "凡人修仙传", "忘语", chapters(35), BookScale.EPIC) { feature ->
            if (feature == LayerSummarizer.FEATURE) layerGen else chapterGen
        }

        val finished = awaitFinished(scheduler, "book1")
        assertEquals(KnowledgeBuildPhase.DONE, finished.phase)
        assertEquals(35, finished.doneChapters)
        assertEquals(2, finished.totalLayers)
        assertEquals(2, finished.doneLayers)

        val layers = runBlocking { layerDao.forBook("book1") }
        assertEquals(2, layers.size)
        assertEquals(0, layers[0].startChapter); assertEquals(29, layers[0].endChapter)
        assertEquals(30, layers[1].startChapter); assertEquals(34, layers[1].endChapter)
        assertEquals("综合-第1~30章", layers[0].summary)
        assertEquals("综合-第31~35章", layers[1].summary)
    }

    @Test fun layerSummarizationFailureStopsWithoutSavingThatLayer() {
        val (repo, _, layerDao) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        val chapterGen = ScriptedGenerator("本机", "摘要")
        val layerGen = ScriptedGenerator("本机", "综合", failOnCalls = setOf(1), lineFormat = false)
        scheduler.start("book1", "测试书", "作者", chapters(35), BookScale.EPIC) { feature ->
            if (feature == LayerSummarizer.FEATURE) layerGen else chapterGen
        }

        val finished = awaitFinished(scheduler, "book1")
        assertEquals(KnowledgeBuildPhase.FAILED, finished.phase)
        assertEquals("模拟失败", finished.errorMessage)
        assertEquals(0, finished.doneLayers)
        assertTrue(runBlocking { layerDao.forBook("book1") }.isEmpty())
        // 逐章抽取阶段本身是完整成功的，分层失败不应该抹掉已经存好的逐章摘要——分层失败仍然是
        // 立即停摆（和逐章失败的持久化重试是两套不同的处理，见类注释）
        assertEquals(35, runBlocking { repo.summariesFor("book1") }.size)
    }

    @Test fun pendingChapterCountReflectsAlreadySummarizedChapters() {
        val (repo, _, _) = newRepository()
        runBlocking {
            repo.saveExtraction("book1", 0, ExtractPrompts.parse("SUMMARY: 摘要\nCHARS: 无"), "m")
            repo.saveExtraction("book1", 1, ExtractPrompts.parse("SUMMARY: 摘要\nCHARS: 无"), "m")
        }
        val scheduler = BookKnowledgeScheduler(repo)
        val pending = runBlocking { scheduler.pendingChapterCount("book1", 5) }
        assertEquals(3, pending)
    }

    @Test fun pendingChapterCountForNewBookIsFullChapterCount() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        assertEquals(5, runBlocking { scheduler.pendingChapterCount("newbook", 5) })
    }

    @Test fun cancelStopsJobImmediatelyAndClearsProgress() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        // 故意让每次调用都挂起一会儿，确保取消发生时任务确实还在跑
        val slowGen = object : TextGenerator {
            override val label = "慢"
            override val cacheTag = "fake/slow"
            override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = flow {
                delay(200)
                emit(AiChunk.Text("SUMMARY: 摘要\nCHARS: 无"))
                emit(AiChunk.Done)
            }
        }
        scheduler.start("book1", "测试书", "作者", chapters(5), BookScale.REGULAR) { slowGen }
        assertTrue(scheduler.isRunning("book1"))

        scheduler.cancel("book1")
        assertFalse(scheduler.isRunning("book1"))
        assertNull(scheduler.progressFor("book1"))
    }

    @Test fun startingTwiceForSameBookCancelsThePreviousRun() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        val slowGen = object : TextGenerator {
            override val label = "慢"
            override val cacheTag = "fake/slow"
            override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = flow {
                delay(500)
                emit(AiChunk.Text("SUMMARY: 不该被用到\nCHARS: 无"))
                emit(AiChunk.Done)
            }
        }
        scheduler.start("book1", "测试书", "作者", chapters(5), BookScale.REGULAR) { slowGen }
        val fastGen = ScriptedGenerator("本机", "新一轮")
        // 立刻重新开工——应该顶掉上一次还没跑完的任务，不会两份同时写库
        scheduler.start("book1", "测试书", "作者", chapters(2), BookScale.REGULAR) { fastGen }

        val finished = awaitFinished(scheduler, "book1")
        assertEquals(KnowledgeBuildPhase.DONE, finished.phase)
        assertEquals(2, finished.totalChapters)
        val saved = runBlocking { repo.summariesFor("book1") }
        assertEquals(2, saved.size)
        assertTrue(saved.all { it.summary.startsWith("新一轮-") })
    }

    @Test fun staleGenerationFromConcurrentRestartDoesNotOverwriteNewData() {
        // 复现 review 里指出的那个窗口：Job.cancel() 是协作式的，只在下一个挂起点才真正停下来——
        // 旧任务如果刚好卡在"AI 调用已经返回、还没跑到下一个 yield"这个窗口里，光取消协程挡不住它
        // 把旧结果写进库。这里让旧生成器在它自己的调用过程中（还没把结果吐给调用方之前）就抢跑一次
        // scheduler.start()，模拟"调用期间被重新开工"——之后世代号检查应该识别出自己已经过期，放弃落库。
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        var triggered = false
        val staleGen = object : TextGenerator {
            override val label = "旧引擎"
            override val cacheTag = "fake/stale"
            override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = flow {
                if (!triggered) {
                    triggered = true
                    // 还没 emit 任何结果，调用方（旧的 run()）还卡在这次 extract 里——此刻抢先重新开工
                    scheduler.start("book1", "测试书", "作者", chapters(3), BookScale.REGULAR) { ScriptedGenerator("新引擎", "新摘要") }
                }
                emit(AiChunk.Text("SUMMARY: 旧摘要-第1章\nCHARS: 无"))
                emit(AiChunk.Done)
            }
        }
        scheduler.start("book1", "测试书", "作者", chapters(3), BookScale.REGULAR) { staleGen }

        val finished = awaitFinished(scheduler, "book1")
        assertEquals(KnowledgeBuildPhase.DONE, finished.phase)
        val saved = runBlocking { repo.summariesFor("book1") }
        assertEquals(3, saved.size)
        assertTrue(saved.all { it.summary.startsWith("新摘要-") }) // 旧引擎那一条没能写进去
    }

    // ── 2026-12-05 A7 复核修复新增：锚点优先排序 ──

    @Test fun startFollowsAnchorOrderBasedOnCurrentChapter() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        val chapterGen = ScriptedGenerator("本机", "摘要")
        scheduler.start("book1", "测试书", "作者", chapters(10), BookScale.REGULAR, currentChapter = 7) { chapterGen }
        val finished = awaitFinished(scheduler, "book1")
        assertEquals(KnowledgeBuildPhase.DONE, finished.phase)

        val expectedOrder = AnchorOrder.orderedIndices(10, 7).map { "第${it + 1}章" }
        val actualOrder = chapterGen.materialsSeen.map { content ->
            content.lineSequence().first { it.startsWith("章节：") }.substringAfter("：")
        }
        assertEquals(expectedOrder, actualOrder)
    }

    @Test fun startWithDefaultCurrentChapterKeepsForwardOrderForNewBooks() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        val chapterGen = ScriptedGenerator("本机", "摘要")
        scheduler.start("book1", "测试书", "作者", chapters(5), BookScale.REGULAR) { chapterGen } // 不传currentChapter，默认0
        awaitFinished(scheduler, "book1")
        val actualOrder = chapterGen.materialsSeen.map { content ->
            content.lineSequence().first { it.startsWith("章节：") }.substringAfter("：")
        }
        assertEquals(listOf("第1章", "第2章", "第3章", "第4章", "第5章"), actualOrder)
    }

    // ── 2026-12-05 A7 复核修复新增：全局单任务 + 用户请求可抢占 ──

    @Test fun startingDifferentBookPreemptsPreviousBookAndClearsItsProgress() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        val slowGen = object : TextGenerator {
            override val label = "慢"
            override val cacheTag = "fake/slow"
            override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = flow {
                delay(500)
                emit(AiChunk.Text("SUMMARY: 不该出现\nCHARS: 无"))
                emit(AiChunk.Done)
            }
        }
        scheduler.start("bookA", "书A", "作者", chapters(5), BookScale.REGULAR) { slowGen }
        assertTrue(scheduler.isRunning("bookA"))

        val fastGen = ScriptedGenerator("本机", "摘要")
        scheduler.start("bookB", "书B", "作者", chapters(3), BookScale.REGULAR) { fastGen }

        // 全局只允许一本书在跑——bookB 一开工，bookA 应该立刻被暂停、进度条目清掉
        assertFalse(scheduler.isRunning("bookA"))
        assertNull(scheduler.progressFor("bookA"))

        val finishedB = awaitFinished(scheduler, "bookB")
        assertEquals(KnowledgeBuildPhase.DONE, finishedB.phase)
    }

    @Test fun preemptedBookCanBeRestartedLaterAndCompletesNormally() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        val slowGen = object : TextGenerator {
            override val label = "慢"
            override val cacheTag = "fake/slow"
            override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = flow {
                delay(500)
                emit(AiChunk.Text("SUMMARY: 不该出现\nCHARS: 无"))
                emit(AiChunk.Done)
            }
        }
        scheduler.start("bookA", "书A", "作者", chapters(3), BookScale.REGULAR) { slowGen }
        scheduler.start("bookB", "书B", "作者", chapters(2), BookScale.REGULAR) { ScriptedGenerator("本机", "摘要") }
        awaitFinished(scheduler, "bookB")

        // bookA 被抢占之后重新开工，应该能正常跑完，不受之前被抢占的影响
        scheduler.start("bookA", "书A", "作者", chapters(3), BookScale.REGULAR) { ScriptedGenerator("本机", "重启后摘要") }
        val finishedA = awaitFinished(scheduler, "bookA")
        assertEquals(KnowledgeBuildPhase.DONE, finishedA.phase)
        assertEquals(3, runBlocking { repo.summariesFor("bookA") }.size)
    }

    @Test fun pauseForUserRequestStopsJobAndClearsProgressLikeCancel() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        val slowGen = object : TextGenerator {
            override val label = "慢"
            override val cacheTag = "fake/slow"
            override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = flow {
                delay(200)
                emit(AiChunk.Text("SUMMARY: 摘要\nCHARS: 无"))
                emit(AiChunk.Done)
            }
        }
        scheduler.start("book1", "测试书", "作者", chapters(5), BookScale.REGULAR) { slowGen }
        assertTrue(scheduler.isRunning("book1"))

        scheduler.pauseForUserRequest("book1")
        assertFalse(scheduler.isRunning("book1"))
        assertNull(scheduler.progressFor("book1"))
    }

    @Test fun pauseForUserRequestReleasesGlobalSlotForOtherBooks() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        val slowGen = object : TextGenerator {
            override val label = "慢"
            override val cacheTag = "fake/slow"
            override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = flow {
                delay(500)
                emit(AiChunk.Text("SUMMARY: 不该出现\nCHARS: 无"))
                emit(AiChunk.Done)
            }
        }
        scheduler.start("bookA", "书A", "作者", chapters(5), BookScale.REGULAR) { slowGen }
        scheduler.pauseForUserRequest("bookA")
        // 名额被释放后，bookB 应该能正常开工跑完，不被"全局单任务"卡住
        scheduler.start("bookB", "书B", "作者", chapters(2), BookScale.REGULAR) { ScriptedGenerator("本机", "摘要") }
        val finishedB = awaitFinished(scheduler, "bookB")
        assertEquals(KnowledgeBuildPhase.DONE, finishedB.phase)
    }

    // ── 2026-12-05 A7 复核修复新增：持久化重试，不再整本停摆 ──

    @Test fun singleChapterFailureProcessesOtherChaptersAndReportsIncomplete() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        val chapterGen = ScriptedGenerator("本机", "摘要", failOnCalls = setOf(2)) // 第2次调用（第2章）失败
        scheduler.start("book1", "测试书", "作者", chapters(5), BookScale.REGULAR) { chapterGen }

        val finished = awaitFinished(scheduler, "book1")
        assertEquals(KnowledgeBuildPhase.FAILED, finished.phase) // 所有章节仍尝试，但未覆盖不能报完成
        assertEquals(1, finished.failedChapters)

        val saved = runBlocking { repo.summariesFor("book1") }
        assertEquals(4, saved.size) // 失败的那一章没存，其余4章正常存了
        assertEquals(5, chapterGen.callCount) // 5章都尝试过了，没有提前退出
    }

    @Test fun consecutiveFailuresAboveLimitStopsWholeBook() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        // 第2、3、4次调用连续失败，达到上限（MAX_CONSECUTIVE_FAILURES=3）应该整本停摆
        val chapterGen = ScriptedGenerator("本机", "摘要", failOnCalls = setOf(2, 3, 4))
        scheduler.start("book1", "测试书", "作者", chapters(5), BookScale.REGULAR) { chapterGen }

        val finished = awaitFinished(scheduler, "book1")
        assertEquals(KnowledgeBuildPhase.FAILED, finished.phase)
        assertEquals(3, finished.failedChapters)
        assertEquals(4, chapterGen.callCount) // 第5章（最后一章）因为已经停摆，没有被尝试

        val saved = runBlocking { repo.summariesFor("book1") }
        assertEquals(1, saved.size) // 只有第一章在连续失败触发停摆之前成功了
    }

    @Test fun nonConsecutiveFailuresProcessRemainingChaptersAndReportIncomplete() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        // 第2、4次调用失败，但中间第3次成功——连续失败计数会被重置，不会累积到上限
        val chapterGen = ScriptedGenerator("本机", "摘要", failOnCalls = setOf(2, 4))
        scheduler.start("book1", "测试书", "作者", chapters(5), BookScale.REGULAR) { chapterGen }

        val finished = awaitFinished(scheduler, "book1")
        assertEquals(KnowledgeBuildPhase.FAILED, finished.phase)
        assertEquals(2, finished.failedChapters)

        val saved = runBlocking { repo.summariesFor("book1") }
        assertEquals(3, saved.size)
    }

    // ── 第二轮复核修复新增：continuousCoverageEnd 随锚点顺序完成而正确更新 ──

    @Test fun continuousCoverageEndReflectsRealBreakPointNotJustCount() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        val chapterGen = ScriptedGenerator("本机", "摘要")
        // 10章书，锚点从第7章开始——第0章最后才会被跑到，所以中途 continuousCoverageEnd 应该一直是-1，
        // 直到第0章真正完成才跳到有意义的值，不能因为"已经跑完好几章"就误以为连续覆盖
        scheduler.start("book1", "测试书", "作者", chapters(10), BookScale.REGULAR, currentChapter = 7) { chapterGen }
        val finished = awaitFinished(scheduler, "book1")
        assertEquals(KnowledgeBuildPhase.DONE, finished.phase)
        assertEquals(9, finished.continuousCoverageEnd) // 全部跑完后，连续覆盖到最后一章
    }

    // ── 2026-12-05 第三轮复核修复新增：hasRemainingWork / shouldAutoResume / 失败冷却 ──
    // B10 验收实测发现：同一阅读位置连续提问时，旧版"位置是否等于上次开工锚点"判断让自愈重启永久
    // 停摆。新判断权完全交给调度器直接查数据库，不受进度条目被 cancel()/pauseForUserRequest() 清空影响。

    @Test fun hasRemainingWorkIsTrueForFreshBook() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        assertTrue(runBlocking { scheduler.hasRemainingWork("book1", chapters(5), BookScale.REGULAR) })
    }

    @Test fun hasRemainingWorkIsFalseAfterAllChaptersDoneForRegularBook() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        scheduler.start("book1", "测试书", "作者", chapters(3), BookScale.REGULAR) { ScriptedGenerator("本机", "摘要") }
        awaitFinished(scheduler, "book1")
        // 任务跑完后进度条目还在（DONE），但即便被 cancel() 清空进度条目，hasRemainingWork 直接查数据库，
        // 不受影响
        scheduler.cancel("book1")
        assertFalse(runBlocking { scheduler.hasRemainingWork("book1", chapters(3), BookScale.REGULAR) })
    }

    @Test fun hasRemainingWorkIsTrueWhenMoreChaptersAddedAfterCompletion() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        scheduler.start("book1", "测试书", "作者", chapters(3), BookScale.REGULAR) { ScriptedGenerator("本机", "摘要") }
        awaitFinished(scheduler, "book1")
        // 用户继续往后读，章节数变多——旧的3章已完成，但新增的2章还没做
        assertTrue(runBlocking { scheduler.hasRemainingWork("book1", chapters(5), BookScale.REGULAR) })
    }

    @Test fun shouldAutoResumeFalseWhileRunning() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        val slowGen = object : TextGenerator {
            override val label = "慢"
            override val cacheTag = "fake/slow"
            override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = flow {
                delay(300)
                emit(AiChunk.Text("SUMMARY: 摘要\nCHARS: 无"))
                emit(AiChunk.Done)
            }
        }
        scheduler.start("book1", "测试书", "作者", chapters(3), BookScale.REGULAR) { slowGen }
        assertFalse(runBlocking { scheduler.shouldAutoResume("book1", chapters(3), BookScale.REGULAR) })
    }

    @Test fun shouldAutoResumeTrueAfterPauseForUserRequestWithRemainingWork() {
        // 这是 B10 实测 bug 的核心场景：用户问完问题后 pauseForUserRequest 取消了任务（清空进度条目），
        // 调用方不该再比较阅读位置，应该直接问 shouldAutoResume——确实还有活没做完，应该返回 true
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        val slowGen = object : TextGenerator {
            override val label = "慢"
            override val cacheTag = "fake/slow"
            override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = flow {
                delay(300)
                emit(AiChunk.Text("SUMMARY: 摘要\nCHARS: 无"))
                emit(AiChunk.Done)
            }
        }
        scheduler.start("book1", "测试书", "作者", chapters(5), BookScale.REGULAR) { slowGen }
        scheduler.pauseForUserRequest("book1")
        assertNull(scheduler.progressFor("book1")) // 进度条目确实被清空了
        assertTrue(runBlocking { scheduler.shouldAutoResume("book1", chapters(5), BookScale.REGULAR) })
    }

    @Test fun shouldAutoResumeFalseWhenBookAlreadyFullyDone() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        scheduler.start("book1", "测试书", "作者", chapters(3), BookScale.REGULAR) { ScriptedGenerator("本机", "摘要") }
        awaitFinished(scheduler, "book1")
        assertFalse(runBlocking { scheduler.shouldAutoResume("book1", chapters(3), BookScale.REGULAR) })
    }

    @Test fun failureCooldownBlocksAutoResumeButNotExplicitStart() {
        val (repo, _, _) = newRepository()
        val scheduler = BookKnowledgeScheduler(repo)
        val chapterGen = ScriptedGenerator("本机", "摘要", failOnCalls = setOf(1, 2, 3)) // 连续失败触发整本停摆
        scheduler.start("book1", "测试书", "作者", chapters(5), BookScale.REGULAR) { chapterGen }
        val finished = awaitFinished(scheduler, "book1")
        assertEquals(KnowledgeBuildPhase.FAILED, finished.phase)

        assertTrue(scheduler.isInFailureCooldown("book1"))
        assertFalse(runBlocking { scheduler.shouldAutoResume("book1", chapters(5), BookScale.REGULAR) })

        // 用户显式触发的开工（直接调 start，不经过 shouldAutoResume）不受冷却限制——换个不会失败的生成器重开，
        // 应该能正常跑完，并且这次重开本身会清掉冷却记录
        scheduler.start("book1", "测试书", "作者", chapters(5), BookScale.REGULAR) { ScriptedGenerator("本机", "重试后摘要") }
        val retried = awaitFinished(scheduler, "book1")
        assertEquals(KnowledgeBuildPhase.DONE, retried.phase)
        assertFalse(scheduler.isInFailureCooldown("book1"))
    }
}
