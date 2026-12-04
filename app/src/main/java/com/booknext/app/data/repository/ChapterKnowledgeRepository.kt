package com.booknext.app.data.repository

import com.booknext.app.ai.BookScale
import com.booknext.app.ai.CharacterCard
import com.booknext.app.ai.CharacterMerger
import com.booknext.app.ai.ExtractPrompts
import com.booknext.app.ai.LayerPlan
import com.booknext.app.ai.SpoilerGuard
import com.booknext.app.data.local.db.ChapterCharacterDao
import com.booknext.app.data.local.db.ChapterCharacterEntity
import com.booknext.app.data.local.db.ChapterLayerSummaryDao
import com.booknext.app.data.local.db.ChapterLayerSummaryEntity
import com.booknext.app.data.local.db.ChapterPlaceDao
import com.booknext.app.data.local.db.ChapterPlaceEntity
import com.booknext.app.data.local.db.ChapterSummaryDao
import com.booknext.app.data.local.db.ChapterSummaryEntity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * B4：把 B2 [com.booknext.app.ai.ChapterExtractor] 对每一章抽取出来的结果落库——逐章摘要、
 * 逐章人物记录；跨章节的合并/排序/别名标注全部是 [CharacterMerger] 的纯函数逻辑，这里只负责存取。
 * 调用方（B6 后台调度）每抽完一章调一次 [saveExtraction]；B7 全书类工具改用知识库时，从这里查
 * 摘要列表和合并后的人物列表，不再临时抽样原文丢给模型。
 *
 * B5 新增：分层摘要（[saveLayerSummary]/[layerSummariesFor]/[layerSummariesUpTo]）——跨章节的
 * "怎么分层、哪些层能生成"是 [LayerPlan] 的纯函数逻辑，这里只负责存取和"挑出还没建的层"（[pendingLayers]，
 * 要查数据库里已有哪些层，所以不能是纯函数）；"前情提要"材料的组装（分层摘要 + 没凑够一层的尾部逐章摘要）
 * 是 [assembleRecapMaterial]，拆成纯函数方便单元测试。
 *
 * B8 新增：地点持久化（[saveExtraction] 一并存地点）和「已知实体表」（[knownEntities]）——给
 * [SpoilerGuard] 用的人物+地点首次出场章节列表，判断 AI 回答是否提到了用户还没读到的内容。
 */
