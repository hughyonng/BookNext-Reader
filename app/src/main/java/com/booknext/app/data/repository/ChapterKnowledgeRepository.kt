package com.booknext.app.data.repository

import com.booknext.app.ai.BookScale
import com.booknext.app.ai.CharacterCard
import com.booknext.app.ai.CharacterMerger
import com.booknext.app.ai.ChapterExtractor
import com.booknext.app.ai.ExtractPrompts
import com.booknext.app.ai.LayerPlan
import com.booknext.app.ai.SpoilerGuard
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
 *
 * 2026-12-05 A7 复核修复新增：章节知识抽取状态表（[ChapterKnowledgeStatusEntity]，见
 * [statusFor]/[isChapterComplete]/[recordChapterFailure]）——之前「这一章完成没完成」只看
 * `chapter_summaries` 有没有一行，没法区分摘要和人物哪个真的成功，没法限制重试次数，重启应用就丢失
 * 失败记录；[saveExtraction] 现在按 [ExtractPrompts.ChapterExtraction.sawCharsLine]/
 * [ExtractPrompts.ChapterExtraction.charsExplicitlyEmpty] 区分"模型漏写 CHARS 行"和"模型明确表示
 * 这一章没有人物"——只有后者才允许真的清空旧的人物记录，前者保留旧数据、标记不完整等重试，避免
 * "摘要有了、人物却被静默清空"这种数据损坏。知识库修订号（[revisionFor]，见
 * [BookKnowledgeRevisionDao]）给工具结果缓存键用：知识库内容变了（哪怕章节数没变，比如某一章
 * 被重新抽取覆盖），修订号就会变，旧缓存自动失效。
 */
