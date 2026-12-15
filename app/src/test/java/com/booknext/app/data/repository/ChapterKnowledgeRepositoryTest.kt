package com.booknext.app.data.repository

import com.booknext.app.ai.CharacterMerger
import com.booknext.app.ai.ChapterExtractor
import com.booknext.app.ai.ExtractPrompts
import com.booknext.app.data.local.db.BookKnowledgeRevisionDao
import com.booknext.app.data.local.db.ChapterCharacterDao
import com.booknext.app.data.local.db.ChapterCharacterEntity
import com.booknext.app.data.local.db.ChapterKnowledgeStatus
import com.booknext.app.data.local.db.ChapterKnowledgeStatusDao
import com.booknext.app.data.local.db.ChapterKnowledgeStatusEntity
import com.booknext.app.data.local.db.ChapterLayerSummaryDao
import com.booknext.app.data.local.db.ChapterLayerSummaryEntity
import com.booknext.app.data.local.db.ChapterPlaceDao
import com.booknext.app.data.local.db.ChapterPlaceEntity
import com.booknext.app.data.local.db.ChapterSummaryDao
import com.booknext.app.data.local.db.ChapterSummaryEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B5：前情提要材料组装的纯函数测试——优先用分层摘要，分层摘要没覆盖到的尾部用逐章摘要补上。
 * 两个参数都假设已经按阅读进度过滤过（调用方传 *UpTo 查出来的结果），这里只测组装逻辑本身。
 */
class ChapterKnowledgeRepositoryTest {

    @Test
    fun noLayersUsesRawChapterSummariesOnly() {
        val summaries = listOf(
            ChapterSummaryEntity("book1", 0, "第一章摘要"),
            ChapterSummaryEntity("book1", 1, "第二章摘要"),
        )
        val material = ChapterKnowledgeRepository.assembleRecapMaterial(emptyList(), summaries)
        assertEquals(listOf("第一章摘要", "第二章摘要"), material)
    }

    @Test
    fun layersCoverEverythingNoTrailingChapters() {
        val layers = listOf(ChapterLayerSummaryEntity("book1", 0, 0, 29, "第1~30章综合摘要"))
        val summaries = (0..29).map { ChapterSummaryEntity("book1", it, "第${it}章摘要") }
        val material = ChapterKnowledgeRepository.assembleRecapMaterial(layers, summaries)
        assertEquals(listOf("第1~30章综合摘要"), material)
    }

    @Test
    fun trailingChaptersNotYetLayeredAreAppendedAfterLayers() {
        val layers = listOf(ChapterLayerSummaryEntity("book1", 0, 0, 29, "第1~30章综合摘要"))
        val summaries = (0..32).map { ChapterSummaryEntity("book1", it, "第${it}章摘要") } // 31~32 还没凑够一层
        val material = ChapterKnowledgeRepository.assembleRecapMaterial(layers, summaries)
        assertEquals(listOf("第1~30章综合摘要", "第30章摘要", "第31章摘要", "第32章摘要"), material)
    }

    @Test
    fun layersOrderedByLayerIndexEvenIfInputUnordered() {
        val layers = listOf(
            ChapterLayerSummaryEntity("book1", 1, 30, 59, "第二层"),
            ChapterLayerSummaryEntity("book1", 0, 0, 29, "第一层"),
        )
        val material = ChapterKnowledgeRepository.assembleRecapMaterial(layers, emptyList())
        assertEquals(listOf("第一层", "第二层"), material)
    }

    @Test
    fun trailingChaptersOrderedByChapterIndexEvenIfInputUnordered() {
        val summaries = listOf(
            ChapterSummaryEntity("book1", 1, "第二章"),
            ChapterSummaryEntity("book1", 0, "第一章"),
        )
        val material = ChapterKnowledgeRepository.assembleRecapMaterial(emptyList(), summaries)
        assertEquals(listOf("第一章", "第二章"), material)
    }

    @Test
    fun emptyInputsReturnEmptyMaterial() {
        assertTrue(ChapterKnowledgeRepository.assembleRecapMaterial(emptyList(), emptyList()).isEmpty())
    }

