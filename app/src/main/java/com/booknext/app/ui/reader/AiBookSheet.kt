package com.booknext.app.ui.reader

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.ai.AiCache
import com.booknext.app.ai.AiCacheKeys
import com.booknext.app.ai.AiChatStore
import com.booknext.app.ai.AiChats
import com.booknext.app.ai.AiChunk
import com.booknext.app.ai.AiCorpus
import com.booknext.app.ai.AiEngine
import com.booknext.app.ai.AiConfig
import com.booknext.app.ai.AiSettings
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.BookAiPolicy
import com.booknext.app.ai.BookKnowledgeAutoStartPolicy
import com.booknext.app.ai.BookKnowledgeScheduler
import com.booknext.app.ai.KnowledgeBuildPhase
import com.booknext.app.ai.KnowledgeBuildProgress
import com.booknext.app.ai.KnowledgeBuildProgressText
import com.booknext.app.ai.AskIntent
import com.booknext.app.ai.KnowledgeCoverage
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.BookScale
import com.booknext.app.ai.BookCorpus
import com.booknext.app.ai.ChatTurn
import com.booknext.app.ai.CharacterCard
import com.booknext.app.ai.CiteRef
import com.booknext.app.ai.MiniJson
import com.booknext.app.ai.Passage
import com.booknext.app.ai.ReadPrompts
import com.booknext.app.ai.PromptVersions
import com.booknext.app.ai.SpoilerGuard
import com.booknext.app.ai.SavedChat
import com.booknext.app.data.local.db.AnnotationEntity
import com.booknext.app.data.repository.AnnotationRepository
import com.booknext.app.data.repository.ChapterKnowledgeRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

/** 问这本书的一问一答（界面状态） */
data class AskTurn(
    val question: String,
    val answer: String = "",
    val loading: Boolean = true,
    val error: String? = null,
    val cites: List<CiteRef> = emptyList(),
    /** 回答里没有标出处时，列出参考过的原文 */
    val citesAreRefs: Boolean = false,
    /** 这条回答用的是哪个 AI 引擎，例如「在线 AI（硅基流动 · Qwen…）」（第八批：历史对话里注明） */
    val engine: String = "",
    /** B8：回答里提到的、但首次出场章节晚于当前读到位置的人名/地名——很可能是模型自己的预训练知识，不是材料本身 */
    val unreadMentions: List<String> = emptyList(),
    /** B8：开了防剧透、检索到了原文摘录，但回答里一个引用标记都没有——提示回答可能没有紧扣检索到的材料 */
    val uncited: Boolean = false,
)

/** 一个章节工具（本章要点 / 前情提要 / 人物关系）的结果 */
data class ToolUi(
    val text: String = "",
    val loading: Boolean = false,
    val error: String? = null,
    val fromCache: Boolean = false,
    /** 生成时读到哪一章（显示「基于读到第 N 节」） */
    val scope: String = "",
    /** B8：同 [AskTurn.unreadMentions] */
    val unreadMentions: List<String> = emptyList(),
)

/**
 * 「问这本书」和章节工具的逻辑：
 * - 在本书里本地检索相关段落交给 AI，回答带出处，点出处跳回原文；默认只用已读部分（防剧透），可以关。
 * - 多轮对话自动保存在本机（每本书最近 30 次），可以接着问、删除。
 * - 章节工具结果按「书 + 章 + 读到的大致位置 + 模型」缓存。
 * - 顶上的「AI 引擎」选在线 AI / 离线 AI（第八批），四个页签共用一个选择，和解读页各记各的。
 */
