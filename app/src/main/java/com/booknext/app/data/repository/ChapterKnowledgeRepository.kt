package com.booknext.app.data.repository

import com.booknext.app.ai.CharacterMerger
import com.booknext.app.ai.ExtractPrompts
import com.booknext.app.data.local.db.ChapterCharacterDao
import com.booknext.app.data.local.db.ChapterCharacterEntity
import com.booknext.app.data.local.db.ChapterSummaryDao
import com.booknext.app.data.local.db.ChapterSummaryEntity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * B4：把 B2 [com.booknext.app.ai.ChapterExtractor] 对每一章抽取出来的结果落库——逐章摘要、
 * 逐章人物记录；跨章节的合并/排序/别名标注全部是 [CharacterMerger] 的纯函数逻辑，这里只负责存取。
 * 调用方（B6 后台调度）每抽完一章调一次 [saveExtraction]；B7 全书类工具改用知识库时，从这里查
 * 摘要列表和合并后的人物列表，不再临时抽样原文丢给模型。
 */
@Singleton
class ChapterKnowledgeRepository @Inject constructor(
    private val summaryDao: ChapterSummaryDao,
    private val characterDao: ChapterCharacterDao,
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

    suspend fun clear(bookId: String) {
        summaryDao.clearBook(bookId)
        characterDao.clearBook(bookId)
    }
}
