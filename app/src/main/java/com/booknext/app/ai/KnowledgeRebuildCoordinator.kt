package com.booknext.app.ai

import android.content.Context
import androidx.work.WorkManager
import com.booknext.app.data.repository.KnowledgeDerivedDataCleaner
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 协调“停止旧任务、清空派生知识、允许从头重新建立”的唯一入口。 */
@Singleton
class KnowledgeRebuildCoordinator @Inject constructor(
    private val scheduler: BookKnowledgeScheduler,
    private val vectorIndex: KnowledgeVectorIndexCoordinator,
    private val cleaner: KnowledgeDerivedDataCleaner,
    @ApplicationContext private val context: Context,
) {
    private val mutex = Mutex()

    suspend fun clearForRebuild(bookId: String) = mutex.withLock {
        require(bookId.isNotBlank()) { "bookId 不能为空" }
        scheduler.resetForRebuild(bookId)
        vectorIndex.resetForRebuild(bookId)
        cancelForegroundWork(bookId)
        cleaner.clear(bookId)
    }

    private suspend fun cancelForegroundWork(bookId: String) {
        try {
            withContext(Dispatchers.IO) {
                WorkManager.getInstance(context)
                    .cancelUniqueWork("kb_build_$bookId")
                    .result
                    .get(5, TimeUnit.SECONDS)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            android.util.Log.w("BookNext", "取消知识库前台任务失败；调度器世代已作废旧任务", e)
        }
    }
}
