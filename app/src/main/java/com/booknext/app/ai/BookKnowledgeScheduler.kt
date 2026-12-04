package com.booknext.app.ai

import com.booknext.app.data.repository.ChapterKnowledgeRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import javax.inject.Inject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Singleton

/**
 * B6：整本书知识库的后台调度——打开一本书时，把 B2 逐章抽取和 B5 分层摘要按顺序跑完，存进
 * B4/B5 的表，不需要用户停在"问这本书"页面上等。
 *
 * 用自己的 [CoroutineScope]（[SupervisorJob] + [Dispatchers.Default]），和
 * [com.booknext.app.offline.OfflineTranslator] 同一个做法——这个类是 Hilt 单例，生命周期跟应用一样长，
 * 不跟着某个页面的 ViewModel 走；离开"AI 读书"页、切到阅读页甚至退到后台，这个任务都不中断
 * （计划书 17.2 原文"离线后台低优先级"里"后台"的落地：没有进程保活/系统级后台任务 API 可用，这里做到的
 * 是"不占用、不依赖任何页面的生命周期"，调用方可以随时离开当前页面而不打断它）。
 *
 * 不读 [AiSettings]/[AiEngine] 自己做"在线/离线怎么选"的决定——那是调用方（AI 读书页）的事：
 * 调用方用 [BookKnowledgeAutoStartPolicy] 判断要不要自动开工，用 [pendingChapterCount] 给在线场景
 * 的确认对话框一个数字，用 [generatorFor] 回调把"当前选的是哪个引擎"带进来，这样 A1 网关记录的
 * 调用方是谁、算进哪本书的额度都不会错。
 *
 * 世代号防竞态：[Job.cancel] 是协作式取消，只在下一个挂起点才真正停下来——旧任务如果刚好卡在"一次
 * AI 调用已经返回、还没跑到下一个 [yield]"这个窗口里，单靠取消协程挡不住它把这次结果写进库里。
 * 做法和双语翻译队列的 workerGeneration（见 [com.booknext.app.ui.reader.epub.BilingualReader]）一样：
 * 每次 [start]/[cancel] 都给这本书翻一个新世代号，旧任务在每次写库前检查世代号有没有变，变了就直接
 * 放弃、不再落库，也不再更新进度（反正这本书的进度条目已经被新一轮的 [start] 整个换掉了）。
 *
 * 线程安全：[start]/[cancel] 几乎肯定从调用方（ViewModel）的主线程调，但 [run] 跑在
 * [Dispatchers.Default]；普通 HashMap 跨线程读写没有内存可见性保证，[generations]/[jobs] 改用
 * [ConcurrentHashMap]，让 [run] 里的 isCurrent() 能可靠地读到其他线程最近一次的写入。
 *
 * 2026-12-05 A7 复核修复新增（优先级1）：
 * - **锚点优先排序**：[run] 不再 `for (chapter in chapters)` 死板顺序跑，改用 [AnchorOrder] 按
 *   "当前阅读章节→最近章节→更早→之后→剩余"的顺序遍历，解决"几千章的书，用户读到哪都要排到最后
 *   才整理"的根本问题。[start] 新增 [currentChapter] 参数（默认0，兼容旧调用）。
 * - **全局单任务 + 用户请求可抢占**：[activeBookId] 保证全局只有一本书在后台抽取，新请求会顶掉
 *   旧书（旧书已经成功落库的部分不受影响，下次经过那本书会用
 *   [ChapterKnowledgeRepository.completedChapterIndices] 从断点继续，不是从头来）；
 *   [pauseForUserRequest] 给"问这本书""章节工具"这类用户发起的实时请求调用，让后台任务立刻停止
 *   占用模型的互斥锁，不会让用户的请求排在一堆后台调用之后才轮到——本质和 [cancel] 一样
 *   （协作式取消），只是调用语义不同，单独起名字方便调用点表达意图。
 * - **持久化重试，不再整本停摆**：单次章节调用失败只记一笔（[ChapterKnowledgeRepository.recordChapterFailure]）
 *   就继续跑后面的章节；只有连续失败次数达到 [MAX_CONSECUTIVE_FAILURES]（怀疑是系统性问题，比如
 *   网络整体断了）才真的让整个任务停下来标 FAILED。
 */
