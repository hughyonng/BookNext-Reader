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
import javax.inject.Singleton

/**
 * B6：整本书知识库的后台调度——打开一本书时，把 B2 逐章抽取和 B5 分层摘要按顺序顺序跑完，存进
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
 * 世代号防竞态：[Job.cancel] 是协作式取消，只在下一个挂起点才真正停下——旧任务如果刚好卡在"一次
 * AI 调用已经返回、还没跑到下一个 [yield]"这个窗口里，单靠取消协程挡不住它把这次结果写进库里。
 * 做法和双语翻译队列的 workerGeneration（见 [com.booknext.app.ui.reader.epub.BilingualReader]）一样：
 * 每次 [start]/[cancel] 都给这本书翻一个新世代号，旧任务在每次写库前检查世代号有没有变，变了就直接
 * 放弃、不再落库，也不再更新进度（反正这本书的进度条目已经被新一轮的 [start] 整个换掉了）。
 */
@Singleton
class BookKnowledgeScheduler @Inject constructor(
    private val repository: ChapterKnowledgeRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
 *
 * \u7ebf\u7a0b\u5b89\u5168\uff1a[start]/[cancel] \u51e0\u4e4e\u80af\u5b9a\u4ece\u8c03\u7528\u65b9\uff08ViewModel\uff09\u7684\u4e3b\u7ebf\u7a0b\u8c03\uff0c\u4f46 [run] \u8dd1\u5728
 * [Dispatchers.Default]\uff1b\u666e\u901a HashMap \u8de8\u7ebf\u7a0b\u8bfb\u5199\u6ca1\u6709\u5185\u5b58\u53ef\u89c1\u6027\u4fdd\u8bc1\uff0c[generations]/[jobs] \u6539\u7528
 * [ConcurrentHashMap]\uff0c\u8ba9 [run] \u91cc\u7684 isCurrent() \u80fd\u53ef\u9760\u5730\u8bfb\u5230\u5176\u4ed6\u7ebf\u7a0b\u6700\u8fd1\u4e00\u6b21\u7684\u5199\u5165\u3002
    private val jobs = ConcurrentHashMap<String, Job>()
    private val generations = ConcurrentHashMap<String, Long>()
    private val _progress = MutableStateFlow<Map<String, KnowledgeBuildProgress>>(emptyMap())
    val progress: StateFlow<Map<String, KnowledgeBuildProgress>> = _progress

    fun progressFor(bookId: String): KnowledgeBuildProgress? = _progress.value[bookId]

    fun isRunning(bookId: String): Boolean = jobs[bookId]?.isActive == true

    /** 在线引擎开工前先看一眼要新抽取多少章——给确认对话框用的数字，不触发任何调用。 */
    suspend fun pendingChapterCount(bookId: String, totalChapters: Int): Int =
        KnowledgeBuildEstimate.pendingChapters(totalChapters, repository.summaryCount(bookId))

    /**
     * 开工。已经在跑同一本书会先取消旧任务再重新开始（防止并发跑两份、材料和缓存被互相打乱）。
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
        generatorFor: (String) -> TextGenerator,
    ) {
        if (bookId.isBlank() || chapters.isEmpty()) return
        jobs[bookId]?.cancel()
        val generation = (generations[bookId] ?: 0L) + 1
        generations[bookId] = generation
        setProgress(bookId, KnowledgeBuildProgress(bookId, scale, KnowledgeBuildPhase.CHAPTERS, chapters.size, 0))
        jobs[bookId] = scope.launch { run(bookId, generation, title, author, chapters, scale, generatorFor) }
    }

    /** 取消这本书正在跑的任务（例如用户主动换了引擎、或者删了这本书）。已经存进库里的部分不会被撤销。 */
    fun cancel(bookId: String) {
        generations[bookId] = (generations[bookId] ?: 0L) + 1
        jobs[bookId]?.cancel()
        jobs.remove(bookId)
        _progress.update { it - bookId }
    }

    private suspend fun run(
        bookId: String,
        generation: Long,
        title: String,
        author: String,
        chapters: List<BookChapter>,
        scale: BookScale,
        generatorFor: (String) -> TextGenerator,
    ) {
        fun isCurrent() = generations[bookId] == generation

        // 已经抽取过的章节跳过——换引擎重跑、或者上次跑到一半被取消/失败后再次开工，都不用从头来
        val alreadyDone = repository.summariesFor(bookId).map { it.chapterIndex }.toSet()
        updateProgress(bookId) { it.copy(doneChapters = alreadyDone.size) }

        val chapterGenerator = generatorFor(ChapterExtractor.FEATURE)
        for (chapter in chapters) {
            if (chapter.index in alreadyDone) continue
            val result = ChapterExtractor.extract(chapterGenerator, title, author, chapter.title, chapter.text, scale)
            // 这次 AI 调用可能跑了好一会儿——调用期间这本书可能已经被取消或重新 start 了，
            // 世代号变了就不再写库，避免旧结果盖掉新一轮已经写好的数据
            if (!isCurrent()) return
            if (result.failed) {
                updateProgress(bookId) { it.copy(phase = KnowledgeBuildPhase.FAILED, errorMessage = result.errorMessage) }
                return
            }
            repository.saveExtraction(bookId, chapter.index, result.extraction, chapterGenerator.label)
            if (!isCurrent()) return
            updateProgress(bookId) { it.copy(doneChapters = it.doneChapters + 1) }
            // 没有系统级"低优先级任务"API 可用，用主动让出替代——每章之间让一次，给前台阅读/AI 问答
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
}
