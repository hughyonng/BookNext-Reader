package com.booknext.app.ui.reader

import android.content.Context
import com.booknext.app.ai.AiEngine
import com.booknext.app.ai.AiSettings
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.BookKnowledgeAutoStartPolicy
import com.booknext.app.ai.BookKnowledgeScheduler
import com.booknext.app.ai.BookScale
import com.booknext.app.ai.KnowledgeBuildProgress
import com.booknext.app.localai.LocalLlm
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.booknext.app.ai.KnowledgeBuildWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import android.util.Log

/** AI 读书页的知识库自动开工、恢复、在线确认与 GPU 安全策略。 */
@Singleton
class AiBookKnowledgeCoordinator @Inject constructor(
    private val settings: AiSettings,
    private val local: LocalLlm,
    private val engine: AiEngine,
    private val scheduler: BookKnowledgeScheduler,
    @ApplicationContext private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _offer = MutableStateFlow<Int?>(null)
    val offer: StateFlow<Int?> = _offer
    val progress: StateFlow<Map<String, KnowledgeBuildProgress>> = scheduler.progress

    private var bookId = ""
    private var title = ""
    private var author = ""
    private var offered = false

    fun open(bookId: String, title: String, author: String) {
        this.bookId = bookId
        this.title = title
        this.author = author
        offered = false
        _offer.value = null
    }

    fun onChapters(chapters: List<BookChapter>, source: AiSource, currentChapter: Int) {
        if (bookId.isBlank() || chapters.isEmpty() || offered) return
        if (BookKnowledgeAutoStartPolicy.shouldAutoStart(source, localUsesGpu())) {
            resume(chapters, source, currentChapter)
        } else if (source == AiSource.CLOUD) {
            offered = true
            scope.launch {
                val pending = scheduler.pendingChapterCount(bookId, chapters.size)
                if (pending > 0) _offer.value = pending
            }
        } else {
            // GPU 本机模型不做后台自动整理：LiteRT GPU 初始化会和阅读页绘制争用显卡 fence。
            offered = true
        }
    }

    fun onSourceChanged(chapters: List<BookChapter>, source: AiSource, currentChapter: Int) {
        if (bookId.isNotBlank()) scheduler.cancel(bookId)
        offered = false
        _offer.value = null
        onChapters(chapters, source, currentChapter)
    }

    fun pauseForUserRequest() {
        if (bookId.isNotBlank()) {
            scheduler.pauseForUserRequest(bookId)
            runCatching { WorkManager.getInstance(context).cancelUniqueWork("kb_build_$bookId") }
                .onFailure { Log.e(TAG, "暂停知识库后台任务失败", it) }
        }
    }

    fun pauseByUser() {
        if (bookId.isNotBlank()) {
            scheduler.pauseByUser(bookId)
            runCatching { WorkManager.getInstance(context).cancelUniqueWork("kb_build_$bookId") }
                .onFailure { Log.e(TAG, "取消知识库后台任务失败", it) }
        }
    }

    fun resumeAfterRequest(chapters: List<BookChapter>, source: AiSource, currentChapter: Int) =
        resume(chapters, source, currentChapter)

    fun confirm(chapters: List<BookChapter>, source: AiSource, currentChapter: Int) {
        _offer.value = null
        start(chapters, source, currentChapter)
    }

    fun dismiss() { _offer.value = null }

    suspend fun coveredV2ChapterCount(bookId: String): Int = scheduler.coveredV2ChapterCount(bookId)

    fun reset() {
        if (bookId.isNotBlank()) scheduler.cancel(bookId)
        offered = false
        _offer.value = null
    }

    private fun resume(chapters: List<BookChapter>, source: AiSource, currentChapter: Int) {
        if (bookId.isBlank() || chapters.isEmpty()) return
        if (!BookKnowledgeAutoStartPolicy.shouldAutoStart(source, localUsesGpu())) return
        scope.launch {
            val scale = BookScale.of(chapters.size)
            if (scheduler.shouldAutoResume(bookId, chapters, scale)) start(chapters, source, currentChapter)
        }
    }

    private fun start(chapters: List<BookChapter>, source: AiSource, currentChapter: Int) {
        if (bookId.isBlank() || chapters.isEmpty()) return
        val scale = BookScale.of(chapters.size)
        val id = bookId
        scheduler.start(id, title, author, chapters, scale, currentChapter) { feature ->
            engine.chat(source, feature = feature, bookKey = id)
        }
        if (source == AiSource.CLOUD) enqueueWorker(id)
    }

    private fun localUsesGpu(): Boolean = settings.localComputeMode.useGpu(local.model)

    private fun enqueueWorker(bookId: String) {
        runCatching {
            val data = Data.Builder().putString(KnowledgeBuildWorker.KEY_BOOK_ID, bookId).build()
            val request = OneTimeWorkRequestBuilder<KnowledgeBuildWorker>()
                .setInputData(data)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "kb_build_$bookId",
                ExistingWorkPolicy.KEEP,
                request,
            )
        }.onFailure { Log.e(TAG, "启动知识库后台任务失败；前台调度仍继续", it) }
    }

    private companion object {
        const val TAG = "BookNext"
    }
}