@HiltViewModel
class AiBookViewModel @Inject constructor(
    private val engine: AiEngine,
    private val settings: AiSettings,
    private val cache: AiCache,
    private val annotations: AnnotationRepository,
    private val chats: AiChatStore,
    @ApplicationContext private val ctx: Context,
    private val chapterKnowledge: ChapterKnowledgeRepository,
    private val knowledgeScheduler: BookKnowledgeScheduler,
) : ViewModel() {
    private val prefs = ctx.getSharedPreferences(AiSettings.PREFS, Context.MODE_PRIVATE)

    val corpus = AiCorpus.state

    init {
        // B7：B6 后台调度的真正触发点——AI 读书页打开后，全文切好段落（AiCorpus 发出非空 chapters）
        // 就顺手把这本书的知识库建起来；只在离线自动开工（计划书 17.2 原文"离线后台低优先级；
        // 在线先确认章数/费用"），在线场景的确认对话框是以后的事，这里先不自动跑，避免打开书就
        // 莫名其妙消耗在线额度。
        viewModelScope.launch {
            corpus.collect { snap ->
                if (snap != null && snap.bookKey == bookId && snap.chapters.isNotEmpty()) maybeStartKnowledgeBuild(snap.chapters)
            }
        }
        // 2026-12-05 第三轮复核修复新增：翻页/阅读位置变化时的自愈重启——只订阅"章节号"这一个维度并
        // distinctUntilChanged，章内滚动（同一章节号内进度百分比变化）不会触发，不会每帧都查一次数据库。
        // 判断权完全交给调度器（见 [maybeResumeOnReadingPositionChange]），不再用"位置是否等于上次
        // 开工锚点"这种一次性标记——那个标记在 B10 实测中就是"同一阅读位置连续提问，后台知识库建设
        // 永久停摆"这个 bug 的根因。
        viewModelScope.launch {
            corpus.filterNotNull().filter { it.bookKey == bookId }.map { it.pos.chapter }.distinctUntilChanged().collect {
                corpus.value?.takeIf { s -> s.bookKey == bookId && s.chapters.isNotEmpty() }?.let { maybeResumeOnReadingPositionChange(it.chapters) }
            }
        }
    }

    private val _tab = MutableStateFlow("ask")
    val tab: StateFlow<String> = _tab
    private val _guard = MutableStateFlow(prefs.getBoolean("spoiler_guard", true))
    val guard: StateFlow<Boolean> = _guard
    private val _turns = MutableStateFlow<List<AskTurn>>(emptyList())
    val turns: StateFlow<List<AskTurn>> = _turns
    private val _saved = MutableStateFlow<List<SavedChat>>(emptyList())
    val saved: StateFlow<List<SavedChat>> = _saved
    private val _tools = MutableStateFlow<Map<String, ToolUi>>(emptyMap())
    val tools: StateFlow<Map<String, ToolUi>> = _tools
    private val _toast = MutableStateFlow<String?>(null)
    /** B9：AI 读书里的人物列表——程序直接从知识库拿的（不经过 AI），人物关系工具页跑一次就顺带填好 */
    private val _peopleList = MutableStateFlow<List<CharacterCard.View>>(emptyList())
    val peopleList: StateFlow<List<CharacterCard.View>> = _peopleList
    /** 2026-12-05 A7 复核修复新增：在线引擎场景下，要新抽取多少章的确认提示——非空时界面显示一条
     * "检测到知识库未建或落后，是否现在建？"的确认行，数字就是这个值；用户确认或取消后置空。 */
    private val _knowledgeOffer = MutableStateFlow<Int?>(null)
    val knowledgeOffer: StateFlow<Int?> = _knowledgeOffer
    /** 2026-12-05 A7 复核修复新增：知识库后台构建的进度——直接转发调度器的全局进度表，界面按
     * [currentBookKey] 从表里取自己这本书的条目（见 [KnowledgeProgressRow]）。 */
    val knowledgeProgress: StateFlow<Map<String, KnowledgeBuildProgress>> = knowledgeScheduler.progress
    /** B9：人物卡展开后「让AI总结」的结果，按人物名字分开存，PeopleUi 复用 AssistantSheet 里的同名数据类（同包） */
    private val _characterSummaries = MutableStateFlow<Map<String, PeopleUi>>(emptyMap())
    val characterSummaries: StateFlow<Map<String, PeopleUi>> = _characterSummaries
    val toast: StateFlow<String?> = _toast
    fun consumeToast() { _toast.value = null }


    val config: StateFlow<AiConfig> = settings.config
    /** AI 读书选的 AI 引擎（在线 AI / 离线 AI，记住上次的） */
    private val _source = MutableStateFlow(AiSource.of(settings.bookSource))
    val source: StateFlow<AiSource> = _source
    /** A3：这本书的 AI 策略（跟随全局 / 仅本机 / 关闭 AI），和解读页各记各的全局引擎不同，这个是按书记的 */
    private val _bookPolicy = MutableStateFlow(BookAiPolicy.FOLLOW_GLOBAL)
    val bookPolicy: StateFlow<BookAiPolicy> = _bookPolicy

    fun setBookPolicy(p: BookAiPolicy) {
        settings.setBookPolicy(bookKey(), p)
        _bookPolicy.value = p
    }

    /** 换 AI 引擎：记住选择；章节工具的结果清掉，按新的引擎重新生成（换回来时上次的结果从本机缓存里直接出来） */
    fun setSource(s: AiSource) {
        if (s == _source.value) return
        settings.bookSource = s.key
        _source.value = s
        toolJobs.values.forEach { it.cancel() }; toolJobs.clear()
        _tools.value = emptyMap()
        knowledgeOfferAsked = false; _knowledgeOffer.value = null
        // 2026-12-05 第二轮复核修复：旧引擎可能还在跑后台抽取——start()时已经把具体的TextGenerator
        // 绑定死，不会跟着_source实时切换，明确取消，避免用户已经切到在线、本机任务还占着模型锁继续跑
        bookKey().takeIf { it.isNotBlank() }?.let { knowledgeScheduler.cancel(it) }
        // B7：切到离线 AI 时也补一次自动开工检查（例如这本书刚打开时还是在线，没有自动建知识库）
        corpus.value?.takeIf { it.bookKey == bookId && it.chapters.isNotEmpty() }?.let { maybeStartKnowledgeBuild(it.chapters) }
    }

    private var bookId = ""
    private var title = ""
    private var author = ""
    private var chatId = AiChats.newId()
    private var askJob: Job? = null
    private val toolJobs = HashMap<String, Job>()
    /** 2026-12-05 A7 复核修复新增：在线场景下这本书这次打开后有没有问过用户"要不要建知识库"——
     * 挡住 corpus 每次阅读位置变化都重新弹确认，只问一次；用户换了引擎（setSource）会重新允许问 */
    private var knowledgeOfferAsked = false

    fun open(bookId: String, title: String, author: String) {
        if (this.bookId != bookId) {
            askJob?.cancel(); toolJobs.values.forEach { it.cancel() }; toolJobs.clear()
            _turns.value = emptyList(); _tools.value = emptyMap(); chatId = AiChats.newId()
            knowledgeOfferAsked = false; _knowledgeOffer.value = null
        }
        this.bookId = bookId; this.title = title; this.author = author
        _source.value = AiSource.of(settings.bookSource)
        _bookPolicy.value = settings.bookPolicy(bookKey())
        viewModelScope.launch { _saved.value = chats.load(bookKey()) }
    }

    private fun bookKey(): String = bookId.ifBlank { corpus.value?.bookKey.orEmpty() }

    /** 2026-12-05 A7 复核修复新增：供界面从 [knowledgeProgress] 表里取出"这本书"对应的那一条 */
    fun currentBookKey(): String = bookKey()

    /**
     * B7：真正触发 B6 后台调度的地方。只有离线 AI 才自动开工（在线场景的确认章数/费用对话框留给以后，
     * 这里先不跑，避免用户还没点任何东西就在线花钱）；具体开不开工的判断交给
     * [tryAutoResume]（离线分支）——重复调用（阅读位置变化、手动切引擎）不会把正在跑
     * 的任务反复取消重开。
     *
     * 2026-12-05 A7 复核修复：在线场景不再永远不管——补上"先问要不要建"的入口（见类注释里
     * [BookKnowledgeAutoStartPolicy] 的说明）：弹出 [_knowledgeOffer] 让界面显示确认行，用户点确认后
     * 调 [confirmKnowledgeBuild] 才真正开工。离线分支额外把当前阅读章节带给调度器
     * （[AnchorOrder] 锚点优先排序要用）。
     */
    private fun maybeStartKnowledgeBuild(chapters: List<BookChapter>) {
        val bid = bookKey()
        if (bid.isBlank()) return
        if (BookKnowledgeAutoStartPolicy.shouldAutoStart(_source.value)) {
            tryAutoResume(chapters)
        } else if (!knowledgeOfferAsked) {
            knowledgeOfferAsked = true
            viewModelScope.launch {
                val pending = knowledgeScheduler.pendingChapterCount(bid, chapters.size)
                if (pending > 0) _knowledgeOffer.value = pending
            }
        }
    }

    /** 实际调用 scheduler.start()——被 [tryAutoResume] 和 [confirmKnowledgeBuild] 共用，
     * 避免两处各写一份几乎一样的开工逻辑 */
    private fun doStartKnowledgeBuild(bid: String, chapters: List<BookChapter>) {
        val scale = BookScale.of(chapters.size)
        val currentChapter = corpus.value?.pos?.chapter ?: 0
        knowledgeScheduler.start(bid, title, author, chapters, scale, currentChapter) { feature ->
            engine.chat(_source.value, feature = feature, bookKey = bid)
        }
    }

    /**
     * 2026-12-05 第三轮复核修复：自愈式重启的共用实现——判断权完全交给
     * [BookKnowledgeScheduler.shouldAutoResume]（没在跑 + 数据库里确实还有活没做完 + 不在失败冷却期），
     * 不再比较"阅读位置是否等于上次开工锚点"这种一次性标记。这解决了 B10 验收实测到的真实 bug：
     * 旧版"位置没变就不重启"在"同一阅读位置连续提问"这个最常见的使用场景下必然触发、无一例外——
     * [pauseForUserRequest] 取消后台任务时会把 [BookKnowledgeScheduler] 里这本书的进度条目直接清空，
     * 旧判断方式因此也读不到可靠的阶段信息；新判断方式直接查数据库，不受这个影响。
     * 被两个语义不同但判断逻辑完全一样的触发点共用（见 [resumeAfterUserRequest]/
     * [maybeResumeOnReadingPositionChange]），避免同一段判断逻辑抄两份。
     */
    private fun tryAutoResume(chapters: List<BookChapter>) {
        if (!BookKnowledgeAutoStartPolicy.shouldAutoStart(_source.value)) return
        val bid = bookKey()
        if (bid.isBlank() || chapters.isEmpty()) return
        viewModelScope.launch {
            val scale = BookScale.of(chapters.size)
            if (knowledgeScheduler.shouldAutoResume(bid, chapters, scale)) doStartKnowledgeBuild(bid, chapters)
        }
    }

    /** 用户发起的实时请求（问这本书/用完章节工具）结束后调用——不看阶段、不看位置，无条件尝试续上
     * （调度器内部会自己查数据库判断是否真的还有活要做，见 [tryAutoResume]）。解决"问一次问题，
     * 这本书的后台知识库建设就永久停了"这个 bug 的核心触发点。 */
    private fun resumeAfterUserRequest(chapters: List<BookChapter>) = tryAutoResume(chapters)

    /** 阅读位置（章节号）变化时调用——只在章节号真的变了才触发（见 init 块里的
     * `distinctUntilChanged`，章内滚动不算），带节流性质，避免每帧都查数据库。 */
    private fun maybeResumeOnReadingPositionChange(chapters: List<BookChapter>) = tryAutoResume(chapters)

    /** 用户在在线确认行里点了"现在建"——真正开工，逻辑和离线自动开工一致 */
    fun confirmKnowledgeBuild(chapters: List<BookChapter>) {
        _knowledgeOffer.value = null
        val bid = bookKey()
        if (bid.isBlank() || chapters.isEmpty()) return
        doStartKnowledgeBuild(bid, chapters)
    }

    /** 用户在在线确认行里点了"不用"——只是关掉这条提示，不阻止下次打开这本书时再问一次 */
    fun dismissKnowledgeOffer() { _knowledgeOffer.value = null }

    fun selectTab(t: String) { _tab.value = t }

    fun setGuard(on: Boolean) { _guard.value = on; prefs.edit().putBoolean("spoiler_guard", on).apply() }

    // ── 问这本书 ──
    fun newChat() { askJob?.cancel(); _turns.value = emptyList(); chatId = AiChats.newId() }

    fun loadChat(id: String) {
        val c = _saved.value.firstOrNull { it.id == id } ?: return
        askJob?.cancel()
        chatId = c.id
        _turns.value = c.turns.map { AskTurn(it.question, it.answer, loading = false, cites = it.cites, engine = it.engine) }
    }

    fun deleteChat(id: String) {
        val list = AiChats.remove(_saved.value, id)
        _saved.value = list
        if (id == chatId) newChat()
        viewModelScope.launch { chats.save(bookKey(), list) }
    }

    fun ask(question: String) {
        val q = question.trim()
        if (q.isEmpty() || _turns.value.lastOrNull()?.loading == true) return
        val snap = corpus.value
        if (snap == null) { _toast.value = "全文还在准备，请稍等几秒再问"; return }
        val history = _turns.value.filter { !it.loading && it.error == null && it.answer.isNotBlank() }.map { it.question to it.answer }
        val guard = _guard.value
        val idx = _turns.value.size
        val src = _source.value
        val bid = bookKey()
        val gen = engine.chat(src, feature = "ask_book", bookKey = bookKey())
        _turns.value = _turns.value + AskTurn(q, engine = "${src.label}（${gen.label}）")
        askJob = viewModelScope.launch {
            // 2026-12-05 A7 复核修复：用户发起的实时请求优先——让这本书的后台知识库抽取任务立刻让路，
            // 不会让这次提问排在后台一长串还没发出去的调用后面才轮到
            if (bid.isNotBlank()) knowledgeScheduler.pauseForUserRequest(bid)
            // 2026-12-05 第三轮复核修复：知识库辅助材料（OVERVIEW/RANGE 两种路由都可能用到）和覆盖范围
            // 说明，在下面的 withContext 块里按路由分别填充，统一传给 askBookMessages
            var knowledgeContext: List<String> = emptyList()
            var knowledgeCoverageNote = ""
            var overviewInsufficient = false
            // 超长篇问这本书要重新给全书分词打分，放主线程会卡住界面甚至触发系统 ANR
            // （2026-12-03 真机复现：凡人修仙传读到第1999章时，问这本书点发送后主线程卡在
            //  BookCorpus.search 里的 ArrayList.contains，5 秒无响应被系统判定 ANR 强制关闭）
            val excerpts = withContext(Dispatchers.Default) {
                // 2026-12-05 A7 复核修复：轻量意图路由（AskIntent）——"开头/结尾/第N章"这类位置词
                // 直接定位到那段材料；2026-12-05 第三轮复核修复新增范围型（"N章之后/以前"）限定在
                // 范围内检索；其余维持原来的 BM25 检索
                when (val route = AskIntent.route(q)) {
                    AskIntent.Route.RANGE -> {
                        val rangeRef = AskIntent.rangeRef(q)
                        if (rangeRef == null) {
                            // 理论不会发生：route 判定为 RANGE 但解析不出范围，退回常规检索保险
                            val pool = if (guard) BookCorpus.readOnly(snap.passages, snap.pos) else snap.passages
                            BookCorpus.search(q, pool, 6).ifEmpty { BookCorpus.nearPosition(snap.passages, if (guard) snap.pos else null, 6) }
                        } else {
                            // 反查"第N章"真正对应的下标——优先用标题里解析出的编号精确匹配，找不到才退回
                            // "数字减一"的旧算法兜底（见 BookCorpus.findChapterIndexByNumber 的类注释）
                            val lastChapterIdx = snap.chapters.maxOfOrNull { it.index } ?: 0
                            val anchorIdx = (BookCorpus.findChapterIndexByNumber(snap.chapters, rangeRef.number) ?: (rangeRef.number - 1))
                                .coerceIn(0, lastChapterIdx)
                            val readLimit = snap.pos.chapter
                            val rangeStart: Int
                            val rangeEnd: Int
                            val outOfBounds: Boolean
                            when (rangeRef.direction) {
                                AskIntent.RangeDirection.AFTER -> {
                                    val start = anchorIdx + 1
                                    if (guard && start > readLimit) { rangeStart = 0; rangeEnd = -1; outOfBounds = true }
                                    else {
                                        rangeStart = start
                                        rangeEnd = if (guard) readLimit else lastChapterIdx
                                        outOfBounds = rangeStart > rangeEnd
                                    }
                                }
                                AskIntent.RangeDirection.BEFORE -> {
                                    val end = (anchorIdx - 1).coerceAtMost(if (guard) readLimit else lastChapterIdx)
                                    rangeStart = 0; rangeEnd = end; outOfBounds = end < 0
                                }
                            }
                            if (outOfBounds) {
                                // 任何越界情况都不退回全书检索或书外常识——直接明确"超出已读范围"
                                emptyList()
                            } else {
                                if (bid.isNotBlank()) {
                                    val rangeSummaries = chapterKnowledge.summariesFor(bid)
                                        .filter { it.chapterIndex in rangeStart..rangeEnd }.sortedBy { it.chapterIndex }
                                    if (rangeSummaries.isNotEmpty()) {
                                        knowledgeContext = rangeSummaries.map { it.summary }
                                        knowledgeCoverageNote = "基于第${rangeStart + 1}~${rangeEnd + 1}章范围内已整理的材料，范围内还有未整理的章节不代表没有内容"
                                    }
                                }
                                val rangePool = (if (guard) BookCorpus.readOnly(snap.passages, snap.pos) else snap.passages)
                                    .filter { it.chapter in rangeStart..rangeEnd }
                                // 范围内先查知识库材料（已经拼进上面的 knowledgeContext），BM25 仍为空就在
                                // 范围内均匀取样，不整体兜底到全书——这是"1500章之后的重要人物"这类问题
                                // 之前会答偏到全书任意位置的根因
                                BookCorpus.search(q, rangePool, 6).ifEmpty { BookCorpus.sampleEvenly(rangePool, 2400) }
                            }
                        }
                    }
                    AskIntent.Route.POSITIONAL -> {
                        val explicitNumber = AskIntent.explicitChapterNumber(q)
                        val explicitIdx = explicitNumber?.let { n -> BookCorpus.findChapterIndexByNumber(snap.chapters, n) ?: (n - 1) }
                        val wantsOpening = AskIntent.wantsOpening(q)
                        val wantsEnding = AskIntent.wantsEnding(q)
                        val targetIdx = explicitIdx
                            ?: if (wantsOpening) 0
                            else if (wantsEnding) (if (guard) snap.pos.chapter else snap.chapters.size - 1)
                            else null
                        if (targetIdx == null) {
                            val pool = if (guard) BookCorpus.readOnly(snap.passages, snap.pos) else snap.passages
                            BookCorpus.search(q, pool, 6).ifEmpty { BookCorpus.nearPosition(snap.passages, if (guard) snap.pos else null, 6) }
                        } else if (guard && targetIdx > snap.pos.chapter) {
                            // 明确越界：问的位置超出已读范围，不能借"就近回退"或全书检索绕过防剧透
                            emptyList()
                        } else {
                            // 2026-12-05 第三轮复核修复：目标章节内容稀薄（空/太短/目录版权译后记等非正文板块）
                            // 时按方向就近回退最多 5 章，找不到就明确告知用户，不退回全书无约束检索
                            // （基督山伯爵"结局有何不同"这题答案唯一引用来源是"译后记"，就是这个问题的真实案例）
                            val guardLimit = if (guard) snap.pos.chapter else null
                            val direction = when {
                                explicitIdx != null -> BookCorpus.RetreatDirection.DECREASING_THEN_INCREASING
                                wantsEnding -> BookCorpus.RetreatDirection.DECREASING_ONLY
                                else -> BookCorpus.RetreatDirection.INCREASING_ONLY
                            }
                            BookCorpus.chapterMaterialWithFallback(snap.passages, snap.chapters, targetIdx, direction, guardLimit, 4000).orEmpty()
                        }
                    }
                    else -> {
                        // OVERVIEW（整体性问题，"从头到尾/主线/人物关系"）才去拼知识库材料——覆盖不够
                        // （KnowledgeCoverage 判定不行）就不拼，标记 overviewInsufficient 让模型知道不能把
                        // 当前材料当成已读完全书（2026-12-05 第三轮复核修复：之前覆盖不够时只是静默不拼材料，
                        // 没有告诉模型"这个问题本来需要全书视角"，模型可能继续凭常识给出确定性结论）
                        if (route == AskIntent.Route.OVERVIEW && bid.isNotBlank()) {
                            val completed = chapterKnowledge.summaryCompletedChapterIndices(bid)
                            val verdict = KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.SUMMARY, completed, snap.pos.chapter)
                            if (verdict.ok) {
                                knowledgeContext = chapterKnowledge.recapMaterial(bid, if (guard) snap.pos.chapter else snap.chapters.size - 1)
                                knowledgeCoverageNote = verdict.note
                            } else {
                                overviewInsufficient = true
                            }
                        }
                        val pool = if (guard) BookCorpus.readOnly(snap.passages, snap.pos) else snap.passages
                        var e = BookCorpus.search(q, pool, 6)
                        // 追问常常省略主语：搜不到时带上上一个问题再搜一次
                        if (e.isEmpty() && history.isNotEmpty()) e = BookCorpus.search(history.last().first + " " + q, pool, 6)
                        // 还是搜不到（笼统的问题，比如「到目前为止讲了什么？」）：用读到的位置附近、最近读过的几段，回答才有出处可跳
                        if (e.isEmpty()) e = BookCorpus.nearPosition(snap.passages, if (guard) snap.pos else null, 6)
                        e
                    }
                }
            }
            val msgs = ReadPrompts.askBookMessages(title, author, q, excerpts, history, guard, knowledgeContext, knowledgeCoverageNote, overviewInsufficient)
            val sb = StringBuilder()
            var failed: AiChunk.Failed? = null
            gen.stream(msgs).collect { c ->
                when (c) {
                    is AiChunk.Text -> { sb.append(c.text); update(idx) { copy(answer = sb.toString()) } }
                    is AiChunk.Failed -> failed = c
                    // A1 新增：首字慢的信号，这两处只是跟着滚动条等结果，不需要特别处理
                    is AiChunk.Stalled -> {}
                    AiChunk.Done -> {}
                }
            }
            val answer = sb.toString()
            val cited = ReadPrompts.citations(answer, excerpts.size)
            val refs = if (cited.isNotEmpty()) cited.map { n -> citeOf(n, excerpts[n - 1]) }
            else excerpts.take(3).mapIndexed { i, p -> citeOf(i + 1, p) }
            // B8：防剧透加强——引用检查 + 未读人名地名自动标注，都只在开着防剧透时才有意义
            // knownEntities() 要对人物+地点表分别分组/排序/合并，超长篇书这个表可能有几千行；
            // 和 withContext(Dispatchers.Default) 包住的其它全书扫描（见上面 excerpts 那段注释）同理，不能放主线程
            val unread = if (guard && bid.isNotBlank()) withContext(Dispatchers.Default) { SpoilerGuard.unreadMentions(answer, chapterKnowledge.knownEntities(bid), snap.pos.chapter) } else emptyList()
            val uncited = guard && excerpts.isNotEmpty() && cited.isEmpty()
            val f = failed
            update(idx) { copy(loading = false, error = f?.message, cites = refs, citesAreRefs = cited.isEmpty(),
                unreadMentions = unread, uncited = uncited) }
            if (f == null || f.partial) saveChat()
            // 2026-12-05 第三轮复核修复：用户这次请求结束了，把被 pauseForUserRequest 暂停的后台
            // 知识库建设重新接上，不会因为问了一次问题就让它永久停摆
            resumeAfterUserRequest(snap.chapters)
        }
    }

    private fun citeOf(n: Int, p: Passage) = CiteRef(n, p.chapter, p.progression, p.title, p.text.take(80))

    private fun update(idx: Int, f: AskTurn.() -> AskTurn) {
        _turns.value = _turns.value.mapIndexed { i, t -> if (i == idx) t.f() else t }
    }

    private fun saveChat() {
        val done = _turns.value.filter { !it.loading && it.answer.isNotBlank() }
        if (done.isEmpty()) return
        val chat = SavedChat(chatId, AiChats.titleFor(done.first().question),
            done.map { ChatTurn(it.question, it.answer, it.cites, it.engine) }, System.currentTimeMillis())
        val list = AiChats.upsert(_saved.value, chat)
        _saved.value = list
        viewModelScope.launch { chats.save(bookKey(), list) }
    }

    /** 跳到出处（阅读页收到后翻过去并高亮那一小段） */
    fun jump(c: CiteRef) {
        AiCorpus.requestJump(AiCorpus.Jump(c.chapter, c.progression, c.snippet.trim().take(14)))
    }

    // ── 章节工具 ──
    fun runTool(tool: ReadPrompts.Tool, force: Boolean) {
        val snap = corpus.value
        if (snap == null) { _toast.value = "全文还在准备，请稍等几秒"; return }
        val pos = snap.pos
        val guard = _guard.value
        val chapterTitle = snap.chapterTitle(pos.chapter)
        val scope = when (tool) {
            ReadPrompts.Tool.POINTS -> chapterTitle.ifBlank { "本节" }
            else -> if (tool == ReadPrompts.Tool.PEOPLE && !guard) "全书" else "读到「${chapterTitle.ifBlank { "第 ${pos.chapter + 1} 节" }}」为止"
        }
        val src = _source.value
        toolJobs[tool.key]?.cancel()
        setTool(tool) { ToolUi(loading = true, scope = scope) }
        val bid = bookKey()
        toolJobs[tool.key] = viewModelScope.launch {
            // 2026-12-05 A7 复核修复：用户发起的实时请求优先——章节工具同样让后台知识库抽取任务让路，
            // 理由和 ask() 一致，见那边的注释
            if (bid.isNotBlank()) knowledgeScheduler.pauseForUserRequest(bid)
            // 超长篇取材料（尤其前情提要/人物关系要在全书段落里抽样）放主线程同样会卡界面触发 ANR，
            // 和问这本书是同一类问题，挪到后台线程；参见上面 ask() 的说明
            //
            // B7：前情提要/人物关系优先改读 B4/B5 持久化的知识库（逐章摘要、跨章合并后的人物记录），
            // 不再临时从原文里均匀抽样——那是 A0 真机测试证实的根因（计划书 17.12.2）：材料来源是
            // "检索出来的相关内容"或"单章原文"时模型答得好，是"硬塞几百章材料进几千字预算"时才垂直下降。
            // 这本书的知识库还没建好时（刚打开、或者在线场景没有自动开工，参见 maybeStartKnowledgeBuild）
            // 退回原来的原文抽样，不留空白，等知识库建好后自然切换过去。
            val msgs = withContext(Dispatchers.Default) {
                when (tool) {
                    ReadPrompts.Tool.POINTS -> {
                        val material = BookCorpus.chapterMaterial(snap.passages, pos.chapter, if (guard) pos else null, 6000)
                        material.takeIf { it.isNotEmpty() }?.let { ReadPrompts.toolMessages(tool, title, author, chapterTitle, it) }
                    }
                    ReadPrompts.Tool.RECAP -> {
                        // 2026-12-05 A7 复核修复：知识库"非空就用"不检查覆盖范围会把零散、不连续的
                        // 几章材料当成"前情提要"喂给模型——改成按 KnowledgeCoverage 的三层判定，
                        // 覆盖不够时直接退回原文抽样，不是"有多少用多少"
                        // 第二轮复核修复：RECAP 只用摘要，不该被人物抽取失败连带拖累，改用摘要专属集合
                        val covered = bid.isNotBlank() &&
                            KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.RECAP, chapterKnowledge.summaryCompletedChapterIndices(bid), pos.chapter).ok
                        val summaries = if (covered) chapterKnowledge.recapMaterial(bid, pos.chapter) else emptyList()
                        if (summaries.isNotEmpty()) ReadPrompts.recapMessages(title, author, summaries)
                        else BookCorpus.recapMaterial(BookCorpus.readOnly(snap.passages, pos), 7000).takeIf { it.isNotEmpty() }
                            ?.let { ReadPrompts.toolMessages(tool, title, author, chapterTitle, it) }
                    }
                    ReadPrompts.Tool.PEOPLE -> {
                        // 同上：人物关系要求"当前章已覆盖 + 已读范围内没有大段空洞"才用知识库材料
                        // 第二轮复核修复：人物关系只用人物表，不该被摘要生成失败连带拖累，改用人物专属集合
                        val peopleUpto = if (guard) pos.chapter else (snap.chapters.maxOfOrNull { it.index } ?: pos.chapter)
                        val covered = bid.isNotBlank() &&
                            KnowledgeCoverage.evaluate(KnowledgeCoverage.Tool.PEOPLE, chapterKnowledge.characterCompletedChapterIndices(bid), peopleUpto).ok
                        val people = if (!covered) emptyList()
                            else if (guard) chapterKnowledge.mergedCharactersUpTo(bid, pos.chapter) else chapterKnowledge.mergedCharacters(bid)
                        // B9：AI 读书里加人物列表——和上面发给 AI 的材料同一份数据，直接列出来（不经过 AI），供人物卡展示
                        _peopleList.value = people.map { CharacterCard.build(it, people) }
                        if (people.isNotEmpty()) ReadPrompts.peopleMessages(title, author, people)
                        else BookCorpus.sampleEvenly(if (guard) BookCorpus.readOnly(snap.passages, pos) else snap.passages, 7000).takeIf { it.isNotEmpty() }
                            ?.let { ReadPrompts.toolMessages(tool, title, author, chapterTitle, it) }
                    }
                }
            }
            if (msgs == null) {
                setTool(tool) { ToolUi(error = if (tool == ReadPrompts.Tool.POINTS) "这一节还没有可用的文字" else "还没读到内容，读一会儿再来", scope = scope) }
                return@launch
            }
            val gen = engine.chat(src, feature = "tool_" + tool.key, bookKey = bid)
            // 位置按 10% 一档：读了一点点不必重新生成
            val bucket = (pos.progression * 10).toInt()
            // 2026-12-05 A7 复核修复（P4）：RECAP/PEOPLE 材料来自知识库，知识库内容变了（哪怕章节数
            // 没变，比如某一章被重新抽取覆盖）结果就该重新生成——换用知识库修订号，不再只靠章节位置拼；
            // POINTS 直接读原文、不接知识库，维持原来的位置分档
            val revisionPart = if (tool == ReadPrompts.Tool.RECAP || tool == ReadPrompts.Tool.PEOPLE) {
                if (bid.isBlank()) "0" else chapterKnowledge.revisionFor(bid).toString()
            } else bucket.toString()
            val key = AiCacheKeys.of("tool_" + tool.key, bid + "|" + pos.chapter + "|" + revisionPart + "|" + guard, "", gen.cacheTag, PromptVersions.TOOL)
            if (!force) cache.get(key)?.let { setTool(tool) { ToolUi(text = it, fromCache = true, scope = scope) }; return@launch }
            val sb = StringBuilder()
            var failed: AiChunk.Failed? = null
            gen.stream(msgs).collect { c ->
                when (c) {
                    is AiChunk.Text -> { sb.append(c.text); setTool(tool) { copy(text = sb.toString()) } }
                    is AiChunk.Failed -> failed = c
                    is AiChunk.Stalled -> {}
                    AiChunk.Done -> {}
                }
            }
            val f = failed
            val answer = sb.toString()
            // B8：章节工具同样可能被模型自己的预训练知识带出还没读到的名字，用同一套扫描；
            // 同上，knownEntities() 超长篇可能有几千行，不能放主线程
            val unread = if (guard && bid.isNotBlank() && answer.isNotBlank()) withContext(Dispatchers.Default) { SpoilerGuard.unreadMentions(answer, chapterKnowledge.knownEntities(bid), pos.chapter) } else emptyList()
            setTool(tool) { copy(loading = false, error = f?.message, unreadMentions = unread) }
            if (f == null && sb.isNotBlank()) cache.put(key, "tool", sb.toString())
            // 2026-12-05 第三轮复核修复：同上，章节工具用完后也把后台知识库建设接回去
            resumeAfterUserRequest(snap.chapters)
        }
    }

    private fun setTool(tool: ReadPrompts.Tool, f: ToolUi.() -> ToolUi) {
        _tools.value = _tools.value + (tool.key to (_tools.value[tool.key] ?: ToolUi()).f())
    }

    /** B9：AI 读书人物列表里点一张卡片的「让AI总结」——跟随 AI 读书本身已选的引擎，即 [_source]（计划书 17.2 原文） */
    fun summarizeCharacterInBook(card: CharacterCard.View) {
        val name = card.character.name
        val cur = _characterSummaries.value[name] ?: PeopleUi(card = card, checked = true)
        val gen = engine.chat(_source.value, feature = "character_summary", bookKey = bookKey())
        val key = AiCacheKeys.of("character_summary", name, card.character.appearances.toString(), gen.cacheTag, PromptVersions.EXPLAIN)
        val msgs = ReadPrompts.characterSummaryMessages(title, author, card)
        viewModelScope.launch {
            val cached = cache.get(key)
            if (cached != null) { _characterSummaries.value = _characterSummaries.value + (name to cur.copy(summary = cached, summaryLoading = false, summaryFromCache = true)); return@launch }
            _characterSummaries.value = _characterSummaries.value + (name to cur.copy(summary = "", summaryLoading = true, summaryError = null, summaryFromCache = false))
            val sb = StringBuilder()
            var failed: AiChunk.Failed? = null
            gen.stream(msgs).collect { c ->
                when (c) {
                    is AiChunk.Text -> { sb.append(c.text); _characterSummaries.value = _characterSummaries.value + (name to (_characterSummaries.value[name] ?: cur).copy(summary = sb.toString())) }
                    is AiChunk.Failed -> failed = c
                    is AiChunk.Stalled -> {}
                    AiChunk.Done -> {}
                }
            }
            val f = failed
            _characterSummaries.value = _characterSummaries.value + (name to (_characterSummaries.value[name] ?: cur).copy(summaryLoading = false, summaryError = f?.message))
            if (f == null && sb.isNotBlank()) cache.put(key, "character_summary", sb.toString())
        }
    }


    /** 存一条笔记：有出处时挂在那段原文上（会在正文里划线），没有就挂在当前读到的位置 */
    fun saveNote(text: String, cite: CiteRef?, quoteText: String) {
        if (text.isBlank()) return
        val snap = corpus.value
        val ch = cite?.chapter ?: snap?.pos?.chapter ?: 0
        val prog = cite?.progression ?: snap?.pos?.progression ?: 0.0
        val href = snap?.href(ch).orEmpty()
        val chapterTitle = snap?.chapterTitle(ch).orEmpty()
        val locator = if (href.isBlank()) "" else Excerpts.tagLocator(MiniJson.write(linkedMapOf(
            "href" to href, "type" to "application/xhtml+xml",
            "locations" to mapOf("progression" to prog),
            "text" to mapOf("highlight" to quoteText.take(80)),
        )), chapterTitle, null)
        viewModelScope.launch(Dispatchers.IO) {
            val mp = SelectionMenuPrefs(ctx)
            annotations.upsert(AnnotationEntity(
                id = UUID.randomUUID().toString(), bookId = bookId, locatorJson = locator,
                type = mp.lastKind.key, color = mp.lastColor.color, note = text.trim(),
                selectedText = quoteText.trim().take(300), source = "ai",
            ))
            _toast.value = "已存入笔记"
        }
    }

    override fun onCleared() { askJob?.cancel(); toolJobs.values.forEach { it.cancel() } }
}