@Singleton
class ChapterKnowledgeRepository @Inject constructor(
    private val summaryDao: ChapterSummaryDao,
    private val characterDao: ChapterCharacterDao,
    private val layerDao: ChapterLayerSummaryDao,
    private val placeDao: ChapterPlaceDao,
) {
    /**
     * 存一章的抽取结果：摘要覆盖写（同章再存一次就是最新结果，供以后换模型重新抽取）；
     * 人物整章替换（这一章的旧记录全删，换成这次抽到的——避免模型这次没认到某个人时，
     * 旧的那条记录一直错误地留着）。[extraction.summary] 为空时不动摘要表那一行（已有数据不清空）。
     */
    suspend fun saveExtraction(bookId: String, chapterIndex: Int, extraction: ExtractPrompts.ChapterExtraction, model: String) {
        if (bookId.isBlank()) return
        if (extraction.summary.isNotBlank()) {
            summaryDao.upsertAll(listOf(ChapterSummaryEntity(bookId, chapterIndex, extraction.summary, model)))
        }
        val merged = CharacterMerger.mergeWithinChapter(extraction.characters)
        characterDao.replaceChapter(bookId, chapterIndex, merged.map { ChapterCharacterEntity(bookId, chapterIndex, it.name, it.note) })
        val places = extraction.places.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        placeDao.replaceChapter(bookId, chapterIndex, places.map { ChapterPlaceEntity(bookId, chapterIndex, it) })
    }

    suspend fun summariesFor(bookId: String): List<ChapterSummaryEntity> = summaryDao.forBook(bookId)

    /** 防剧透：只用已读到的章节（<=chapter）的摘要，供 B5 分层摘要/前情提要用 */
    suspend fun summariesUpTo(bookId: String, chapter: Int): List<ChapterSummaryEntity> = summaryDao.forBookUpTo(bookId, chapter)

    suspend fun summaryCount(bookId: String): Int = summaryDao.countForBook(bookId)

    suspend fun mergedCharacters(bookId: String): List<CharacterMerger.MergedCharacter> =
        CharacterMerger.merge(characterDao.forBook(bookId))

    /** 防剧透：只用已读到的章节（<=chapter）算出的人物视图，供 B7/B9"人物关系""人物卡"用 */
    suspend fun mergedCharactersUpTo(bookId: String, chapter: Int): List<CharacterMerger.MergedCharacter> =
        CharacterMerger.merge(characterDao.forBookUpTo(bookId, chapter))

    /**
     * B9：人物卡——[text] 精确命中某个人物名字或别名时，组好卡片数据（主名字+别名列表）；不命中返回 null，
     * 交给界面显示"未收录"。[uptoChapter] 非空时按防剧透口径只用已读到的记录（人物卡默认总是这样，
     * 不像 AI 读书的"只用我读过的部分"是个开关——人物卡是事实性数据展示，不留"可能剧透"的后门）。
     */
    suspend fun characterCard(bookId: String, text: String, uptoChapter: Int? = null): CharacterCard.View? {
        val chars = if (uptoChapter != null) mergedCharactersUpTo(bookId, uptoChapter) else mergedCharacters(bookId)
        return CharacterCard.findHit(text, chars)
    }

    suspend fun mergedPlaces(bookId: String): List<CharacterMerger.MergedName> =
        CharacterMerger.mergeNames(placeDao.forBook(bookId).map { it.chapterIndex to it.name })

    /**
     * B8：人物 + 地点合在一起的「已知实体表」（名字 + 首次出场章节），给 [SpoilerGuard.unreadMentions]
     * 扫描 AI 回答用。故意用全书范围（不按 uptoChapter 过滤）——要判断「后面才出现」就得知道全书的首次出场章节。
     */
    suspend fun knownEntities(bookId: String): List<SpoilerGuard.KnownEntity> =
        combineKnownEntities(mergedCharacters(bookId), mergedPlaces(bookId))

    // ── B5：分层摘要 ──

    /** 存一层的综合摘要（覆盖写，按 bookId+layerIndex） */
    suspend fun saveLayerSummary(bookId: String, layerIndex: Int, range: IntRange, summary: String, model: String) {
        if (bookId.isBlank() || summary.isBlank()) return
        layerDao.upsertAll(listOf(ChapterLayerSummaryEntity(bookId, layerIndex, range.first, range.last, summary, model)))
    }

    suspend fun layerSummariesFor(bookId: String): List<ChapterLayerSummaryEntity> = layerDao.forBook(bookId)

    /** 防剧透：只要整层都在已读范围内的分层摘要 */
    suspend fun layerSummariesUpTo(bookId: String, chapter: Int): List<ChapterLayerSummaryEntity> = layerDao.forBookUpTo(bookId, chapter)

    /**
     * 按这本书的量级和当前已抽取的逐章摘要，挑出"材料已经凑齐、但还没生成过"的层，供 B6 后台调度逐层调
     * [com.booknext.app.ai.LayerSummarizer] 生成。返回层序号配对区间，序号就是将来存库时的 layerIndex。
     */
    suspend fun pendingLayers(bookId: String, scale: BookScale, chapterCount: Int): List<IndexedValue<IntRange>> {
        val allRanges = LayerPlan.layersFor(scale, chapterCount)
        if (allRanges.isEmpty()) return emptyList()
        val summarizedChapters = summaryDao.forBook(bookId).map { it.chapterIndex }.toSet()
        val readySet = LayerPlan.readyRanges(allRanges, summarizedChapters).toSet()
        val builtIndices = layerDao.layerIndicesFor(bookId).toSet()
        return allRanges.withIndex().filter { (index, range) -> index !in builtIndices && range in readySet }
    }

    /** 给已读到的章节组装"前情提要"材料：优先用分层摘要，分层摘要没覆盖到的尾部（通常是最新读到、
     * 还没攒够一层的那几章）用逐章摘要补上。供 B7 全书类工具接线时直接用，不用自己拼。 */
    suspend fun recapMaterial(bookId: String, uptoChapter: Int): List<String> =
        assembleRecapMaterial(layerDao.forBookUpTo(bookId, uptoChapter), summaryDao.forBookUpTo(bookId, uptoChapter))

    suspend fun clear(bookId: String) {
        summaryDao.clearBook(bookId)
        characterDao.clearBook(bookId)
        layerDao.clearBook(bookId)
        placeDao.clearBook(bookId)
    }

    companion object {
        /** 纯函数抽出来方便单元测试，不用起 Room 数据库：拼"前情提要"材料——分层摘要覆盖到哪一章
         * ([ChapterLayerSummaryEntity.endChapter] 最大值)，那之后的逐章摘要原样补上；不重复、不遗漏。
         * 两个参数都应该已经是按阅读进度过滤过的（调用方传 *UpTo 查出来的结果）。 */
        fun assembleRecapMaterial(
            layers: List<ChapterLayerSummaryEntity>,
            chapterSummaries: List<ChapterSummaryEntity>,
        ): List<String> {
            val coveredUpTo = layers.maxOfOrNull { it.endChapter } ?: -1
            val layerTexts = layers.sortedBy { it.layerIndex }.map { it.summary }
            val trailingTexts = chapterSummaries.filter { it.chapterIndex > coveredUpTo }.sortedBy { it.chapterIndex }.map { it.summary }
            return layerTexts + trailingTexts
        }

        /**
         * B8：把合并后的人物视图和地点视图拼成统一的已知实体表，拆成纯函数方便单元测试
         * （不用为了测这个组装逻辑去起 Room 数据库）。
         */
        fun combineKnownEntities(
            characters: List<CharacterMerger.MergedCharacter>,
            places: List<CharacterMerger.MergedName>,
        ): List<SpoilerGuard.KnownEntity> =
            characters.map { SpoilerGuard.KnownEntity(it.name, it.firstChapter) } +
                places.map { SpoilerGuard.KnownEntity(it.name, it.firstChapter) }
    }
}
