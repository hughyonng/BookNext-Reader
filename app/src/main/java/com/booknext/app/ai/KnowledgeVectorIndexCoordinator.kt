package com.booknext.app.ai

import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.repository.KnowledgePassageStore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class KnowledgeVectorIndexPhase {
    IDLE,
    RUNNING,
    DONE,
    FAILED,
    CANCELLED,
}

data class KnowledgeVectorIndexProgress(
    val bookId: String,
    val phase: KnowledgeVectorIndexPhase = KnowledgeVectorIndexPhase.IDLE,
    val donePassages: Int = 0,
    val totalPassages: Int = 0,
    val indexedPassages: Int = 0,
    val message: String = "",
) {
    val fraction: Float
        get() = if (totalPassages <= 0) 0f else {
            (donePassages.toFloat() / totalPassages).coerceIn(0f, 1f)
        }
}

data class KnowledgeVectorIndexAvailability(
    val enabled: Boolean = false,
    val model: VectorModelOption? = null,
    val modelReady: Boolean = false,
) {
    val usable: Boolean get() = enabled && modelReady && model != null
}

/**
 * 给已经建完知识库的旧书单独补建 passage/FTS 和向量索引。
 *
 * 这个流程不调用在线 AI，只读取本机正文、生成 embedding 并写入
 * knowledge_search.db。任务跟随应用进程，不跟随知识库详情页。
 */
@Singleton
class KnowledgeVectorIndexCoordinator @Inject constructor(
    private val stateDao: KnowledgeBuildStateDao,
    private val passageStore: KnowledgePassageStore,
    private val indexer: KnowledgeVectorIndexer,
    private val settings: VectorSettings,
    private val modelStore: VectorModelStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val activeBookId = AtomicReference<String?>(null)
    private val _progress = MutableStateFlow<Map<String, KnowledgeVectorIndexProgress>>(emptyMap())
    val progress: StateFlow<Map<String, KnowledgeVectorIndexProgress>> = _progress

    fun start(bookId: String, chapters: List<BookChapter>) {
        if (bookId.isBlank() || chapters.isEmpty()) return
        if (jobs[bookId]?.isActive == true) return
        val previous = activeBookId.getAndSet(bookId)
        if (previous != null && previous != bookId) cancel(previous, "已切换到另一本书")
        update(bookId) {
            it.copy(
                phase = KnowledgeVectorIndexPhase.RUNNING,
                donePassages = 0,
                totalPassages = 0,
                indexedPassages = 0,
                message = "正在检查原文段落和章节身份",
            )
        }
        jobs[bookId] = scope.launch {
            try {
                val model = VectorModels.byId(settings.modelId.value)
                    ?: error("没有选择向量模型")
                if (!settings.enabled.value) error("请先在设置中启用向量检索")
                if (!modelStore.isReady(model)) {
                    error("请先下载 ${model.label}")
                }
                val previousIdentities = stateDao.identitiesFor(bookId)
                val identities = ChapterIdentityPlanner.plan(bookId, previousIdentities, chapters)
                stateDao.replaceIdentities(bookId, identities)
                update(bookId) {
                    it.copy(message = "正在建立原文段落索引")
                }
                passageStore.indexBook(bookId, chapters, identities)
                update(bookId) {
                    it.copy(message = "正在生成 ${model.label} 向量")
                }
                val indexed = indexer.indexBook(bookId, chapters, identities) { done, total ->
                    update(bookId) {
                        it.copy(
                            donePassages = done,
                            totalPassages = total,
                            message = if (total > 0) "正在编码 $done/$total 个向量块" else "正在生成向量",
                        )
                    }
                }
                update(bookId) {
                    it.copy(
                        phase = KnowledgeVectorIndexPhase.DONE,
                        indexedPassages = indexed,
                        message = if (indexed > 0) "已建立 $indexed 个向量块" else "索引已是最新",
                    )
                }
            } catch (e: CancellationException) {
                update(bookId) {
                    it.copy(
                        phase = KnowledgeVectorIndexPhase.CANCELLED,
                        message = "已停止建立向量索引",
                    )
                }
                throw e
            } catch (e: Throwable) {
                update(bookId) {
                    it.copy(
                        phase = KnowledgeVectorIndexPhase.FAILED,
                        message = e.message ?: "建立向量索引失败",
                    )
                }
            } finally {
                jobs.remove(bookId)
                activeBookId.compareAndSet(bookId, null)
            }
        }
    }

    fun cancel(bookId: String, message: String = "已停止建立向量索引") {
        // 不在 cancel 时先移除 jobs：旧协程还要经过 finally；提前移除会让用户马上重开时，
        // 旧协程的 finally 误删新任务。等旧任务真正结束后由 finally 清理。
        val running = jobs[bookId]
        running?.cancel()
        if (running == null) activeBookId.compareAndSet(bookId, null)
        update(bookId) {
            it.copy(
                phase = KnowledgeVectorIndexPhase.CANCELLED,
                message = message,
            )
        }
    }

    /** 重建知识库前取消向量任务并移除旧进度；协程仍由 finally 负责释放 jobs 槽位。 */
    fun resetForRebuild(bookId: String) {
        jobs[bookId]?.cancel()
        if (jobs[bookId]?.isActive != true) activeBookId.compareAndSet(bookId, null)
        _progress.update { it - bookId }
    }

    private fun update(
        bookId: String,
        transform: (KnowledgeVectorIndexProgress) -> KnowledgeVectorIndexProgress,
    ) {
        _progress.update { current ->
            current + (bookId to transform(current[bookId] ?: KnowledgeVectorIndexProgress(bookId)))
        }
    }
}