@Singleton
class ChapterKnowledgeRepository @Inject constructor(
    private val summaryDao: ChapterSummaryDao,
    private val characterDao: ChapterCharacterDao,
    private val layerDao: ChapterLayerSummaryDao,
    private val placeDao: ChapterPlaceDao,
    private val statusDao: ChapterKnowledgeStatusDao,
    private val revisionDao: BookKnowledgeRevisionDao,
) {
    /**
     * 存一章的抽取结果：摘要覆盖写（同章再存一次就是最新结果，供以后换模型重新抽取）；
     * 人物怎么写要看情况（2026-12-05 修复，见类注释）：
     * - 这次合并后有抽到人物 → 整章替换（这一章的旧记录全删，换成这次抽到的——避免模型这次没认到
     *   某个人时，旧的那条记录一直错误地留着）；
     * - 没抽到人物，但模型明确写了"CHARS: 无"（[ExtractPrompts.ChapterExtraction.charsExplicitlyEmpty]）
     *   → 才真的清空，标记"确认为空"；
     * - 没抽到人物，模型也没写"无"（大概率是漏写了整行格式）→ 不动旧记录，标记"失败待重试"。
     * [extraction.places] 为空时不动旧地点记录，理由和人物一致，但地点目前没有"确认为空"的格式约定，
     * 统一用"有内容才替换"这条更简单的规则（地点误删的后果远小于人物，暂不单独做三态判断）。
     */
    suspend fun saveExtraction(
        bookId: String,
        chapterIndex: Int,
        extraction: ExtractPrompts.ChapterExtraction,
        model: String,
        promptVersion: Int = ChapterExtractor.PROMPT_VERSION,
        schemaVersion: Int = ChapterExtractor.SCHEMA_VERSION,
        countAttempt: Boolean = true,
        eventStatus: String = ChapterKnowledgeStatus.LEGACY_UNKNOWN,
    ) {
        if (bookId.isBlank()) return
        if (extraction.summary.isNotBlank()) {
            summaryDao.upsertAll(listOf(ChapterSummaryEntity(bookId, chapterIndex, extraction.summary, model)))
        }
        val merged = CharacterMerger.mergeWithinChapter(extraction.characters)
        val characterStatus = when {
            merged.isNotEmpty() -> {
                characterDao.replaceChapter(bookId, chapterIndex, merged.map { ChapterCharacterEntity(bookId, chapterIndex, it.name, it.note) })
                ChapterKnowledgeStatus.DONE
            }
            extraction.charsExplicitlyEmpty -> {
                // 模型明确表示这一章没有人物，才真的清空（如果这一章之前因为别的模型误判留了旧记录，这里纠正）
                characterDao.replaceChapter(bookId, chapterIndex, emptyList())
                ChapterKnowledgeStatus.EMPTY_CONFIRMED
            }
            else -> ChapterKnowledgeStatus.FAILED // 没抽到也没确认为空：保留旧记录不动，标记待重试
        }
        if (extraction.places.isNotEmpty()) {
            val places = extraction.places.map { it.trim() }.filter { it.isNotBlank() }.distinct()
            placeDao.replaceChapter(bookId, chapterIndex, places.map { ChapterPlaceEntity(bookId, chapterIndex, it) })
        }
        val summaryStatus = if (extraction.summary.isNotBlank()) ChapterKnowledgeStatus.DONE else ChapterKnowledgeStatus.FAILED
        val prevAttempts = statusDao.forChapter(bookId, chapterIndex)?.attemptCount ?: 0
        statusDao.upsertAll(listOf(ChapterKnowledgeStatusEntity(
            bookId = bookId, chapterIndex = chapterIndex, promptVersion = promptVersion, schemaVersion = schemaVersion,
            model = model, summaryStatus = summaryStatus, characterStatus = characterStatus,
            attemptCount = prevAttempts + if (countAttempt) 1 else 0,
            lastError = null,
            updatedAt = System.currentTimeMillis(),
            eventStatus = eventStatus,
        )))
        revisionDao.bump(bookId)
    }

    /**
     * 调用本身失败（网络/超时/模型未配置）时记一笔——和上面"调用成功但没抽到东西"是两种不同的失败
     * （见 [ChapterExtractor] 类注释），不动已有的摘要/人物数据，只记尝试次数和错误信息，供调度器
     * 判断是否到了重试上限、供界面显示"第 N 章失败"。
     */
    suspend fun recordChapterFailure(
        bookId: String,
        chapterIndex: Int,
        model: String,
        errorMessage: String?,
        promptVersion: Int = ChapterExtractor.PROMPT_VERSION,
        schemaVersion: Int = ChapterExtractor.SCHEMA_VERSION,
        eventStatus: String = ChapterKnowledgeStatus.LEGACY_UNKNOWN,
    ) {
        if (bookId.isBlank()) return
        val previous = statusDao.forChapter(bookId, chapterIndex)
        val prevAttempts = previous?.attemptCount ?: 0
        val preservedSummary = previous?.summaryStatus?.takeIf {
            it == ChapterKnowledgeStatus.DONE || it == ChapterKnowledgeStatus.EMPTY_CONFIRMED
        } ?: ChapterKnowledgeStatus.FAILED
        val preservedCharacters = previous?.characterStatus?.takeIf {
            it == ChapterKnowledgeStatus.DONE || it == ChapterKnowledgeStatus.EMPTY_CONFIRMED
        } ?: ChapterKnowledgeStatus.FAILED
        val preservedEvent = if (eventStatus == ChapterKnowledgeStatus.LEGACY_UNKNOWN) {
            previous?.eventStatus ?: eventStatus
        } else {
            eventStatus
        }
        statusDao.upsertAll(listOf(ChapterKnowledgeStatusEntity(
            bookId = bookId, chapterIndex = chapterIndex, promptVersion = promptVersion, schemaVersion = schemaVersion,
            model = model, summaryStatus = preservedSummary, characterStatus = preservedCharacters,
            attemptCount = prevAttempts + 1, lastError = errorMessage, updatedAt = System.currentTimeMillis(),
            eventStatus = preservedEvent,
        )))
    }

    suspend fun statusFor(bookId: String, chapterIndex: Int) = statusDao.forChapter(bookId, chapterIndex)

    suspend fun statusesFor(bookId: String) = statusDao.forBook(bookId)

    /** V2 结构化结果里没有人物标签本身就是明确的空集合，用于修正旧桥接逻辑留下的伪失败状态。 */
    suspend fun confirmEmptyCharacters(bookId: String, chapterIndex: Int) {
        val previous = statusDao.forChapter(bookId, chapterIndex) ?: return
        if (previous.characterStatus == ChapterKnowledgeStatus.EMPTY_CONFIRMED) return
        statusDao.upsertAll(
            listOf(
                previous.copy(
                    characterStatus = ChapterKnowledgeStatus.EMPTY_CONFIRMED,
                    updatedAt = System.currentTimeMillis(),
                ),
            ),
        )
    }

    /** 旧版零事件章节中，尚未得到 EVENT 或 NO_EVENTS 明确确认的章节。 */
    suspend fun zeroEventChaptersNeedingConfirmation(bookId: String): Set<Int> =
        statusDao.zeroEventChaptersNeedingConfirmation(bookId).toSet()

    /** 这一章是不是真的完成了（版本号匹配、摘要和人物都不是 pending/failed）——调度器据此判断要不要跳过，
     * 不再只看 `chapter_summaries` 有没有一行 */
    suspend fun isChapterComplete(bookId: String, chapterIndex: Int, promptVersion: Int = ChapterExtractor.PROMPT_VERSION, schemaVersion: Int = ChapterExtractor.SCHEMA_VERSION): Boolean {
        val s = statusDao.forChapter(bookId, chapterIndex) ?: return false
        if (s.promptVersion != promptVersion || s.schemaVersion != schemaVersion) return false
        val summaryOk = s.summaryStatus == ChapterKnowledgeStatus.DONE
        val charOk = s.characterStatus == ChapterKnowledgeStatus.DONE || s.characterStatus == ChapterKnowledgeStatus.EMPTY_CONFIRMED
        return summaryOk && charOk
    }

    /**
     * 2026-12-05 A7 复核修复新增（优先级1 调度器重写用）：一次性批量查出这本书所有"真正完成"的章节号
     * 集合——调度器按锚点顺序遍历章节时用这个集合做跳过判断，不用对每一章单独查一次数据库
     * （和旧版 `summariesFor(bookId).map { it.chapterIndex }.toSet()` 一样是一次批量查询，
     * 只是现在按 [isChapterComplete] 的口径，摘要和人物都要达标才算完成，不再只看摘要表）。
     */
    suspend fun completedChapterIndices(bookId: String, promptVersion: Int = ChapterExtractor.PROMPT_VERSION, schemaVersion: Int = ChapterExtractor.SCHEMA_VERSION): Set<Int> =
        statusDao.forBook(bookId).filter { s ->
            s.promptVersion == promptVersion && s.schemaVersion == schemaVersion &&
                s.summaryStatus == ChapterKnowledgeStatus.DONE &&
                (s.characterStatus == ChapterKnowledgeStatus.DONE || s.characterStatus == ChapterKnowledgeStatus.EMPTY_CONFIRMED)
        }.map { it.chapterIndex }.toSet()

    /**
     * 2026-12-05 第二轮复核修复新增：[completedChapterIndices] 要求摘要和人物都达标，对只需要
     * 其中一项的工具（前情提要只用摘要、人物关系只用人物表）偏严格——一章摘要成功但人物那一块因为
     * 模型漏写格式暂时失败时，[completedChapterIndices] 会把这一章整体排除在外，RECAP 工具因此会
     * 多余地退回原文抽样，即便摘要本身是完整可用的。这里拆成两个更细粒度的集合，各工具按自己真正
     * 依赖的那一项判断覆盖，不被另一项的失败拖累。
     */
    suspend fun summaryCompletedChapterIndices(bookId: String, promptVersion: Int = ChapterExtractor.PROMPT_VERSION, schemaVersion: Int = ChapterExtractor.SCHEMA_VERSION): Set<Int> =
        statusDao.forBook(bookId).filter { s ->
            s.promptVersion == promptVersion && s.schemaVersion == schemaVersion && s.summaryStatus == ChapterKnowledgeStatus.DONE
        }.map { it.chapterIndex }.toSet()

    suspend fun characterCompletedChapterIndices(bookId: String, promptVersion: Int = ChapterExtractor.PROMPT_VERSION, schemaVersion: Int = ChapterExtractor.SCHEMA_VERSION): Set<Int> =
        statusDao.forBook(bookId).filter { s ->
            s.promptVersion == promptVersion && s.schemaVersion == schemaVersion &&
                (s.characterStatus == ChapterKnowledgeStatus.DONE || s.characterStatus == ChapterKnowledgeStatus.EMPTY_CONFIRMED)
        }.map { it.chapterIndex }.toSet()

    /** 这本书知识库的当前修订号；没写过任何章节时是 0 */
    suspend fun revisionFor(bookId: String): Long = revisionDao.revisionFor(bookId) ?: 0L

    /** 用户单独重试某一失败章节时调用——清掉这一章的状态记录（不动已经存在的摘要/人物），
     * 调度器下次经过这一章会重新抽取并按 [saveExtraction] 的规则覆盖 */
    suspend fun resetChapterStatus(bookId: String, chapterIndex: Int) = statusDao.clearChapter(bookId, chapterIndex)

    suspend fun summariesFor(bookId: String): List<ChapterSummaryEntity> = summaryDao.forBook(bookId)

    /** 防剧透：只用已读到的章节（<=chapter）的摘要，供 B5 分层摘要/前情提要用 */
    suspend fun summariesUpTo(bookId: String, chapter: Int): List<ChapterSummaryEntity> = summaryDao.forBookUpTo(bookId, chapter)

    suspend fun summaryCount(bookId: String): Int = summaryDao.countForBook(bookId)

    suspend fun rawCharactersFor(bookId: String): List<ChapterCharacterEntity> = characterDao.forBook(bookId)

    suspend fun rawPlacesFor(bookId: String): List<ChapterPlaceEntity> = placeDao.forBook(bookId)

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
     * B8：人物 + 地点合在一起的「已知实体表」（名字 + 首次出场章节），给
     * [SpoilerGuard.unreadMentions] 扫描用。故意用全书范围（不按 uptoChapter 过滤）——要判断「后面才
     * 出现」就得知道全书的首次出场章节。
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
     * 还没凑够一层的那几章）用逐章摘要补上。供 B7 全书类工具接线时直接用，不用自己拼。 */
    suspend fun recapMaterial(bookId: String, uptoChapter: Int): List<String> =
        assembleRecapMaterial(layerDao.forBookUpTo(bookId, uptoChapter), summaryDao.forBookUpTo(bookId, uptoChapter))

    suspend fun clear(bookId: String) {
        summaryDao.clearBook(bookId)
        characterDao.clearBook(bookId)
        layerDao.clearBook(bookId)
        placeDao.clearBook(bookId)
        statusDao.clearBook(bookId)
        revisionDao.clearBook(bookId)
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