@Singleton
class BookKnowledgeScheduler @Inject constructor(
    private val repository: ChapterKnowledgeRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val generations = ConcurrentHashMap<String, Long>()
    private val _progress = MutableStateFlow<Map<String, KnowledgeBuildProgress>>(emptyMap())
    val progress: StateFlow<Map<String, KnowledgeBuildProgress>> = _progress

    /** 全局只允许一本书的后台知识库任务在跑；记录的是"当前占用这个资格的 bookId"，不是任务本身 */
    private val activeBookId = AtomicReference<String?>(null)

    fun progressFor(bookId: String): KnowledgeBuildProgress? = _progress.value[bookId]

    fun isRunning(bookId: String): Boolean = jobs[bookId]?.isActive == true

    /** 在线引擎开工前先看一眼要新抽取多少章——给确认对话框用的数字，不触发任何调用。 */
    suspend fun pendingChapterCount(bookId: String, totalChapters: Int): Int =
        KnowledgeBuildEstimate.pendingChapters(totalChapters, repository.completedChapterIndices(bookId).size)

    /**
     * 开工。已经在跑同一本书会先取消旧任务再重新开始（防止并发跑两份、材料和缓存被互相打乱）；
     * 已经在跑别的书会先暂停那本书（全局单任务），那本书已经成功落库的部分不受影响。
     * [currentChapter]（2026-12-05 新增）：用户当前阅读到的章节下标，决定 [AnchorOrder] 的遍历顺序；
     * 不传就是 0（从头优先，等价于旧版行为对新书的效果）。
     * [generatorFor] 按 feature 字符串取生成器——传 [ChapterExtractor.FEATURE] 时用于逐章抽取，
     * 传 [LayerSummarizer.FEATURE] 时用于分层摘要，调用方通常就是
     * `{ feature -> engine.chat(src, feature = feature, bookKey = bookId) }`，这样 A1 网关两段
     * 调用都能按场景正确记录。
     */
    fun start(
        bookId: String,
        title: String,
        author: String,
        chapters: List<BookChapter>,
        scale: BookScale,
        currentChapter: Int = 0,
        generatorFor: (String) -> TextGenerator,
    ) {
        if (bookId.isBlank() || chapters.isEmpty()) return
        val prevActive = activeBookId.getAndSet(bookId)
        if (prevActive != null && prevActive != bookId) {
            jobs[prevActive]?.cancel()
            jobs.remove(prevActive)
            _progress.update { it - prevActive }
        }
        jobs[bookId]?.cancel()
        val generation = (generations[bookId] ?: 0L) + 1
        generations[bookId] = generation
        setProgress(bookId, KnowledgeBuildProgress(bookId, scale, KnowledgeBuildPhase.CHAPTERS, chapters.size, 0))
        jobs[bookId] = scope.launch { run(bookId, generation, title, author, chapters, scale, currentChapter, generatorFor) }
    }

    /** 取消这本书正在跑的任务（例如用户主动换了引擎、或者删了这本书）。已经存进库里的部分不会被撤销。 */
    fun cancel(bookId: String) {
        generations[bookId] = (generations[bookId] ?: 0L) + 1
        jobs[bookId]?.cancel()
        jobs.remove(bookId)
        _progress.update { it - bookId }
        activeBookId.compareAndSet(bookId, null)
    }

    /**
     * 2026-12-05 A7 复核修复新增：用户发起了需要立刻响应的请求（问这本书/章节工具），让这本书的
     * 后台抽取任务马上让路——不会让用户的请求排在后台一长串还没发出去的调用后面才轮到。
     * 实现和 [cancel] 完全一样（协作式取消），单独起名字只是让调用点的意图更清楚：这不是"用户不要
     * 这本书的知识库了"，只是"现在先让我的请求优先"，下次经过这本书会自动从断点继续。
     */
    fun pauseForUserRequest(bookId: String) = cancel(bookId)

    private suspend fun run(
        bookId: String,
        generation: Long,
        title: String,
        author: String,
        chapters: List<BookChapter>,
        scale: BookScale,
        currentChapter: Int,
        generatorFor: (String) -> TextGenerator,
    ) {
        try {
            runInner(bookId, generation, title, author, chapters, scale, currentChapter, generatorFor)
        } finally {
            // 不管是正常做完、失败停下、还是被取消，都要把"全局单任务"的名额让出来，
            // 否则下一本书永远排不上——只有当这个名额现在确实还是自己占着时才清掉
            // （如果中途被另一本书的 start() 抢占过，名额已经是对方的，不该由这里误清掉）
            activeBookId.compareAndSet(bookId, null)
        }
    }

    private suspend fun runInner(
        bookId: String,
        generation: Long,
        title: String,
        author: String,
        chapters: List<BookChapter>,
        scale: BookScale,
        currentChapter: Int,
        generatorFor: (String) -> TextGenerator,
    ) {
        fun isCurrent() = generations[bookId] == generation

        // 已经真正完成的章节跳过——换引擎重跑、或者上次跑到一半被取消/失败后再次开工，都不用从头来
        val alreadyDone = repository.completedChapterIndices(bookId).toMutableSet()
        var failedCount = 0
        updateProgress(bookId) { it.copy(doneChapters = alreadyDone.size, continuousCoverageEnd = KnowledgeCoverage.continuousCoverage(alreadyDone)) }

        val byIndex = chapters.associateBy { it.index }
        val order = AnchorOrder.orderedIndices(chapters.size, currentChapter)
        val chapterGenerator = generatorFor(ChapterExtractor.FEATURE)
        var consecutiveFailures = 0

        for (idx in order) {
            if (idx in alreadyDone) continue
            val chapter = byIndex[idx] ?: continue
            if (!isCurrent()) return
            val result = ChapterExtractor.extract(chapterGenerator, title, author, chapter.title, chapter.text, scale)
            // 这次 AI 调用可能跑了好一会儿——调用期间这本书可能已经被取消或重新 start 了，
            // 世代号变了就不再写库，避免旧结果盖掉新一轮已经写好的数据
            if (!isCurrent()) return
            if (result.failed) {
                repository.recordChapterFailure(bookId, chapter.index, chapterGenerator.label, result.errorMessage)
                if (!isCurrent()) return
                failedCount++
                consecutiveFailures++
                updateProgress(bookId) { it.copy(failedChapters = failedCount, errorMessage = result.errorMessage) }
                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    updateProgress(bookId) { it.copy(phase = KnowledgeBuildPhase.FAILED) }
                    return
                }
                yield()
                continue
            }
            consecutiveFailures = 0
            repository.saveExtraction(bookId, chapter.index, result.extraction, chapterGenerator.label)
            if (!isCurrent()) return
            alreadyDone.add(idx)
            updateProgress(bookId) { it.copy(doneChapters = alreadyDone.size, continuousCoverageEnd = KnowledgeCoverage.continuousCoverage(alreadyDone)) }
            // 没有系统级"低优先级任务"API 可用，用主动让出代替——每章之间让一次，给前台阅读/AI 问答
            // 的调用插队的机会，不让这个顺序循环把 Dispatchers.Default 线程池一直占满
            yield()
        }

        val pendingLayers = repository.pendingLayers(bookId, scale, chapters.size)
        if (pendingLayers.isEmpty()) {
            updateProgress(bookId) { it.copy(phase = KnowledgeBuildPhase.DONE) }
            return
        }

        updateProgress(bookId) {
            it.copy(phase = KnowledgeBuildPhase.LAYERS, totalLayers = pendingLayers.size, doneLayers = 0)
        }
        val layerGenerator = generatorFor(LayerSummarizer.FEATURE)
        val summaryByChapter = repository.summariesFor(bookId).associateBy { it.chapterIndex }
        for ((layerIndex, range) in pendingLayers) {
            val materials = range.mapNotNull { summaryByChapter[it] }
                .sortedBy { it.chapterIndex }
                .map { "第${it.chapterIndex + 1}章" to it.summary }
            val rangeLabel = "第${range.first + 1}~${range.last + 1}章"
            val result = LayerSummarizer.summarize(layerGenerator, title, author, rangeLabel, materials)
            if (!isCurrent()) return
            if (result.failed) {
                updateProgress(bookId) { it.copy(phase = KnowledgeBuildPhase.FAILED, errorMessage = result.errorMessage) }
                return
            }
            repository.saveLayerSummary(bookId, layerIndex, range, result.summary, layerGenerator.label)
            if (!isCurrent()) return
            updateProgress(bookId) { it.copy(doneLayers = it.doneLayers + 1) }
            yield()
        }
        updateProgress(bookId) { it.copy(phase = KnowledgeBuildPhase.DONE) }
    }

    private fun setProgress(bookId: String, value: KnowledgeBuildProgress) {
        _progress.update { it + (bookId to value) }
    }

    private fun updateProgress(bookId: String, f: (KnowledgeBuildProgress) -> KnowledgeBuildProgress) {
        _progress.update { map ->
            val current = map[bookId] ?: return@update map
            map + (bookId to f(current))
        }
    }

    companion object {
        /** 连续失败多少次才判定为系统性问题（比如网络整体断了），让整个任务真的停下来——
         * 单次、偶发的失败不会走到这里，会被记一笔之后继续跑下一章 */
        const val MAX_CONSECUTIVE_FAILURES = 3
    }
}