    // ── combineKnownEntities（B8，人物+地点拼成防剧透用的已知实体表） ──

    private fun character(name: String, firstChapter: Int) = CharacterMerger.MergedCharacter(
        name = name, appearances = 1, firstChapter = firstChapter, lastChapter = firstChapter, notes = emptyList(),
    )

    private fun place(name: String, firstChapter: Int) = CharacterMerger.MergedName(name, firstChapter, 1)

    @Test
    fun combineKnownEntitiesIncludesBothCharactersAndPlaces() {
        val result = ChapterKnowledgeRepository.combineKnownEntities(
            listOf(character("韩立", 0)), listOf(place("七玄门", 0)),
        )
        assertEquals(setOf("韩立", "七玄门"), result.map { it.name }.toSet())
    }

    @Test
    fun combineKnownEntitiesPreservesFirstChapterFromEachSide() {
        val result = ChapterKnowledgeRepository.combineKnownEntities(
            listOf(character("南宫婉", 5)), listOf(place("乱星海", 12)),
        )
        assertEquals(5, result.first { it.name == "南宫婉" }.firstChapter)
        assertEquals(12, result.first { it.name == "乱星海" }.firstChapter)
    }

    @Test
    fun combineKnownEntitiesOnEmptyInputsReturnsEmpty() {
        assertTrue(ChapterKnowledgeRepository.combineKnownEntities(emptyList(), emptyList()).isEmpty())
    }

    // ── 2026-12-05 A7 复核修复新增：章节知识抽取状态表——saveExtraction 的三态人物处理、
    //    isChapterComplete 版本校验、修订号递增、失败记录。需要真正跑协程，用内存假 DAO。 ──

    private class FakeSummaryDao : ChapterSummaryDao {
        val rows = LinkedHashMap<Pair<String, Int>, ChapterSummaryEntity>()
        override suspend fun upsertAll(rows: List<ChapterSummaryEntity>) { rows.forEach { this.rows[it.bookId to it.chapterIndex] = it } }
        override suspend fun forBook(bookId: String) = rows.values.filter { it.bookId == bookId }.sortedBy { it.chapterIndex }
        override suspend fun forBookUpTo(bookId: String, uptoChapter: Int) = forBook(bookId).filter { it.chapterIndex <= uptoChapter }
        override suspend fun countForBook(bookId: String) = forBook(bookId).size
        override suspend fun clearBook(bookId: String) { rows.keys.filter { it.first == bookId }.toList().forEach { rows.remove(it) } }
    }

    private class FakeCharacterDao : ChapterCharacterDao {
        val rows = LinkedHashMap<Triple<String, Int, String>, ChapterCharacterEntity>()
        override suspend fun clearChapter(bookId: String, chapterIndex: Int) {
            rows.keys.filter { it.first == bookId && it.second == chapterIndex }.toList().forEach { rows.remove(it) }
        }
        override suspend fun upsertAll(rows: List<ChapterCharacterEntity>) { rows.forEach { this.rows[Triple(it.bookId, it.chapterIndex, it.name)] = it } }
        override suspend fun forBook(bookId: String) = rows.values.filter { it.bookId == bookId }.sortedBy { it.chapterIndex }
        override suspend fun forBookUpTo(bookId: String, uptoChapter: Int) = forBook(bookId).filter { it.chapterIndex <= uptoChapter }
        override suspend fun clearBook(bookId: String) { rows.keys.filter { it.first == bookId }.toList().forEach { rows.remove(it) } }
    }

    private class FakeLayerDao : ChapterLayerSummaryDao {
        val rows = LinkedHashMap<Pair<String, Int>, ChapterLayerSummaryEntity>()
        override suspend fun upsertAll(rows: List<ChapterLayerSummaryEntity>) { rows.forEach { this.rows[it.bookId to it.layerIndex] = it } }
        override suspend fun forBook(bookId: String) = rows.values.filter { it.bookId == bookId }.sortedBy { it.layerIndex }
        override suspend fun forBookUpTo(bookId: String, uptoChapter: Int) = forBook(bookId).filter { it.endChapter <= uptoChapter }
        override suspend fun layerIndicesFor(bookId: String) = forBook(bookId).map { it.layerIndex }
        override suspend fun clearBook(bookId: String) { rows.keys.filter { it.first == bookId }.toList().forEach { rows.remove(it) } }
    }

