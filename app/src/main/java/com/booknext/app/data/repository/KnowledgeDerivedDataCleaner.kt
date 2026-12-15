package com.booknext.app.data.repository

import androidx.room.withTransaction
import com.booknext.app.data.local.db.AppDatabase
import com.booknext.app.data.local.db.ChapterSourceMetaDao
import com.booknext.app.data.local.db.EntityAttributeDao
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeDependencyDao
import com.booknext.app.data.local.db.KnowledgeEntityGraphDao
import com.booknext.app.data.local.db.KnowledgeEventGraphDao
import com.booknext.app.data.local.db.KnowledgeExtractionAttemptDao
import com.booknext.app.data.local.db.KnowledgeLocalPassDao
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/**
 * 只清理一本书的派生知识，不触碰 books、阅读进度、批注和书签。
 *
 * 主库先在一个事务内清空，随后清理独立的全文、段落和向量索引。外部索引清理失败时仍会上报，
 * 让调用方停止重新建库，避免留下旧知识继续参与检索。
 */
@Singleton
class KnowledgeDerivedDataCleaner @Inject constructor(
    private val database: AppDatabase,
    private val chapterKnowledge: ChapterKnowledgeRepository,
    private val entityDao: KnowledgeEntityGraphDao,
    private val eventDao: KnowledgeEventGraphDao,
    private val dependencyDao: KnowledgeDependencyDao,
    private val localPassDao: KnowledgeLocalPassDao,
    private val attemptDao: KnowledgeExtractionAttemptDao,
    private val sourceMetaDao: ChapterSourceMetaDao,
    private val attributeDao: EntityAttributeDao,
    private val stateDao: KnowledgeBuildStateDao,
    private val searchIndexer: KnowledgeSearchIndexer,
    private val passageStore: KnowledgePassageStore,
    private val vectorStore: KnowledgeVectorStore,
) {
    suspend fun clear(bookId: String) {
        require(bookId.isNotBlank()) { "bookId 不能为空" }
        database.withTransaction {
            KnowledgeCorrectionJournal(database.openHelper.writableDatabase).clear(bookId)
            database.queueKnowledgeIndex(bookId, emptyList())
            database.openHelper.writableDatabase.execSQL("DELETE FROM kb_dirty WHERE book=?", arrayOf(bookId))
            dependencyDao.clearDependencies(bookId)
            dependencyDao.clearBlocks(bookId)

            localPassDao.clearForBook(bookId)
            attemptDao.clearForBook(bookId)

            eventDao.clearParticipantsForBook(bookId)
            eventDao.clearSourcesForBook(bookId)
            eventDao.clearLinksForBook(bookId)
            eventDao.clearFacts(bookId)
            eventDao.clearEvents(bookId)

            entityDao.clearMentions(bookId)
            entityDao.clearAliases(bookId)
            entityDao.clearSuspectedLinks(bookId)
            entityDao.clearEvidence(bookId)
            entityDao.clearEntities(bookId)
            attributeDao.clearBook(bookId)
            database.knowledgeAliasResolutionDao().clearForBook(bookId)

            chapterKnowledge.clear(bookId)
            sourceMetaDao.deleteForBook(bookId)

            stateDao.clearEvents(bookId)
            stateDao.clearState(bookId)
            stateDao.clearIdentities(bookId)
        }

        val failures = mutableListOf<String>()
        clearExternal("全文索引", failures) { searchIndexer.deleteBook(bookId) }
        clearExternal("段落索引", failures) { passageStore.deleteBook(bookId) }
        clearExternal("向量索引", failures) { vectorStore.deleteBook(bookId) }
        if (failures.isNotEmpty()) {
            error("主知识数据已清除，但${failures.joinToString("、")}清理失败，请重试")
        }
    }

    private suspend fun clearExternal(
        label: String,
        failures: MutableList<String>,
        block: suspend () -> Unit,
    ) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            android.util.Log.e("BookNext", "$label 清理失败", e)
            failures += label
        }
    }
}