private fun copyText(ctx: Context, text: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    cm.setPrimaryClip(android.content.ClipData.newPlainText("BookNext", text))
    Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
}

/** Markdown 里的一块：普通文字，或者一张表格（第一行是表头） */
sealed class MdBlock {
    data class Para(val text: String) : MdBlock()
    data class Table(val rows: List<List<String>>) : MdBlock()
}

/** 把 AI 的回答拆成「文字块 / 表格块」（纯函数，可单元测试）；表格的分隔行 |---|---| 去掉 */
object MdBlocks {
    fun parse(text: String): List<MdBlock> {
        val lines = text.replace("\r\n", "\n").split('\n')
        val out = ArrayList<MdBlock>()
        val buf = StringBuilder()
        fun flush() {
            val t = buf.toString().trim('\n').trimEnd()
            if (t.isNotBlank()) out.add(MdBlock.Para(t))
            buf.clear()
        }
        var i = 0
        while (i < lines.size) {
            val l = lines[i].trim()
            if (l.startsWith("|") && l.count { it == '|' } >= 2) {
                flush()
                val rows = ArrayList<List<String>>()
                while (i < lines.size && lines[i].trim().startsWith("|")) {
                    val cells = lines[i].trim().trim('|').split('|').map { it.trim() }
                    val separator = cells.all { c -> c.isNotEmpty() && c.all { it == '-' || it == ':' } }
                    if (!separator) rows.add(cells)
                    i++
                }
                if (rows.isNotEmpty()) out.add(MdBlock.Table(rows))
                continue
            }
            buf.append(lines[i]).append('\n')
            i++
        }
        flush()
        return out
    }
}