    private class FakePlaceDao : ChapterPlaceDao {
        val rows = LinkedHashMap<Triple<String, Int, String>, ChapterPlaceEntity>()
        override suspend fun clearChapter(bookId: String, chapterIndex: Int) {
            rows.keys.filter { it.first == bookId && it.second == chapterIndex }.toList().forEach { rows.remove(it) }
        }
        override suspend fun upsertAll(rows: List<ChapterPlaceEntity>) { rows.forEach { this.rows[Triple(it.bookId, it.chapterIndex, it.name)] = it } }
        override suspend fun forBook(bookId: String) = rows.values.filter { it.bookId == bookId }.sortedBy { it.chapterIndex }
        override suspend fun clearBook(bookId: String) { rows.keys.filter { it.first == bookId }.toList().forEach { rows.remove(it) } }
    }

    private class FakeStatusDao : ChapterKnowledgeStatusDao {
        val rows = LinkedHashMap<Pair<String, Int>, ChapterKnowledgeStatusEntity>()
        override suspend fun upsertAll(rows: List<ChapterKnowledgeStatusEntity>) { rows.forEach { this.rows[it.bookId to it.chapterIndex] = it } }
        override suspend fun forBook(bookId: String) = rows.values.filter { it.bookId == bookId }.sortedBy { it.chapterIndex }
        override suspend fun forChapter(bookId: String, chapterIndex: Int) = rows[bookId to chapterIndex]
        override suspend fun zeroEventChaptersNeedingConfirmation(bookId: String) =
            rows.values.filter {
                it.bookId == bookId &&
                    it.summaryStatus == ChapterKnowledgeStatus.DONE &&
                    it.eventStatus in setOf(
                        ChapterKnowledgeStatus.LEGACY_UNKNOWN,
                        ChapterKnowledgeStatus.FAILED,
                    )
            }.map { it.chapterIndex }
        override suspend fun clearChapter(bookId: String, chapterIndex: Int) { rows.remove(bookId to chapterIndex) }
        override suspend fun clearBook(bookId: String) { rows.keys.filter { it.first == bookId }.toList().forEach { rows.remove(it) } }
    }

    private class FakeRevisionDao : BookKnowledgeRevisionDao {
        val rows = LinkedHashMap<String, Long>()
        override suspend fun revisionFor(bookId: String) = rows[bookId]
        override suspend fun setRevision(bookId: String, revision: Long) { rows[bookId] = revision }
        override suspend fun clearBook(bookId: String) { rows.remove(bookId) }
    }

    private fun newRepo(): Triple<ChapterKnowledgeRepository, FakeCharacterDao, FakeStatusDao> {
        val characterDao = FakeCharacterDao()
        val statusDao = FakeStatusDao()
        return Triple(
            ChapterKnowledgeRepository(FakeSummaryDao(), characterDao, FakeLayerDao(), FakePlaceDao(), statusDao, FakeRevisionDao()),
            characterDao, statusDao,
        )
    }

    @Test fun saveExtractionWithCharactersReplacesChapterAndMarksDone() = runBlocking {
        val (repo, characterDao, statusDao) = newRepo()
        repo.saveExtraction("book1", 0, ExtractPrompts.ChapterExtraction(summary = "摘要", characters = listOf(ExtractPrompts.NamedNote("韩立", "主角"))), "m")
        assertEquals(1, characterDao.forBook("book1").size)
        val status = statusDao.forChapter("book1", 0)!!
        assertEquals(ChapterKnowledgeStatus.DONE, status.summaryStatus)
        assertEquals(ChapterKnowledgeStatus.DONE, status.characterStatus)
        assertEquals(1, status.attemptCount)
    }

