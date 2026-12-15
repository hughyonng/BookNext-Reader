package com.booknext.app.ai

import com.booknext.app.data.repository.ChapterKnowledgeRepository
import com.booknext.app.data.repository.LegacyKnowledgeBackfillService
import com.booknext.app.data.repository.KnowledgePassageStore
import com.booknext.app.data.repository.KnowledgeV2IngestionService
import com.booknext.app.data.local.db.KnowledgeBuildLevel
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.ChapterSourceMetaDao
import com.booknext.app.data.local.db.ChapterSourceMetaEntity
import com.booknext.app.data.local.db.KnowledgeBuildStateEntity
import com.booknext.app.data.local.db.KnowledgeBuildStatus
import com.booknext.app.data.local.db.KnowledgePauseReason
import com.booknext.app.data.local.db.KnowledgeRunEventEntity
import com.booknext.app.data.local.db.KnowledgeRunEventType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 *
 * 2026-12-05 第三轮复核修复新增（优先级1 续）：B10 实测发现"同一阅读位置连续提问"时，自愈重启
 * 永久停摆——根因是旧版靠"阅读位置是否等于上次开工锚点"这个一次性标记判断要不要重启，而
 * [pauseForUserRequest] 取消时会把 [_progress] 里这本书的条目直接删掉（见 [cancel]），调用方
 * 没法再从进度条目里读到"这本书是不是已经做完了"。现在把判断权整个搬进调度器本身：
 * [hasRemainingWork] 直接查数据库（不受进度条目被清空影响）判断是否真的还有活要做；
 * [shouldAutoResume] 把"没在跑 + 确实还有活 + 不在失败冷却期内"三个条件合在一起，调用方
 * （[com.booknext.app.ui.reader.AiBookViewModel]）不用再比较阅读位置，拆成的两个触发点
 * （用户请求结束后 / 阅读章节号变化后）都直接问这一个函数就行。[lastFailureAt] 记录每本书最近一次
 * 整本任务停摆（FAILED）的时间——不被 [cancel]/[pauseForUserRequest] 清空（它们只清 [_progress]），
 * 冷却期内自动重启会被 [shouldAutoResume] 挡住，避免连续失败（比如模型没配置好）时每次用户动一下
 * 就重新撞一次同样的错误；用户显式触发的开工（[start] 本身）不受冷却限制，调用 [start] 会顺手清掉
 * 这本书的冷却记录，当作一次全新的尝试。
 */