/** 简单 Markdown：表格画成一行一行的格子，其余交给 mdLite（加粗、标题、列表） */
@Composable
fun MarkdownBlock(text: String) {
    val blocks = remember(text) { MdBlocks.parse(text) }
    Column {
        blocks.forEach { b ->
            when (b) {
                is MdBlock.Para -> Text(mdLite(b.text), style = MaterialTheme.typography.bodyLarge)
                is MdBlock.Table -> Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Column(Modifier.padding(8.dp)) {
                        b.rows.forEachIndexed { r, cells ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                cells.forEach { c ->
                                    Text(mdLite(c), style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (r == 0) FontWeight.Bold else null, modifier = Modifier.weight(1f).padding(end = 6.dp))
                                }
                            }
                            if (r == 0) HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

/** AI 读书：问这本书 / 本章要点 / 前情提要 / 人物关系 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AiBookSheet(vm: AiBookViewModel, onDismiss: () -> Unit, onOpenAiSettings: () -> Unit) {
    val ctx = LocalContext.current
    val tab by vm.tab.collectAsState()
    val snap by vm.corpus.collectAsState()
    val toast by vm.toast.collectAsState()
    val src by vm.source.collectAsState()
    val cfg by vm.config.collectAsState()
    val bookPolicy by vm.bookPolicy.collectAsState()
    val usable = cfg.usable(src)
    LaunchedEffect(toast) { toast?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show(); vm.consumeToast() } }
    // 和阅读助手一样：卡片一打开就是固定高度（内容占满卡片，在里面滚动），先停在半屏，随时能拖到全屏，
    // 不再跟着生成的字一点点变高（以前结果没出完时往上拖会弹回去）
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    // 选中的 AI 引擎还没配好时，提示直接全屏
    ExpandWhen(sheet, !usable)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        // 键盘弹起（三步配置、继续问、问这本书的输入框）时展开到全屏，输入框和按钮不被键盘挡住。
        // 在卡片自己的内容里读键盘状态：卡片是单独的窗口，外面读不到它的键盘
        val imeShown = WindowInsets.isImeVisible
        ExpandWhen(sheet, imeShown)
        Column(Modifier.fillMaxWidth().fillMaxHeight().imePadding().padding(horizontal = 16.dp).padding(bottom = 12.dp).semantics { contentDescription = "AI 读书" }) {
            Text("AI 读书", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            val tabs = listOf("ask" to "问这本书") + ReadPrompts.Tool.entries.map { it.key to it.label }
            // 4 个页签等宽排开，字号按屏幕宽度和系统字体大小自动缩小，保证「人物关系」整个显示（以前右边被截成「人物关」）
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
                val longest = tabs.maxOf { it.second.length }.coerceAtLeast(1)
                val fit = BookTabs.fontSizeSp(maxWidth.value, tabs.size, longest, fontScale)
                TabRow(selectedTabIndex = tabs.indexOfFirst { it.first == tab }.coerceAtLeast(0), containerColor = Color.Transparent, divider = {}) {
                    tabs.forEach { (k, label) ->
                        Tab(selected = tab == k, onClick = { vm.selectTab(k) },
                            text = { Text(label, maxLines = 1, softWrap = false, fontSize = fit.sp) })
                    }
                }
            }
            // AI 引擎：页签下面、开关上面（第八批草图 ③），四个页签共用
            Spacer(Modifier.height(6.dp))
            AiSourceRow(src, cfg, "AI 读书用的 AI 引擎") { vm.setSource(it) }
            BookAiPolicyRow(bookPolicy) { vm.setBookPolicy(it) }
            Spacer(Modifier.height(4.dp))
            when {
                bookPolicy.blocks(src) -> {
                    // A3：这本书的策略挡住了，和"没配置好"分开提示；没有可点的按钮——改策略的入口就在上面那一行
                    val title = if (bookPolicy == BookAiPolicy.OFF) "这本书已关闭 AI" else "这本书已设置为「仅本机」"
                    val body = if (bookPolicy == BookAiPolicy.OFF) "问这本书、章节工具都不可用；可以在上面把本书 AI 策略改回「跟随全局」或「仅本机」。"
                        else "不能用在线 AI；可以在上面换成离线 AI，或把本书 AI 策略改回「跟随全局」。"
                    EngineNotReadyCard(title, body)
                    Spacer(Modifier.height(24.dp))
                    return@Column
                }
                !usable && src == AiSource.CLOUD -> {
                    Text("在线 AI 还没连接：连接你自己的在线 AI 服务后，就能问这本书、看本章要点和前情提要；也可以在上面换成离线 AI。",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = onOpenAiSettings) { Text("去设置 AI") }
                    Spacer(Modifier.height(24.dp))
                    return@Column
                }
                !usable -> {
                    EngineNotReadyCard("离线 AI 还没准备好",
                        "设置里选的本机模型「${cfg.localLabel}」还没下载或导入。长书、要看全书的问题适合用在线 AI；短书或没网时可以用离线 AI。",
                        "去下载本机模型", onOpenAiSettings)
                    Spacer(Modifier.height(24.dp))
                    return@Column
                }
                snap == null -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                        Text("正在准备全文…（扫描版 PDF 要先识别文字）", style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(24.dp))
                    return@Column
                }
            }
            KnowledgeOfferRow(vm, snap?.chapters.orEmpty())
            KnowledgeProgressRow(vm)
            GuardRow(vm)
            if (tab == "ask") AskPage(vm, ctx)
            else ReadPrompts.Tool.entries.firstOrNull { it.key == tab }?.let { ToolPage(vm, it, ctx) }
        }
    }
}

@Composable
private fun KnowledgeOfferRow(vm: AiBookViewModel, chapters: List<BookChapter>) {
    // 2026-12-05 A7 复核修复新增：在线引擎场景下"检测到知识库未建或落后，是否现在建？"的确认入口——
    // 之前 BookKnowledgeAutoStartPolicy.shouldAutoStart 只有离线才自动开工，在线这里一直没有UI接入点
    val pending by vm.knowledgeOffer.collectAsState()
    val count = pending ?: return
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("检测到知识库还没建好（需新抽取 $count 章），在线引擎每次调用都会产生真实花费，是否现在建？",
                style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.dismissKnowledgeOffer() }) { Text("不用") }
            TextButton(onClick = { vm.confirmKnowledgeBuild(chapters) }) { Text("现在建") }
        }
    }
}

@Composable
private fun KnowledgeProgressRow(vm: AiBookViewModel) {
    // 2026-12-05 A7 复核修复新增：知识库构建进度——之前 KnowledgeBuildProgressText/progressFor
    // 全项目无调用点，进度完全不可见
    val progressMap by vm.knowledgeProgress.collectAsState()
    val progress = progressMap[vm.currentBookKey()] ?: return
    if (progress.phase == KnowledgeBuildPhase.IDLE || progress.phase == KnowledgeBuildPhase.DONE) return
    Text(KnowledgeBuildProgressText.describe(progress), style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
}

@Composable
private fun GuardRow(vm: AiBookViewModel) {
    val guard by vm.guard.collectAsState()
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("只用我读过的部分", style = MaterialTheme.typography.labelLarge)
            Text(if (guard) "防剧透：不会用到后面还没读的内容" else "会用到全书内容，可能剧透", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = guard, onCheckedChange = { vm.setGuard(it) }, modifier = Modifier.semantics { contentDescription = "只用读过的部分" })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.AskPage(vm: AiBookViewModel, ctx: Context) {
    val turns by vm.turns.collectAsState()
    val saved by vm.saved.collectAsState()
    var historyOpen by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box {
            TextButton(onClick = { historyOpen = true }, enabled = saved.isNotEmpty()) {
                Icon(Icons.Default.History, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("历史对话（${saved.size}）")
            }
            DropdownMenu(expanded = historyOpen, onDismissRequest = { historyOpen = false }) {
                saved.forEach { c ->
                    DropdownMenuItem(
                        text = { Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        onClick = { historyOpen = false; vm.loadChat(c.id) },
                        trailingIcon = {
                            IconButton(onClick = { vm.deleteChat(c.id) }) { Icon(Icons.Default.DeleteOutline, contentDescription = "删除这次对话") }
                        },
                    )
                }
            }
        }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { vm.newChat() }, enabled = turns.isNotEmpty()) {
            Icon(Icons.Default.Add, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("新对话")
        }
    }
    val askScroll = rememberScrollState()
    FollowBottom(askScroll, turns.lastOrNull()?.loading == true)
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(askScroll)) {
        if (turns.isEmpty()) {
            Text("问问这本书：回答会标出依据的原文，点一下就能跳回去。", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("到目前为止讲了什么？", "主要人物有哪些？", "最重要的观点是什么？", "有哪些值得注意的细节？").forEach { s ->
                    SuggestionChip(onClick = { vm.ask(s) }, label = { Text(s) })
                }
            }
        }
        turns.forEach { t -> AskTurnView(vm, t, ctx) }
    }
    var q by remember { mutableStateOf("") }
    val busy = turns.lastOrNull()?.loading == true
    OutlinedTextField(
        value = q, onValueChange = { q = it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        placeholder = { Text("问这本书…") }, singleLine = true,
        trailingIcon = {
            IconButton(onClick = { val s = q; q = ""; vm.ask(s) }, enabled = q.isNotBlank() && !busy) {
                Icon(Icons.Default.Send, contentDescription = "发送问题")
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AskTurnView(vm: AiBookViewModel, t: AskTurn, ctx: Context) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.padding(top = 10.dp, bottom = 6.dp)) {
        Text(t.question, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
    }
    when {
        t.answer.isEmpty() && t.loading -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("正在书里找答案…")
        }
        t.answer.isNotEmpty() -> MarkdownBlock(t.answer)
    }
    t.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    // B8：未读人名地名自动标注——回答里提到的、还没读到的名字
    if (!t.loading && t.unreadMentions.isNotEmpty()) {
        Text("⚠ 可能提到了你还没读到的内容：${t.unreadMentions.joinToString("、")}", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
    }
    // B8：引用检查——开了防剧透、检索到了原文，但回答一个引用都没标，提示可能没紧扣材料
    if (!t.loading && t.uncited) {
        Text("ⓘ 这次回答没有标出引用的原文，可能部分依赖了模型自身已有的书籍知识", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    }
    if (!t.loading && t.engine.isNotBlank()) Text("回答来自：${t.engine}", style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    if (!t.loading && t.cites.isNotEmpty()) {
        Text(if (t.citesAreRefs) "参考的原文" else "出处", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        t.cites.forEach { c ->
            Row(Modifier.fillMaxWidth().clickable { vm.jump(c) }.padding(vertical = 4.dp).semantics { contentDescription = "跳到出处 ${c.n}" },
                verticalAlignment = Alignment.Top) {
                Text("[${c.n}]", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text(c.title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Text(c.snippet, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Icon(Icons.Default.OpenInNew, null, Modifier.size(14.dp))
            }
        }
    }
    if (!t.loading && t.answer.isNotBlank()) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = { copyText(ctx, t.answer) }) { Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("复制") }
            TextButton(onClick = {
                val c = t.cites.firstOrNull()
                vm.saveNote("问：${t.question}\n答：${t.answer}", c, c?.snippet ?: t.question)
            }) { Icon(Icons.Default.EditNote, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("存入笔记") }
        }
    }
}

@Composable
private fun ColumnScope.ToolPage(vm: AiBookViewModel, tool: ReadPrompts.Tool, ctx: Context) {
    val tools by vm.tools.collectAsState()
    val st = tools[tool.key] ?: ToolUi()
    val src by vm.source.collectAsState()
    // 换了 AI 引擎时结果已清掉：按新的引擎重新生成
    LaunchedEffect(tool, src) { if (vm.tools.value[tool.key] == null) vm.runTool(tool, false) }
    val toolScroll = rememberScrollState()
    FollowBottom(toolScroll, st.loading)
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(toolScroll)) {
        if (st.scope.isNotBlank()) Text("基于：${st.scope}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        when {
            st.text.isEmpty() && st.loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("正在整理…")
            }
            st.text.isNotEmpty() -> MarkdownBlock(st.text)
        }
        if (tool == ReadPrompts.Tool.PEOPLE && !st.loading) PeopleListBlock(vm)
        st.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        // B8：未读人名地名自动标注——章节工具的结果同样可能带出还没读到的名字
        if (!st.loading && st.unreadMentions.isNotEmpty()) {
            Text("⚠ 可能提到了你还没读到的内容：${st.unreadMentions.joinToString("、")}", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
        }
        if (st.fromCache) Text("（上次的结果，已存在本机；想要新的就点「重新生成」）", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!st.loading) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = { vm.runTool(tool, true) }) { Icon(Icons.Default.Refresh, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("重新生成") }
                if (st.text.isNotBlank()) {
                    TextButton(onClick = { copyText(ctx, st.text) }) { Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("复制") }
                    TextButton(onClick = { vm.saveNote("${tool.label}：\n${st.text}", null, tool.label) }) {
                        Icon(Icons.Default.EditNote, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("存入笔记")
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/**
 * B9：AI 读书「人物」工具页里的人物列表——程序直接从知识库拿的数据（和上面 AI 写的表格是同一份材料，
 * 这里只是多展示一遍结构化的卡片），按出场次数从多到少（[CharacterCard.View] 来自 [ReadPrompts.Tool.PEOPLE]
 * 的材料组装，已经是这个顺序）。点一张卡片可以展开它的「让AI总结」。
 */
@Composable
private fun PeopleListBlock(vm: AiBookViewModel) {
    val people by vm.peopleList.collectAsState()
    val summaries by vm.characterSummaries.collectAsState()
    if (people.isEmpty()) return
    var expanded by remember { mutableStateOf<String?>(null) }
    Spacer(Modifier.height(10.dp))
    Text("人物列表", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    people.forEach { card ->
        val name = card.character.name
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(10.dp))
                .clickable { expanded = if (expanded == name) null else name }) {
            Column(Modifier.padding(10.dp)) {
                Text("$name · 出场 ${card.character.appearances} 章", style = MaterialTheme.typography.bodyMedium)
                if (expanded == name) {
                    Spacer(Modifier.height(6.dp))
                    CharacterCardBlock(summaries[name] ?: PeopleUi(card = card, checked = true), onSummarize = { vm.summarizeCharacterInBook(card) })
                }
            }
        }
    }
}

/** AI 读书顶上页签的字号（纯计算，可单元测试） */
object BookTabs {
    /** 每个页签左右各 16dp 的内边距（Material 3 的 Tab） */
    private const val TAB_PADDING_DP = 32f

    /**
     * [widthDp] 宽的一行里放 [count] 个等宽页签、最长的页签有 [chars] 个字时，字号最大能用多少 sp（14 到 10 之间）。
     * 中文一个字约等于一个字号宽；[fontScale] 是系统「字体大小」的放大倍数（sp 换成 dp 要乘它）。
     */
    fun fontSizeSp(widthDp: Float, count: Int, chars: Int, fontScale: Float): Float {
        if (count <= 0 || chars <= 0) return 14f
        val perTab = widthDp / count - TAB_PADDING_DP
        val fit = perTab / (chars * fontScale.coerceAtLeast(0.5f))
        return fit.coerceIn(10f, 14f)
    }
}