    @Test fun legacyFallbackCanSaveWithoutConsumingV2AttemptBudget() = runBlocking {
        val (repo, _, statusDao) = newRepo()
        repo.recordChapterFailure("book1", 0, "m", "V2 evidence failed")
        assertEquals(1, statusDao.forChapter("book1", 0)!!.attemptCount)

        repo.saveExtraction(
            "book1", 0, ExtractPrompts.parse("SUMMARY: 旧版兜底摘要\nCHARS: 无"), "m",
            countAttempt = false,
        )
        val status = statusDao.forChapter("book1", 0)!!
        assertEquals(1, status.attemptCount)
        assertEquals(ChapterKnowledgeStatus.DONE, status.summaryStatus)
    }

    @Test fun saveExtractionWithCharsExplicitlyEmptyClearsOldCharactersAndMarksEmptyConfirmed() = runBlocking {
        val (repo, characterDao, statusDao) = newRepo()
        // 先存一条旧的人物记录（模拟之前某次抽取留下来的）
        repo.saveExtraction("book1", 0, ExtractPrompts.ChapterExtraction(summary = "旧摘要", characters = listOf(ExtractPrompts.NamedNote("旧人物", ""))), "m")
        assertEquals(1, characterDao.forBook("book1").size)

        // 这次模型明确表示这一章没有人物（CHARS: 无）——应该真的清空
        repo.saveExtraction("book1", 0, ExtractPrompts.parse("SUMMARY: 新摘要\nCHARS: 无"), "m")
        assertTrue(characterDao.forBookUpTo("book1", 0).isEmpty())
        assertEquals(ChapterKnowledgeStatus.EMPTY_CONFIRMED, statusDao.forChapter("book1", 0)!!.characterStatus)
    }

    @Test fun saveExtractionWithoutCharsLineAtAllPreservesOldCharactersAndMarksFailed() = runBlocking {
        val (repo, characterDao, statusDao) = newRepo()
        repo.saveExtraction("book1", 0, ExtractPrompts.ChapterExtraction(summary = "旧摘要", characters = listOf(ExtractPrompts.NamedNote("旧人物", ""))), "m")

        // 这次模型漏写了整个 CHARS 行（既没有人物，也没写"无"）——不能确认为空，应该保留旧记录
        repo.saveExtraction("book1", 0, ExtractPrompts.parse("SUMMARY: 新摘要"), "m")
        assertEquals(1, characterDao.forBookUpTo("book1", 0).size)
        assertEquals("旧人物", characterDao.forBookUpTo("book1", 0).first().name) // 旧记录没被清空
        assertEquals(ChapterKnowledgeStatus.FAILED, statusDao.forChapter("book1", 0)!!.characterStatus)
        // 摘要本身正常抽到了，summaryStatus 应该是 DONE——摘要和人物分开判断，不互相拖累
        assertEquals(ChapterKnowledgeStatus.DONE, statusDao.forChapter("book1", 0)!!.summaryStatus)
    }

    @Test fun confirmEmptyCharactersRepairsOnlyLegacyCharacterFailure() = runBlocking {
        val (repo, _, statusDao) = newRepo()
        statusDao.upsertAll(
            listOf(
                ChapterKnowledgeStatusEntity(
                    bookId = "book1",
                    chapterIndex = 2,
                    promptVersion = 1,
                    schemaVersion = 2,
                    model = "m",
                    summaryStatus = ChapterKnowledgeStatus.DONE,
                    characterStatus = ChapterKnowledgeStatus.FAILED,
                    attemptCount = 2,
                    lastError = null,
                    updatedAt = 10L,
                    eventStatus = ChapterKnowledgeStatus.EMPTY_CONFIRMED,
                ),
            ),
        )

        repo.confirmEmptyCharacters("book1", 2)

        val repaired = statusDao.forChapter("book1", 2)!!
        assertEquals(ChapterKnowledgeStatus.EMPTY_CONFIRMED, repaired.characterStatus)
        assertEquals(ChapterKnowledgeStatus.DONE, repaired.summaryStatus)
        assertEquals(ChapterKnowledgeStatus.EMPTY_CONFIRMED, repaired.eventStatus)
        assertEquals(2, repaired.attemptCount)
    }