@Singleton
class BookKnowledgeScheduler @Inject constructor(
    private val repository: ChapterKnowledgeRepository,
    private val stateDao: KnowledgeBuildStateDao? = null,
    private val legacyBackfill: LegacyKnowledgeBackfillService? = null,
    private val ingestion: KnowledgeV2IngestionService? = null,
    private val passageStore: KnowledgePassageStore? = null,
    private val chapterSourceMetaDao: ChapterSourceMetaDao? = null,
    private val vectorIndexer: KnowledgeVectorIndexer? = null,
    private val vectorSettings: VectorSettings? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val generations = ConcurrentHashMap<String, Long>()
    private val _progress = MutableStateFlow<Map<String, KnowledgeBuildProgress>>(emptyMap())
    val progress: StateFlow<Map<String, KnowledgeBuildProgress>> = _progress
    private val persistedStartedAt = ConcurrentHashMap<String, Long>()
    private val progressMutex = Mutex()
    private val stateMutex = Mutex()

    init {
        stateDao?.let { dao ->
            scope.launch {
                // 进程被杀时数据库里可能仍留着 RUNNING；下一次创建调度器时先标成“应用重启暂停”，
                // 等调用方明确恢复，避免 UI 永久显示正在运行。
                try {
                    stateMutex.withLock {
                        dao.activeStates().forEach { state ->
                            val now = System.currentTimeMillis()
                            dao.upsertState(
                                state.copy(
                                    status = KnowledgeBuildStatus.PAUSED,
                                    pauseReason = KnowledgePauseReason.APP_RESTART,
                                    updatedAt = now,
                                ),
                            )
                            dao.insertEvent(
                                KnowledgeRunEventEntity(
                                    bookId = state.bookId,
                                    eventType = KnowledgeRunEventType.PAUSED,
                                    pauseReason = KnowledgePauseReason.APP_RESTART,
                                    chapterIndex = state.currentChapterIndex,
                                    message = "上次任务被应用进程中断",
                                ),
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    android.util.Log.w("BookNext", "恢复知识库暂停状态失败", e)
                }
            }
        }
    }

    /** 全局只允许一本书的后台知识库任务在跑；记录的是"当前占用这个资格的 bookId"，不是任务本身 */
    private val activeBookId = AtomicReference<String?>(null)

    /** 2026-12-05 第三轮复核修复新增：每本书最近一次整本任务因连续失败而停摆（FAILED）的时间戳——
     * 独立于 [_progress]，不会被 [cancel]/[pauseForUserRequest] 清空，专门用来挡住失败冷却期内的
     * 自动重启（见类注释）。 */
    private val lastFailureAt = ConcurrentHashMap<String, Long>()
    private val userPaused = ConcurrentHashMap.newKeySet<String>()

    fun progressFor(bookId: String): KnowledgeBuildProgress? = _progress.value[bookId]

    fun isRunning(bookId: String): Boolean = jobs[bookId]?.isActive == true

    /** 在线引擎开工前先看一眼要新抽取多少章——给确认对话框用的数字，不触发任何调用。 */
    suspend fun pendingChapterCount(
        bookId: String,
        totalChapters: Int,
        target: KnowledgeCoverageTarget = KnowledgeCoverageTarget.BASIC,
    ): Int {
        val covered = ingestion?.coveredChapterIndices(bookId, target)?.size
            ?: repository.completedChapterIndices(bookId).size
        return KnowledgeBuildEstimate.pendingChapters(totalChapters, covered)
    }

    suspend fun coveredV2ChapterCount(bookId: String): Int =
        ingestion?.coveredChapterCount(bookId, KnowledgeCoverageTarget.FULL_V2)
            ?: repository.completedChapterIndices(bookId).size

    /**
     * 2026-12-05 第三轮复核修复新增：这本书是不是确实还有活要做——直接查数据库（章节知识抽取状态表
     * + 分层摘要的"还没生成过的层"），不受 [_progress] 进度条目是否存在/是否被清空影响。
     * 已经全部完成（章节都抽完 + 该生成的层都生成了）才返回 false。
     */
    suspend fun hasRemainingWork(
        bookId: String,
        chapters: List<BookChapter>,
        scale: BookScale,
        target: KnowledgeCoverageTarget = KnowledgeCoverageTarget.BASIC,
    ): Boolean {
        if (bookId.isBlank() || chapters.isEmpty()) return false
        val completed = ingestion?.coveredChapterIndices(bookId, target) ?: repository.completedChapterIndices(bookId)
        val pending = chapters.filter { it.index !in completed }
        val retryable = pending.any {
            (repository.statusFor(bookId, it.index)?.attemptCount ?: 0) < KnowledgeRetryPolicy.MAX_CHAPTER_ATTEMPTS
        }
        if (retryable) return true
        if (ingestion?.staleBlockIndices(bookId)?.isNotEmpty() == true) return true
        return repository.pendingLayers(bookId, scale, chapters.size).isNotEmpty()
    }

    /** 这本书是否还处于"最近一次连续失败停摆"的冷却期内——冷却期内不自动重启，避免反复撞同一个错误 */
    fun isInFailureCooldown(bookId: String): Boolean =
        lastFailureAt[bookId]?.let { System.currentTimeMillis() - it < FAILURE_COOLDOWN_MS } == true

    /**
     * 2026-12-05 第三轮复核修复新增：自动恢复场景（问完问题/用完工具之后、阅读章节号变化之后）
     * 统一的判断入口——调用方不用再比较阅读位置或猜进度条目的阶段，只要满足"没在跑 + 确实还有活
     * 没做完 + 不在失败冷却期"就可以重新 [start]。
     */
    suspend fun shouldAutoResume(
        bookId: String,
        chapters: List<BookChapter>,
        scale: BookScale,
        target: KnowledgeCoverageTarget = KnowledgeCoverageTarget.BASIC,
    ): Boolean {
        if (bookId.isBlank() || chapters.isEmpty()) return false
        if (isRunning(bookId)) return false
        if (bookId in userPaused) return false
        stateDao?.stateFor(bookId)?.let { state ->
            if (state.status == KnowledgeBuildStatus.PAUSED && state.pauseReason == KnowledgePauseReason.USER) {
                return false
            }
            // 部分失败已收口为 COMPLETED；翻页/提问不能悄悄重启同一批失败章节。
            if (state.status == KnowledgeBuildStatus.COMPLETED && state.failedChapters > 0) {
                return false
            }
        }
        if (isInFailureCooldown(bookId)) return false
        return hasRemainingWork(bookId, chapters, scale, target)
    }

    /**
     * 开工。已经在跑同一本书会先取消旧任务再重新开始（防止并发跑两份、材料和缓存被互相打乱）；
     * 已经在跑别的书会先暂停那本书（全局单任务），那本书已经成功落库的部分不受影响。
     * [currentChapter]（2026-12-05 新增）：用户当前阅读到的章节下标，决定 [AnchorOrder] 的遍历顺序；
     * 不传就是 0（从头优先，等价于旧版行为对新书的效果）。
     * [generatorFor] 按 feature 字符串取生成器——传 [ChapterExtractor.FEATURE] 时用于逐章抽取，
     * 传 [LayerSummarizer.FEATURE] 时用于分层摘要，调用方通常就是
     * `{ feature -> engine.chat(src, feature = feature, bookKey = bookId) }`，这样 A1 网关两段
     * 调用都能按场景正确记录。
     * 2026-12-05 第三轮复核修复：这是一次明确的"开工决定"（不管是用户点了"现在建"、还是
     * [shouldAutoResume] 已经判断过确实该重启），不受失败冷却限制——调用这个函数时顺手清掉这本书
     * 的冷却记录，当作一次全新的尝试，避免上一轮失败的时间戳一直挡住以后所有的开工。
     */
    fun start(
        bookId: String,
        title: String,
        author: String,
        chapters: List<BookChapter>,
        scale: BookScale,
        currentChapter: Int = 0,
        guardEnabled: Boolean = false,
        manual: Boolean = false,
        coverageTarget: KnowledgeCoverageTarget = KnowledgeCoverageTarget.BASIC,
        buildMode: KnowledgeBuildMode = KnowledgeBuildMode.EFFICIENCY,
        generatorFor: (String) -> TextGenerator,
    ) {
        if (bookId.isBlank() || chapters.isEmpty()) return
        userPaused.remove(bookId)
        lastFailureAt.remove(bookId)
        val prevActive = activeBookId.getAndSet(bookId)
        if (prevActive != null && prevActive != bookId) {
            cancel(prevActive, KnowledgePauseReason.BOOK_SWITCH)
        }
        jobs[bookId]?.cancel()
        val generation = (generations[bookId] ?: 0L) + 1
        generations[bookId] = generation
        val chapterGenerator = generatorFor(ChapterExtractor.FEATURE)
        val modelLabel = chapterGenerator.label
        val blockSize = chapterGenerator.knowledgeBlockChapters
        val sourceSelection = ChapterSourcePolicy.select(chapters)
        val indexableChapters = sourceSelection.indexableChapters
        val excludedChapterIndices = sourceSelection.excludedChapterIndices
        val initial = KnowledgeBuildProgress(
            bookId = bookId,
            scale = scale,
            phase = KnowledgeBuildPhase.CHAPTERS,
            coverageTarget = coverageTarget,
            totalChapters = indexableChapters.size,
            activeModel = modelLabel,
            batchSize = KnowledgeBatchPolicy.sizeFor(chapterGenerator),
            batchInputChars = KnowledgeBatchPlanner.inputCharBudget(chapterGenerator),
            blockSize = blockSize,
            buildMode = buildMode,
        )
        setProgress(bookId, initial)
        jobs[bookId] = scope.launch {
            try {
                persistStart(
                    bookId,
                    generation,
                    chapters,
                    indexableChapters,
                    currentChapter,
                    modelLabel,
                    blockSize,
                    coverageTarget,
                )
                run(
                    bookId,
                    generation,
                    title,
                    author,
                    indexableChapters,
                    excludedChapterIndices,
                    scale,
                    currentChapter,
                    guardEnabled,
                    generatorFor,
                    manual,
                    coverageTarget,
                    buildMode,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                handleUnexpectedFailure(bookId, generation, e)
            }
        }
    }

    /** 取消这本书正在跑的任务（例如用户主动换了引擎、或者删了这本书）。已经存进库里的部分不会被撤销。 */
    fun cancel(bookId: String, pauseReason: String? = null) {
        val cancelledGeneration = (generations[bookId] ?: 0L) + 1
        generations[bookId] = cancelledGeneration
        jobs[bookId]?.cancel()
        jobs.remove(bookId)
        _progress.update { it - bookId }
        activeBookId.compareAndSet(bookId, null)
        stateDao?.let { dao ->
            scope.launch {
                try {
                    stateMutex.withLock {
                        if (generations[bookId] != cancelledGeneration) return@withLock
                        val current = dao.stateFor(bookId) ?: return@withLock
                        if (current.status == KnowledgeBuildStatus.COMPLETED) return@withLock
                        val now = System.currentTimeMillis()
                        val completedChapters = ingestion?.coveredChapterCount(bookId)
                        val completedBlocks = ingestion?.completedBlockCount(bookId)
                        dao.upsertState(
                            current.copy(
                                status = KnowledgeBuildStatus.PAUSED,
                                pauseReason = pauseReason,
                                doneChapters = completedChapters ?: current.doneChapters,
                                l1DoneBlocks = completedBlocks ?: current.l1DoneBlocks,
                                updatedAt = now,
                            ),
                        )
                        dao.insertEvent(
                            KnowledgeRunEventEntity(
                                bookId = bookId,
                                eventType = KnowledgeRunEventType.PAUSED,
                                pauseReason = pauseReason,
                                chapterIndex = current.currentChapterIndex,
                                message = pauseReason.orEmpty(),
                            ),
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    android.util.Log.w("BookNext", "写入知识库暂停状态失败", e)
                }
            }
        }
    }

    /**
     * 重建前彻底作废这本书的旧世代。和 [cancel] 不同，这里不写“已暂停”状态，
     * 因为调用方随后会删除整份派生数据；旧任务即使从模型调用中返回，也会因世代变化放弃落库。
     */
    fun resetForRebuild(bookId: String) {
        generations[bookId] = (generations[bookId] ?: 0L) + 1
        jobs.remove(bookId)?.cancel()
        _progress.update { it - bookId }
        activeBookId.compareAndSet(bookId, null)
        persistedStartedAt.remove(bookId)
        lastFailureAt.remove(bookId)
        userPaused.remove(bookId)
    }

    /**
     * 2026-12-05 A7 复核修复新增：用户发起了需要立刻响应的请求（问这本书/章节工具），让这本书的
     * 后台抽取任务马上让路——不会让用户的请求排在后台一长串还没发出去的调用后面才轮到。
     * 实现和 [cancel] 完全一样（协作式取消），单独起名字只是让调用点的意图更清楚：这不是"用户不要
     * 这本书的知识库了"，只是"现在先让我的请求优先"，下次经过这本书会自动从断点继续。
     */
    fun pauseForUserRequest(bookId: String) = cancel(bookId, KnowledgePauseReason.INTERACTIVE)

    /** 用户主动暂停：解除前不允许位置变化或请求结束后的自动恢复。 */
    fun pauseByUser(bookId: String) {
        userPaused += bookId
        cancel(bookId, KnowledgePauseReason.USER)
    }

    fun pauseAllByUser() {
        jobs.keys.toList().forEach(::pauseByUser)
    }

    /**
     * 切换本机模型前先停住所有知识库任务。取消是协作式的，旧任务不会在新模型
     * 加载完成前自动恢复；用户必须等新模型就绪后手动点“继续建立”。
     */
    fun pauseForModelSwitch() {
        jobs.keys.toList().forEach { bookId ->
            userPaused += bookId
            cancel(bookId, KnowledgePauseReason.MODEL_SWITCH)
        }
    }

    /** 手动为当前章补齐事件；只重写这一章，不重跑整块。 */
    fun enrichChapterEvents(
        bookId: String,
        title: String,
        author: String,
        chapter: BookChapter,
        generator: TextGenerator,
        onFinished: (String?) -> Unit,
    ) {
        if (ingestion == null) {
            onFinished("这个版本不支持事件补齐")
            return
        }
        scope.launch {
            val error = try {
                ingestion.enrichChapterEvents(bookId, title, author, chapter, generator)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                e.message ?: "事件补齐失败"
            }
            onFinished(error)
        }
    }

    private suspend fun run(
        bookId: String,
        generation: Long,
        title: String,
        author: String,
        chapters: List<BookChapter>,
        excludedChapterIndices: Set<Int>,
        scale: BookScale,
        currentChapter: Int,
        guardEnabled: Boolean,
        generatorFor: (String) -> TextGenerator,
        manual: Boolean,
        coverageTarget: KnowledgeCoverageTarget,
        buildMode: KnowledgeBuildMode,
    ) {
        try {
            runInner(
                bookId,
                generation,
                title,
                author,
                chapters,
                excludedChapterIndices,
                scale,
                currentChapter,
                guardEnabled,
                generatorFor,
                manual,
                coverageTarget,
                buildMode,
            )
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
        excludedChapterIndices: Set<Int>,
        scale: BookScale,
        currentChapter: Int,
        guardEnabled: Boolean,
        generatorFor: (String) -> TextGenerator,
        manual: Boolean,
        coverageTarget: KnowledgeCoverageTarget,
        buildMode: KnowledgeBuildMode,
    ) {
        fun isCurrent() = generations[bookId] == generation

        // 已经真正完成的章节跳过——换引擎重跑、或者上次跑到一半被取消/失败后再次开工，都不用从头来
        val knowledgeChapterIndices = chapters.map { it.index }.toSet()
        val sourceMissingIndices = ChapterSourcePolicy.missingChapterIndices(
            indexableChapterIndices = knowledgeChapterIndices,
            excludedChapterIndices = excludedChapterIndices,
        )
        val alreadyDone = (
            ingestion?.coveredChapterIndices(bookId, coverageTarget)
                ?: repository.completedChapterIndices(bookId)
            ).filterTo(mutableSetOf()) { it in knowledgeChapterIndices }
        val orderedBody = (knowledgeChapterIndices + sourceMissingIndices).sorted()
        fun continuousEnd() = orderedBody.takeWhile { it in alreadyDone }.lastOrNull() ?: -1
        val zeroEventPending = if (coverageTarget == KnowledgeCoverageTarget.FULL_V2) {
            repository.zeroEventChaptersNeedingConfirmation(bookId)
                .filterTo(mutableSetOf()) { it in knowledgeChapterIndices }
        } else {
            mutableSetOf()
        }
        var sourceMissingCount = 0
        var failedCount = 0
        var lastErrorMessage: String? = null
        updateProgress(bookId) {
            it.copy(
                doneChapters = alreadyDone.size,
                continuousCoverageEnd = continuousEnd(),
                currentChapterIndex = currentChapter,
            )
        }

        val byIndex = chapters.associateBy { it.index }
        val order = AnchorOrder.orderedIndexValues(chapters.map { it.index }, currentChapter)
        val chapterGenerator = generatorFor(ChapterExtractor.FEATURE)
        val blockSummaryGenerator = generatorFor(LayerSummarizer.FEATURE)
        val multiPassMode = buildMode.usesMultiPass(chapterGenerator.isLocal)
        var consecutiveSystemicFailures = 0

        if (ingestion != null) {
            val blocks = KnowledgeBlockPlanner.prioritizedBlocks(
                chapters = chapters,
                currentChapter = currentChapter,
                guardEnabled = guardEnabled,
                blockSize = chapterGenerator.knowledgeBlockChapters,
            )
            val staleBlocks = ingestion.staleBlockIndices(bookId)
            blocks.forEach { block ->
                if (!isCurrent()) return
                if (block.blockIndex in staleBlocks) {
                    val staleError = ingestion.aggregateIfComplete(
                        bookId, title, author, block, blockSummaryGenerator,
                    )
                    if (!staleError.isNullOrBlank()) lastErrorMessage = staleError
                }
                val absent = sourceMissingIndices.filter {
                    it in block.startChapterIndex..block.endChapterIndex
                }
                for (idx in absent) {
                    chapterSourceMetaDao?.upsertAll(
                        listOf(
                            ChapterSourceMetaEntity(
                                bookId = bookId,
                                stableChapterId = ChapterIdentityPlanner.sha256("$bookId\u0000missing\u0000$idx"),
                                chapterIndex = idx,
                                sourceKind = KnowledgeChapterSourceKind.SOURCE_MISSING.name,
                                confidence = "high",
                                reason = "源文件章节缺失，不是模型抽取失败",
                            ),
                        ),
                    )
                }
                if (absent.isNotEmpty()) {
                    sourceMissingCount += absent.size
                    lastErrorMessage = "源文件缺章：${KnowledgeProgressFormat.formatRanges(absent)}"
                    updateProgress(bookId) {
                        it.copy(
                            sourceMissingChapters = sourceMissingCount,
                            errorMessage = lastErrorMessage,
                        )
                    }
                }
                val pending = block.chapters.filter {
                    val needsEventConfirmation = it.index in zeroEventPending
                    val unfinished = it.index !in alreadyDone || needsEventConfirmation
                    val attempts = repository.statusFor(bookId, it.index)?.attemptCount ?: 0
                    unfinished && (manual || attempts < KnowledgeRetryPolicy.MAX_CHAPTER_ATTEMPTS)
                }
                if (pending.isEmpty()) return@forEach
                val completedBlocksBeforeBatch = ingestion.completedBlockCount(bookId)
                updateProgress(bookId) {
                    it.copy(
                        currentChapterIndex = pending.last().index,
                        l1DoneBlocks = completedBlocksBeforeBatch,
                        l1TotalBlocks = blocks.size,
                    )
                }
                val result = ingestion.ingest(
                    bookId = bookId,
                    title = title,
                    author = author,
                    block = block.copy(chapters = pending),
                    generator = chapterGenerator,
                    includeBlockSummary = false,
                    forceEvents = coverageTarget == KnowledgeCoverageTarget.FULL_V2,
                    multiPass = multiPassMode,
                    narratorProbeChapters = chapters.sortedBy { it.index }.take(5),
                    onBatchStart = { batch ->
                        if (!isCurrent()) return@ingest
                        updateProgress(bookId) {
                            it.copy(
                                currentChapterIndex = batch.first().index,
                                batchSize = batch.size,
                            )
                        }
                    },
                )
                if (!isCurrent()) return
                alreadyDone += result.done
                zeroEventPending -= result.done
                val unaccounted = pending.map { it.index }.toSet() - result.done - result.failed
                val stillFailed = result.failed + unaccounted
                val batchError = buildList {
                    if (stillFailed.isNotEmpty()) {
                        result.error?.takeIf { it.isNotBlank() }?.let(::add)
                    }
                    if (unaccounted.isNotEmpty()) {
                        add("批次结果漏记章节：${KnowledgeProgressFormat.formatRanges(unaccounted)}")
                    }
                }.joinToString("；").ifBlank { null }
                // V2 结构化输出不兼容时仍保留旧版逐章结果供兼容读取，但旧格式不能冒充 V2 完成。
                for (idx in stillFailed.sorted()) {
                    val chapter = byIndex[idx] ?: continue
                    repository.recordChapterFailure(
                        bookId,
                        idx,
                        chapterGenerator.label,
                        batchError ?: "V2 结构化知识抽取失败",
                    )
                    // 网络、限流、鉴权失败时模型整体不可用，旧版兜底只会重复失败和浪费调用。
                    if (result.systemicFailures > 0) continue
                    // 本地完整知识库必须由三遍合并产生，旧格式兜底不能冒充成品或拖延重试。
                    if (
                        multiPassMode &&
                        coverageTarget == KnowledgeCoverageTarget.FULL_V2
                    ) continue
                    val legacy = ChapterExtractor.extract(
                        chapterGenerator, title, author, chapter.title, chapter.text, scale,
                        chapterIndex = chapter.index,
                    )
                    if (!isCurrent()) return
                    if (legacy.failed) {
                        if (!legacy.errorMessage.isNullOrBlank()) lastErrorMessage = legacy.errorMessage
                    } else {
                        val storedAsFallback = if (
                            chapterGenerator.isLocal &&
                            coverageTarget != KnowledgeCoverageTarget.FULL_V2
                        ) {
                            ingestion.writeLocalFallback(
                                bookId = bookId,
                                model = chapterGenerator.label,
                                block = block,
                                chapter = chapter,
                                extraction = legacy.extraction,
                            )
                        } else {
                            false
                        }
                        if (!storedAsFallback) {
                            repository.saveExtraction(
                                bookId, idx, legacy.extraction, chapterGenerator.label, countAttempt = false,
                            )
                        } else {
                            alreadyDone += idx
                        }
                    }
                }
                failedCount += stillFailed.size
                if (!batchError.isNullOrBlank()) {
                    lastErrorMessage = batchError
                }
                val aggregationError = if (isCurrent()) {
                    ingestion.aggregateIfComplete(bookId, title, author, block, blockSummaryGenerator)
                } else null
                if (!aggregationError.isNullOrBlank()) {
                    lastErrorMessage = aggregationError
                } else if (stillFailed.isEmpty() && batchError.isNullOrBlank()) {
                    lastErrorMessage = null
                }
                consecutiveSystemicFailures =
                    if (result.systemicFailures > 0) consecutiveSystemicFailures + result.systemicFailures else 0
                val completedBlocksAfterBatch = ingestion.completedBlockCount(bookId)
                updateProgress(bookId) {
                    it.copy(
                        doneChapters = alreadyDone.size,
                        failedChapters = failedCount,
                        sourceMissingChapters = sourceMissingCount,
                        continuousCoverageEnd = continuousEnd(),
                        currentChapterIndex = pending.last().index,
                        errorMessage = lastErrorMessage,
                        l1DoneBlocks = completedBlocksAfterBatch,
                        l1TotalBlocks = blocks.size,
                    )
                }
                if (consecutiveSystemicFailures >= MAX_CONSECUTIVE_FAILURES) {
                    lastFailureAt[bookId] = System.currentTimeMillis()
                    updateProgress(bookId) { it.copy(phase = KnowledgeBuildPhase.FAILED) }
                    return
                }
                yield()
            }
        } else for (idx in order) {
            if (idx in alreadyDone) continue
            val chapter = byIndex[idx] ?: continue
            if (!isCurrent()) return
            val result = ChapterExtractor.extract(
                chapterGenerator, title, author, chapter.title, chapter.text, scale,
                chapterIndex = chapter.index,
            )
            // 这次 AI 调用可能跑了好一会儿——调用期间这本书可能已经被取消或重新 start 了，
            // 世代号变了就不再写库，避免旧结果盖掉新一轮已经写好的数据
            if (!isCurrent()) return
            if (result.failed) {
                repository.recordChapterFailure(bookId, chapter.index, chapterGenerator.label, result.errorMessage)
                if (!isCurrent()) return
                failedCount++
                consecutiveSystemicFailures++
                updateProgress(bookId) {
                    it.copy(
                        failedChapters = failedCount,
                        errorMessage = result.errorMessage,
                        currentChapterIndex = chapter.index,
                    )
                }
                if (consecutiveSystemicFailures >= MAX_CONSECUTIVE_FAILURES) {
                    lastFailureAt[bookId] = System.currentTimeMillis()
                    updateProgress(bookId) { it.copy(phase = KnowledgeBuildPhase.FAILED) }
                    return
                }
                yield()
                continue
            }
            consecutiveSystemicFailures = 0
            repository.saveExtraction(bookId, chapter.index, result.extraction, chapterGenerator.label)
            if (!isCurrent()) return
            alreadyDone.add(idx)
            updateProgress(bookId) {
                it.copy(
                    doneChapters = alreadyDone.size,
                    sourceMissingChapters = sourceMissingCount,
                    continuousCoverageEnd = continuousEnd(),
                    currentChapterIndex = chapter.index,
                )
            }
            // 没有系统级"低优先级任务"API 可用，用主动让出代替——每章之间让一次，给前台阅读/AI 问答
            // 的调用插队的机会，不让这个顺序循环把 Dispatchers.Default 线程池一直占满
            yield()
        }

        if (failedCount > 0) {
            // 单章/块失败不阻断整本任务；任务可结束，但失败章不计入 V2 完成数，
            // 由 UI 区分“部分失败”，用户继续时只重试缺少的章节。
            updateProgress(bookId) { it.copy(phase = KnowledgeBuildPhase.DONE) }
            return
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
                lastFailureAt[bookId] = System.currentTimeMillis()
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

    private suspend fun updateProgress(bookId: String, f: (KnowledgeBuildProgress) -> KnowledgeBuildProgress) {
        progressMutex.withLock {
            var updated: KnowledgeBuildProgress? = null
            _progress.update { map ->
                val current = map[bookId] ?: return@update map
                val proposed = f(current)
                val next = if (proposed.phase == KnowledgeBuildPhase.DONE &&
                    (proposed.totalChapters <= 0 || proposed.doneChapters != proposed.totalChapters ||
                        proposed.failedChapters > 0 || proposed.sourceMissingChapters > 0)) {
                    proposed.copy(phase = KnowledgeBuildPhase.FAILED,
                        errorMessage = proposed.errorMessage?.takeIf { it.isNotBlank() } ?: "仍有未覆盖或缺失的正文章节")
                } else proposed
                updated = next
                map + (bookId to next)
            }
            updated?.let {
                try {
                    persistProgress(bookId, it)
                } catch (e: CancellationException) {
                    throw e
                } catch (error: Throwable) {
                    android.util.Log.w("BookNext", "持久化知识库进度失败", error)
                }
            }
        }
    }

    private suspend fun persistStart(
        bookId: String,
        generation: Long,
        chapters: List<BookChapter>,
        indexableChapters: List<BookChapter>,
        currentChapter: Int,
        activeModel: String,
        blockSize: Int,
        coverageTarget: KnowledgeCoverageTarget,
    ) {
        val dao = stateDao ?: return
        val totalChapters = indexableChapters.size
        val indexableChapterIndices = indexableChapters.map { it.index }.toSet()
        val identities = ChapterIdentityPlanner.plan(bookId, dao.identitiesFor(bookId), chapters)
        val identitiesByIndex = identities.associateBy { it.chapterIndex }
        chapterSourceMetaDao?.let { sourceDao ->
            try {
                val now = System.currentTimeMillis()
                val rows = chapters.mapNotNull { chapter ->
                    val identity = identitiesByIndex[chapter.index] ?: return@mapNotNull null
                    val classification = ChapterSourceClassifier.classify(chapter)
                    ChapterSourceMetaEntity(
                        bookId = bookId,
                        stableChapterId = identity.stableChapterId,
                        chapterIndex = chapter.index,
                        sourceKind = classification.kind.name,
                        confidence = classification.confidence,
                        reason = classification.reason,
                        updatedAt = now,
                    )
                }
                sourceDao.replaceForBook(bookId, rows)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                android.util.Log.w("BookNext", "保存章节来源分类失败，知识库任务继续", e)
            }
        }
        passageStore?.let { store ->
            try {
                store.indexBook(bookId, chapters, identities)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                android.util.Log.w("BookNext", "建立原文段落索引失败，知识库任务继续", e)
            }
        }
        vectorIndexer?.let { indexer ->
            if (vectorSettings?.enabled?.value == true) {
                try {
                    indexer.indexBook(bookId, chapters, identities)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    android.util.Log.w("BookNext", "建立向量索引失败，FTS 继续可用", e)
                }
            }
        }
        legacyBackfill?.ensure(bookId)
        val now = System.currentTimeMillis()
        stateMutex.withLock {
            if (generations[bookId] != generation) return@withLock
            dao.replaceIdentities(bookId, identities)
            ingestion?.markMisalignedBlocksStale(bookId, blockSize)
            val previous = dao.stateFor(bookId)
            val startedAt = previous?.startedAt?.takeIf { it > 0L } ?: now
            persistedStartedAt[bookId] = startedAt
            val blockStart = (currentChapter.coerceAtLeast(0) / blockSize) * blockSize
            val lastKnowledgeChapterIndex = indexableChapters.maxOfOrNull { it.index } ?: 0
            val completedChapters = ingestion?.coveredChapterIndices(bookId, coverageTarget)
                ?.count { it in indexableChapterIndices }
                ?: previous?.doneChapters?.coerceAtMost(totalChapters)
                ?: 0
            val completedBlocks = ingestion?.completedBlockCount(bookId) ?: previous?.l1DoneBlocks ?: 0
            dao.upsertState(
                KnowledgeBuildStateEntity(
                    bookId = bookId,
                    status = KnowledgeBuildStatus.RUNNING,
                    phase = KnowledgeBuildLevel.L2,
                    currentChapterIndex = currentChapter,
                    currentBlockStart = blockStart,
                    currentBlockEnd = (blockStart + blockSize - 1).coerceAtMost(lastKnowledgeChapterIndex),
                    doneChapters = completedChapters,
                    failedChapters = previous?.failedChapters ?: 0,
                    sourceMissingChapters = previous?.sourceMissingChapters ?: 0,
                    totalChapters = totalChapters,
                    activeModel = activeModel,
                    l1DoneBlocks = completedBlocks,
                    l1TotalBlocks = KnowledgeBlockPlanner.blocks(indexableChapters, blockSize).size,
                    continuousCoverageEnd = previous?.continuousCoverageEnd ?: -1,
                    startedAt = startedAt,
                    updatedAt = now,
                ),
            )
            dao.insertEvent(
                KnowledgeRunEventEntity(
                    bookId = bookId,
                    eventType = if (previous == null || previous.status == KnowledgeBuildStatus.PENDING) {
                        KnowledgeRunEventType.STARTED
                    } else {
                        KnowledgeRunEventType.RESUMED
                    },
                    chapterIndex = currentChapter,
                    blockStart = blockStart,
                    message = "从第 ${currentChapter + 1} 章附近继续",
                ),
            )
        }
    }

    private suspend fun persistProgress(bookId: String, progress: KnowledgeBuildProgress) {
        val dao = stateDao ?: return
        stateMutex.withLock {
            val now = System.currentTimeMillis()
            val failed = progress.phase == com.booknext.app.ai.KnowledgeBuildPhase.FAILED
            val completed = progress.phase == com.booknext.app.ai.KnowledgeBuildPhase.DONE
            val status = when {
                completed -> KnowledgeBuildStatus.COMPLETED
                failed -> KnowledgeBuildStatus.FAILED
                else -> KnowledgeBuildStatus.RUNNING
            }
            val level = if (progress.phase == com.booknext.app.ai.KnowledgeBuildPhase.LAYERS) KnowledgeBuildLevel.L1 else KnowledgeBuildLevel.L2
            val blockSize = progress.blockSize.coerceAtLeast(1)
            val blockStart = (progress.currentChapterIndex.coerceAtLeast(0) / blockSize) * blockSize
            val startedAt = persistedStartedAt[bookId] ?: now
            val completedChapters = progress.doneChapters.coerceAtMost(progress.totalChapters)
            val completedBlocks = ingestion?.completedBlockCount(bookId)
                ?: maxOf(progress.l1DoneBlocks, progress.doneLayers)
            val previous = dao.stateFor(bookId)
            dao.upsertState(
                KnowledgeBuildStateEntity(
                    bookId = bookId,
                    status = status,
                    phase = level,
                    currentChapterIndex = progress.currentChapterIndex,
                    currentBlockStart = blockStart,
                    currentBlockEnd = (blockStart + blockSize - 1).coerceAtMost((progress.totalChapters - 1).coerceAtLeast(0)),
                    doneChapters = completedChapters,
                    failedChapters = progress.failedChapters,
                    sourceMissingChapters = progress.sourceMissingChapters,
                    totalChapters = progress.totalChapters,
                    activeModel = progress.activeModel,
                    l1DoneBlocks = completedBlocks,
                    l1TotalBlocks = if (progress.l1TotalBlocks > 0) progress.l1TotalBlocks else blocksOf(progress.totalChapters, blockSize),
                    l2DoneChapters = completedChapters,
                    continuousCoverageEnd = progress.continuousCoverageEnd,
                    lastError = progress.errorMessage,
                    startedAt = startedAt,
                    updatedAt = now,
                    completedAt = if (completed) now else 0L,
                ),
            )
            if (completed && previous?.status != KnowledgeBuildStatus.COMPLETED) {
                val audit = ingestion?.integritySummary(bookId) ?: "关联和证据未检查"
                val eventMessage = "章节 $completedChapters/${progress.totalChapters} · $audit"
                dao.insertEvent(
                    KnowledgeRunEventEntity(
                        bookId = bookId,
                        eventType = KnowledgeRunEventType.COMPLETED,
                        chapterIndex = progress.currentChapterIndex,
                        message = eventMessage,
                    ),
                )
            } else if (failed && previous?.status != KnowledgeBuildStatus.FAILED) {
                dao.insertEvent(
                    KnowledgeRunEventEntity(
                        bookId = bookId,
                        eventType = KnowledgeRunEventType.FAILED,
                        chapterIndex = progress.currentChapterIndex,
                        message = progress.errorMessage.orEmpty(),
                    ),
                )
            }
        }
    }

    private suspend fun handleUnexpectedFailure(bookId: String, generation: Long, error: Throwable) {
        if (generations[bookId] != generation) return
        lastFailureAt[bookId] = System.currentTimeMillis()
        updateProgress(bookId) {
            it.copy(
                phase = KnowledgeBuildPhase.FAILED,
                errorMessage = "后台任务异常：${error.message ?: error.javaClass.simpleName}",
            )
        }
    }

    private fun blocksOf(totalChapters: Int, blockSize: Int): Int {
        if (totalChapters <= 0) return 0
        val size = blockSize.coerceAtLeast(1)
        return (totalChapters + size - 1) / size
    }

    companion object {
        /** 连续失败多少次才判定为系统性问题（比如网络整体断了），让整个任务真的停下来——
         * 单次、偶发的失败不会走到这里，会被记一笔之后继续跑下一章 */
        const val MAX_CONSECUTIVE_FAILURES = 3

        /** 2026-12-05 第三轮复核修复新增：整本任务停摆（FAILED）后的冷却时长——冷却期内
         * [shouldAutoResume] 会拒绝自动重启，避免用户每问一次问题/翻一次页就重新撞一次同样的错误；
         * 用户显式触发的开工（直接调 [start]）不受这个限制。 */
        const val FAILURE_COOLDOWN_MS = 30_000L
    }
}