    @Test fun isChapterCompleteRequiresBothSummaryAndCharacterDone() = runBlocking {
        val (repo, _, _) = newRepo()
        assertFalse(repo.isChapterComplete("book1", 0)) // 还没抽取过
        repo.saveExtraction("book1", 0, ExtractPrompts.parse("SUMMARY: 摘要\nCHARS: 无"), "m")
        assertTrue(repo.isChapterComplete("book1", 0)) // 摘要 DONE + 人物 EMPTY_CONFIRMED，算完成
    }

    @Test fun isChapterCompleteIsFalseWhenCharsLineWasMissing() = runBlocking {
        val (repo, _, _) = newRepo()
        repo.saveExtraction("book1", 0, ExtractPrompts.parse("SUMMARY: 摘要"), "m") // 没写 CHARS 行
        assertFalse(repo.isChapterComplete("book1", 0)) // 人物那部分标记 FAILED，整章不算完成
    }

    @Test fun isChapterCompleteIsFalseWhenVersionDoesNotMatch() = runBlocking {
        val (repo, _, _) = newRepo()
        repo.saveExtraction("book1", 0, ExtractPrompts.parse("SUMMARY: 摘要\nCHARS: 无"), "m", promptVersion = 1, schemaVersion = 1)
        assertTrue(repo.isChapterComplete("book1", 0, promptVersion = 1, schemaVersion = 1))
        assertFalse(repo.isChapterComplete("book1", 0, promptVersion = 2, schemaVersion = 1)) // 提示词版本号对不上
    }

    @Test fun saveExtractionBumpsRevisionEachTime() = runBlocking {
        val (repo, _, _) = newRepo()
        assertEquals(0L, repo.revisionFor("book1"))
        repo.saveExtraction("book1", 0, ExtractPrompts.parse("SUMMARY: 摘要\nCHARS: 无"), "m")
        assertEquals(1L, repo.revisionFor("book1"))
        repo.saveExtraction("book1", 1, ExtractPrompts.parse("SUMMARY: 摘要2\nCHARS: 无"), "m")
        assertEquals(2L, repo.revisionFor("book1"))
        // 同一章被重新抽取覆盖，章节数没变但内容变了——修订号应该照样往上加，不是只看章节数
        repo.saveExtraction("book1", 0, ExtractPrompts.parse("SUMMARY: 改过的摘要\nCHARS: 无"), "m")
        assertEquals(3L, repo.revisionFor("book1"))
    }

    @Test fun recordChapterFailureIncrementsAttemptCountAndKeepsErrorMessage() = runBlocking {
        val (repo, _, statusDao) = newRepo()
        repo.recordChapterFailure("book1", 5, "m", "网络超时")
        val s1 = statusDao.forChapter("book1", 5)!!
        assertEquals(1, s1.attemptCount)
        assertEquals("网络超时", s1.lastError)
        assertEquals(ChapterKnowledgeStatus.FAILED, s1.summaryStatus)

        repo.recordChapterFailure("book1", 5, "m", "又失败了")
        assertEquals(2, statusDao.forChapter("book1", 5)!!.attemptCount) // 次数累加，不是覆盖成1
    }

    @Test fun resetChapterStatusClearsStatusRowForRetry() = runBlocking {
        val (repo, _, statusDao) = newRepo()
        repo.recordChapterFailure("book1", 3, "m", "失败")
        assertEquals(1, statusDao.forChapter("book1", 3)!!.attemptCount)
        repo.resetChapterStatus("book1", 3)
        assertNull(statusDao.forChapter("book1", 3))
    }

    @Test fun extractorVersionConstantsAreUsedAsDefaults() = runBlocking {
        val (repo, _, statusDao) = newRepo()
        repo.saveExtraction("book1", 0, ExtractPrompts.parse("SUMMARY: 摘要\nCHARS: 无"), "m")
        val s = statusDao.forChapter("book1", 0)!!
        assertEquals(ChapterExtractor.PROMPT_VERSION, s.promptVersion)
        assertEquals(ChapterExtractor.SCHEMA_VERSION, s.schemaVersion)
    }

    @Test fun eventStatusCanConfirmEmptyChapter() = runBlocking {
        val (repo, _, statusDao) = newRepo()
        repo.saveExtraction(
            "book1",
            0,
            ExtractPrompts.parse("SUMMARY: 环境说明\nCHARS: 无"),
            "m",
            eventStatus = ChapterKnowledgeStatus.EMPTY_CONFIRMED,
        )
        assertEquals(
            ChapterKnowledgeStatus.EMPTY_CONFIRMED,
            statusDao.forChapter("book1", 0)!!.eventStatus,
        )
    }

    @Test fun failedZeroEventBackfillPreservesKnownSummaryStatus() = runBlocking {
        val (repo, _, statusDao) = newRepo()
        repo.saveExtraction(
            "book1",
            0,
            ExtractPrompts.parse("SUMMARY: 已有摘要\nCHARS: 无"),
            "m",
        )
        repo.recordChapterFailure("book1", 0, "m", "事件补抽超时")
        val status = statusDao.forChapter("book1", 0)!!
        assertEquals(ChapterKnowledgeStatus.DONE, status.summaryStatus)
        assertEquals(ChapterKnowledgeStatus.EMPTY_CONFIRMED, status.characterStatus)
        assertEquals(ChapterKnowledgeStatus.LEGACY_UNKNOWN, status.eventStatus)
        assertEquals(2, status.attemptCount)
    }

    // ── completedChapterIndices（P1 调度器重写用的批量查询） ──

    @Test fun completedChapterIndicesOnlyIncludesFullyCompleteChapters() = runBlocking {
        val (repo, _, _) = newRepo()
        repo.saveExtraction("book1", 0, ExtractPrompts.parse("SUMMARY: 摘要\nCHARS: 无"), "m") // 完成
        repo.saveExtraction("book1", 1, ExtractPrompts.parse("SUMMARY: 摘要"), "m") // 人物FAILED，不算完成
        repo.recordChapterFailure("book1", 2, "m", "出错了") // 整章失败，不算完成
        val completed = repo.completedChapterIndices("book1")
        assertEquals(setOf(0), completed)
    }

    @Test fun completedChapterIndicesExcludesWrongVersion() = runBlocking {
        val (repo, _, _) = newRepo()
        repo.saveExtraction("book1", 0, ExtractPrompts.parse("SUMMARY: 摘要\nCHARS: 无"), "m", promptVersion = 1, schemaVersion = 1)
        assertEquals(setOf(0), repo.completedChapterIndices("book1", promptVersion = 1, schemaVersion = 1))
        assertEquals(emptySet<Int>(), repo.completedChapterIndices("book1", promptVersion = 2, schemaVersion = 1))
    }

    @Test fun completedChapterIndicesOnNewBookIsEmpty() = runBlocking {
        val (repo, _, _) = newRepo()
        assertTrue(repo.completedChapterIndices("newbook").isEmpty())
    }

    // ── 第二轮复核修复新增：summaryCompletedChapterIndices / characterCompletedChapterIndices ──

    @Test fun summaryCompletedIncludesChapterEvenWhenCharacterFailed() = runBlocking {
        val (repo, _, _) = newRepo()
        repo.saveExtraction("book1", 0, ExtractPrompts.parse("SUMMARY: 摘要"), "m") // 摘要成功，人物漏写FAILED
        assertEquals(setOf(0), repo.summaryCompletedChapterIndices("book1"))
        assertEquals(emptySet<Int>(), repo.characterCompletedChapterIndices("book1")) // 人物没达标
    }

    @Test fun characterCompletedIncludesEmptyConfirmedChapters() = runBlocking {
        val (repo, _, _) = newRepo()
        repo.saveExtraction("book1", 0, ExtractPrompts.parse("SUMMARY: 摘要\nCHARS: 无"), "m") // 明确无人物
        assertEquals(setOf(0), repo.characterCompletedChapterIndices("book1"))
    }

    @Test fun summaryAndCharacterCompletedBothEmptyOnFailedChapter() = runBlocking {
        val (repo, _, _) = newRepo()
        repo.recordChapterFailure("book1", 0, "m", "出错了")
        assertTrue(repo.summaryCompletedChapterIndices("book1").isEmpty())
        assertTrue(repo.characterCompletedChapterIndices("book1").isEmpty())
    }
}
