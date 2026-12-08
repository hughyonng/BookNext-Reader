package com.booknext.app.ui.reader

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.ai.AiCache
import com.booknext.app.ai.AiCacheKeys
import com.booknext.app.ai.AiChunk
import com.booknext.app.ai.AiClient
import com.booknext.app.ai.AiConfig
import com.booknext.app.ai.AiEngine
import com.booknext.app.ai.AiInstruction
import com.booknext.app.ai.AiInstructionStore
import com.booknext.app.ai.AiProvider
import com.booknext.app.ai.AiProviders
import com.booknext.app.ai.BookAiPolicy
import com.booknext.app.ai.AiSettings
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.ChatMessage
import com.booknext.app.ai.AiCorpus
import com.booknext.app.ai.CharacterCard
import com.booknext.app.ai.ContentKind
import com.booknext.app.ai.ExplainDepth
import com.booknext.app.ai.Prompts
import com.booknext.app.ai.PromptVersions
import com.booknext.app.ai.ReadPrompts
import com.booknext.app.data.repository.ChapterKnowledgeRepository
import com.booknext.app.data.local.db.AnnotationEntity
import com.booknext.app.data.remote.OnlineTranslator
import com.booknext.app.offline.OfflineTranslator
import com.booknext.app.offline.TrEngine
import com.booknext.app.data.repository.AnnotationRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

/** 翻译页签的状态 */
data class TranslateUi(
    val lookup: Boolean = false,
    /** 用户选的「译成」：auto 或语言代码 */
    val chosen: String = "auto",
    /** 实际用的目标语言 */
    val target: String = "zh-CN",
    /** 这次用的 AI 引擎：cloud / hunyuan / local / general（见 TrEngine） */
    val engine: String = "general",
    /** 在线翻译时实际用的那一家（「微软翻译」或「谷歌翻译」），其他引擎为空 */
    val service: String = "",
    val text: String = "",
    val loading: Boolean = false,
    val error: String? = null,
    /** 译文下方的小字说明（例如「谷歌翻译不可用（…），已用微软翻译」） */
    val note: String? = null,
    val fromCache: Boolean = false,
    /** 选中的引擎还没配好（没填 Key、没下载模型）时，要显示配置引导的那个引擎；null = 不用 */
    val setup: TrEngine? = null,
    /** 为什么还不能用（显示在配置引导里） */
    val setupReason: String? = null,
)

/** 解读页签里的一问一答 */
data class ExplainTurn(
    val question: String,
    val answer: String = "",
    val loading: Boolean = true,
    val error: String? = null,
    val fromCache: Boolean = false,
)

/**
 * B9：长按面板「人物」页签的状态——内容是程序从知识库直接拿的（[CharacterCard.View]），不经过 AI；
 * [checked] 区分「还没查过」和「查过了但没命中」，后者才显示「未收录」，前者显示加载中，避免闪烁成「未收录」。
 * [summary]/[summaryLoading]/[summaryError] 是底部「让AI总结」按钮的结果，按需才生成。
 */
data class PeopleUi(
    val card: CharacterCard.View? = null,
    val checked: Boolean = false,
    val summary: String = "",
    val summaryLoading: Boolean = false,
    val summaryError: String? = null,
    val summaryFromCache: Boolean = false,
)

/** 面板里三步配置 */
data class SetupUi(
    val provider: AiProvider = AiProviders.SILICONFLOW,
    val key: String = "",
    /** Ollama / 自定义服务要填地址；自定义服务还要填模型 */
    val base: String = provider.baseUrl,
    val model: String = provider.defaultModel,
    val testing: Boolean = false,
    val message: String? = null,
    val ok: Boolean = false,
)

/**
 * 阅读助手面板（翻译 | 解读）的逻辑。第八批（11-27）起：
 * - 翻译 / 查词页的「AI 引擎」四个按钮（在线 AI、混元翻译、离线 AI、通用翻译）选中谁就用谁，不再自动换；
 * - 解读页的「AI 引擎」两个按钮（在线 AI、离线 AI），和 AI 读书各记各的；
 * - 选中的那一类还没配好时显示它的配置引导（在线 AI 是面板里的三步配置，其他是去设置下载）。
 * 结果缓存在本机（按引擎和模型分开）；解读只发选区之前的内容（不剧透），能换问法、能追问，关掉面板就清空对话。
 */
@HiltViewModel
class AssistantViewModel @Inject constructor(
    private val settings: AiSettings,
    private val client: AiClient,
    private val cache: AiCache,
    /** 在线翻译（微软 / 谷歌，设置里选先用哪家） */
    private val online: OnlineTranslator,
    private val annotations: AnnotationRepository,
    /** AI 生成引擎：按页面上选的在线 AI / 离线 AI 给出生成器 */
    private val aiEngine: AiEngine,
    private val instructionStore: AiInstructionStore,
    /** 离线翻译（腾讯混元 Hy-MT3，模型在设置里下载） */
    private val offline: OfflineTranslator,
    @ApplicationContext private val ctx: Context,
    /** B9：人物卡——直接查知识库，不经过 AI */
    private val chapterKnowledge: ChapterKnowledgeRepository,
) : ViewModel() {
    val config: StateFlow<AiConfig> = settings.config
    /** 解读面板里的指令（内置 + 自建，按用户排的顺序） */
    val instructions: StateFlow<List<AiInstruction>> = instructionStore.list

    private val _payload = MutableStateFlow<SelectionPayload?>(null)
    val payload: StateFlow<SelectionPayload?> = _payload
    private val _tab = MutableStateFlow("translate")
    val tab: StateFlow<String> = _tab
    private val _tr = MutableStateFlow(TranslateUi())
    val tr: StateFlow<TranslateUi> = _tr
    private val _turns = MutableStateFlow<List<ExplainTurn>>(emptyList())
    val turns: StateFlow<List<ExplainTurn>> = _turns
    private val _setup = MutableStateFlow(SetupUi())
    private val _people = MutableStateFlow(PeopleUi())
    val people: StateFlow<PeopleUi> = _people
    val setup: StateFlow<SetupUi> = _setup

    private val _depth = MutableStateFlow(ExplainDepth.of(settings.explainDepth))
    val depth: StateFlow<ExplainDepth> = _depth
    /** 选中内容的类型（小说 / 社科 / 古文诗词 / 外文 / 一般），决定从哪些角度讲 */
    private val _kind = MutableStateFlow(ContentKind.GENERAL)
    val kind: StateFlow<ContentKind> = _kind
    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast
    fun consumeToast() { _toast.value = null }
    /** 翻译 / 查词页选的 AI 引擎（四选一，记住上次的） */
    private val _trEngine = MutableStateFlow(TrEngine.of(settings.engine))
    val trEngine: StateFlow<TrEngine> = _trEngine
    /** 解读页选的 AI 引擎（在线 AI / 离线 AI，记住上次的） */
    private val _exSource = MutableStateFlow(AiSource.of(settings.explainSource))
    val exSource: StateFlow<AiSource> = _exSource
    /** A3：这本书的 AI 策略（跟随全局 / 仅本机 / 关闭 AI）；AI 读书页也有同一个值（按书记，不按功能记） */
    private val _bookPolicy = MutableStateFlow(BookAiPolicy.FOLLOW_GLOBAL)
    val bookPolicy: StateFlow<BookAiPolicy> = _bookPolicy

    fun setBookPolicy(p: BookAiPolicy) {
        settings.setBookPolicy(bookId, p)
        _bookPolicy.value = p
    }

    private var bookId = ""
    private var bookTitle = ""
    private var bookAuthor = ""
    private var trJob: Job? = null
    private var exJob: Job? = null
    private var peopleJob: Job? = null
    private var history: List<ChatMessage> = emptyList()
    /** 每一问发出去的完整消息（重新生成时原样再发一次） */
    private val turnInputs = ArrayList<List<ChatMessage>>()
    private var trStarted = false
    private var exStarted = false
    private var peopleChecked = false

    fun open(p: SelectionPayload, startTab: String, bookId: String, title: String, author: String) {
        close()
        this.bookId = bookId; bookTitle = title; bookAuthor = author
        // 「简要 / 详细」在设置页（我的 → 设置 → AI 助手 → 高级）也能改：这个面板的状态跟着阅读页一直活着，
        // 只在创建时读过一次，设置里改了不跟着变（run 62 的 127d）。每次打开面板重新读一遍
        _depth.value = ExplainDepth.of(settings.explainDepth)
        _trEngine.value = TrEngine.of(settings.engine)
        _exSource.value = AiSource.of(settings.explainSource)
        _bookPolicy.value = settings.bookPolicy(bookId)
        _payload.value = p
        _tab.value = startTab
        val c0 = config.value
        _setup.value = SetupUi(provider = c0.provider, base = c0.baseUrl, model = c0.model)
        startTab(startTab)
        lookupPeople(p.text)
    }

    fun close() {
        trJob?.cancel(); exJob?.cancel()
        _payload.value = null
        _tr.value = TranslateUi()
        _turns.value = emptyList()
        history = emptyList()
        turnInputs.clear()
        trStarted = false; exStarted = false
        peopleJob?.cancel()
        _people.value = PeopleUi()
        peopleChecked = false
    }

    fun selectTab(t: String) { _tab.value = t; startTab(t) }

    private fun startTab(t: String) {
        if (t == "translate" && !trStarted) { trStarted = true; translate(false) }
        if (t == "explain" && !exStarted && config.value.usable(_exSource.value)) { exStarted = true; explainFirst(false) }
        if (t == "people" && !peopleChecked) _payload.value?.let { lookupPeople(it.text) }
    }

    /**
     * B9：长按命中人物表或别名时，直接从知识库拿卡片数据（不经过 AI），命中就自动把面板切到「人物」页签
     * （计划书 17.2 原文）；没命中也标记为"查过了"，交给界面显示「未收录」，不现编。防剧透口径固定用
     * 当前读到的章节（AiCorpus 里记的阅读位置），和这本书 bookKey 对不上时（比如刚换书）就不限制范围。
     */
    private fun lookupPeople(text: String) {
        val bid = bookId
        if (bid.isBlank()) { _people.value = PeopleUi(checked = true); peopleChecked = true; return }
        peopleJob?.cancel()
        peopleJob = viewModelScope.launch {
            val snap = AiCorpus.state.value
            val upto = snap?.takeIf { it.bookKey == bid }?.pos?.chapter
            val card = chapterKnowledge.characterCard(bid, text, upto)
            peopleChecked = true
            _people.value = PeopleUi(card = card, checked = true)
            if (card != null) _tab.value = "people"
        }
    }

    /** B9：人物卡底部「让AI总结他到目前为止的经历」——跟随本面板（长按面板）已选的引擎，即 [exSource]（和解读页同一个值） */
    fun summarizeCharacter() {
        val card = _people.value.card ?: return
        val gen = aiEngine.chat(_exSource.value, feature = "character_summary", bookKey = bookId)
        val key = AiCacheKeys.of("character_summary", card.character.name, card.character.appearances.toString(), gen.cacheTag, PromptVersions.EXPLAIN)
        val msgs = ReadPrompts.characterSummaryMessages(bookTitle, bookAuthor, card)
        viewModelScope.launch {
            val cached = cache.get(key)
            if (cached != null) { _people.value = _people.value.copy(summary = cached, summaryLoading = false, summaryFromCache = true); return@launch }
            _people.value = _people.value.copy(summary = "", summaryLoading = true, summaryError = null, summaryFromCache = false)
            val sb = StringBuilder()
            var failed: AiChunk.Failed? = null
            gen.stream(msgs).collect { c ->
                when (c) {
                    is AiChunk.Text -> { sb.append(c.text); _people.value = _people.value.copy(summary = sb.toString()) }
                    is AiChunk.Failed -> failed = c
                    is AiChunk.Stalled -> {}
                    AiChunk.Done -> {}
                }
            }
            val f = failed
            _people.value = _people.value.copy(summaryLoading = false, summaryError = f?.message)
            if (f == null && sb.isNotBlank()) cache.put(key, "character_summary", sb.toString())
        }
    }

    // ── 翻译 / 查词 ──
    fun setTarget(code: String) { settings.targetLang = code; translate(false) }
    fun setEngine(e: TrEngine) {
        settings.engine = e.key
        _trEngine.value = e
        translate(false)
    }
    /** 通用翻译现在先用哪家（面板里说明用） */
    val onlineLabel: String get() = online.preferred.label
    /** 混元翻译选用的版本（面板里说明用），例如「更准确版（约 1.8 GB）」 */
    val hunyuanLabel: String get() = offline.model.let { "${it.label}（${it.sizeText}）" }
    val chosenTarget: String get() = settings.targetLang

    /**
     * 翻译 / 查词：用页面上选的那个 AI 引擎（第八批：选中谁就用谁，不自动换成别的）。
     * 那一类还没配好时不发请求，面板里显示它的配置引导；出错就显示原因，用户可以当场换一个引擎。
     */
    fun translate(force: Boolean) {
        val p = _payload.value ?: return
        trJob?.cancel()
        val text = p.text.trim()
        val lookup = Prompts.isLookup(text)
        val chosen = settings.targetLang
        val target = Prompts.autoTarget(text, chosen)
        val cfg = config.value
        val e = _trEngine.value
        val notReady: String? = when (e) {
            TrEngine.CLOUD -> if (cfg.cloudUsable) null else "在线 AI 还没连接"
            TrEngine.LOCAL -> if (cfg.localReady) null else "离线 AI（本机 ${cfg.localLabel}）还没下载或导入"
            TrEngine.HUNYUAN -> offline.availability().let { if (it.ready) null else it.reason ?: "混元翻译还不能用" }
            TrEngine.GENERAL -> null
        }
        android.util.Log.i("BookNext", "阅读助手：${text.length} 字 → ${if (lookup) "查词" else "翻译"}，译成 $target，引擎=${e.key}" +
            (notReady?.let { "（还不能用：$it）" } ?: ""))
        if (notReady != null) {
            _tr.value = TranslateUi(lookup = lookup, chosen = chosen, target = target, engine = e.key, setup = e, setupReason = notReady)
            return
        }
        _tr.value = TranslateUi(lookup = lookup, chosen = chosen, target = target, engine = e.key, loading = true)
        trJob = viewModelScope.launch {
            val fail = when (e) {
                TrEngine.CLOUD -> aiTranslate(p, text, target, lookup, AiSource.CLOUD, force)
                TrEngine.LOCAL -> aiTranslate(p, text, target, lookup, AiSource.LOCAL, force)
                TrEngine.HUNYUAN -> offlineTranslate(text, target, force)
                TrEngine.GENERAL -> onlineTranslate(text, target, force)
            }
            if (fail != null) {
                _tr.value = _tr.value.copy(loading = false, error = fail)
                return@launch
            }
            if (e.translateOnly && lookup) {
                val extra = "${e.label}只给译文；读音、例句要用在线 AI 或离线 AI"
                _tr.value = _tr.value.copy(note = listOfNotNull(_tr.value.note, extra).joinToString("\n"))
            }
        }
    }

    /** AI 翻译 / 查词；成功返回 null，失败返回原因 */
    private suspend fun aiTranslate(p: SelectionPayload, text: String, target: String, lookup: Boolean, src: AiSource, force: Boolean): String? {
        val kind = if (lookup) "lookup" else "translate"
        // 在线 AI 可以单独选翻译模型；离线 AI 用设置里选好的本机模型
        val gen = aiEngine.translator(src, feature = kind, bookKey = bookId)
        val key = AiCacheKeys.of(kind, text, target, gen.cacheTag, if (lookup) PromptVersions.LOOKUP else PromptVersions.TRANSLATE)
        if (!force) cache.get(key)?.let { _tr.value = _tr.value.copy(text = it, loading = false, fromCache = true); return null }
        val msgs = if (lookup) Prompts.lookupMessages(text, p.paragraph.ifBlank { text }, target) else Prompts.translateMessages(text, target)
        val sb = StringBuilder()
        var failed: AiChunk.Failed? = null
        gen.stream(msgs).collect { c ->
            when (c) {
                is AiChunk.Text -> { sb.append(c.text); _tr.value = _tr.value.copy(text = sb.toString()) }
                is AiChunk.Failed -> failed = c
                is AiChunk.Stalled -> {}
                AiChunk.Done -> {}
            }
        }
        val f = failed
        return when {
            f == null -> { _tr.value = _tr.value.copy(loading = false); cache.put(key, kind, sb.toString()); null }
            // 已经出来一部分：保留，并说明中途断了
            f.partial -> { _tr.value = _tr.value.copy(loading = false, note = f.message); null }
            else -> "${src.label}出错（${f.message}）"
        }
    }

    /** 混元翻译（离线）；成功返回 null，失败返回原因 */
    private suspend fun offlineTranslate(text: String, target: String, force: Boolean): String? {
        val key = AiCacheKeys.of("translate", text, target, "offline/" + offline.model.id, PromptVersions.TRANSLATE)
        if (!force) cache.get(key)?.let { _tr.value = _tr.value.copy(text = it, loading = false, fromCache = true); return null }
        return offline.translate(text, target, feature = "translate", bookKey = bookId) { partial ->
            _tr.value = _tr.value.copy(text = partial, loading = true)
        }.fold(
            onSuccess = { out ->
                if (out.isBlank()) "混元翻译没有给出结果"
                else { _tr.value = _tr.value.copy(text = out, loading = false); cache.put(key, "translate", out); null }
            },
            onFailure = { it.message ?: "混元翻译失败" },
        )
    }

    /**
     * 通用翻译（微软 / 谷歌：先用设置里选的那家，连不上时换另一家，并在译文下面说明）；成功返回 null，失败返回原因。
     */
    private suspend fun onlineTranslate(text: String, target: String, force: Boolean): String? {
        val pref = online.preferred
        val key = AiCacheKeys.of("translate", text, target, "online/" + pref.key, PromptVersions.TRANSLATE)
        if (!force) cache.get(key)?.let {
            _tr.value = _tr.value.copy(text = it, loading = false, fromCache = true, service = pref.label)
            return null
        }
        val r = online.translate(text, target)
        if (!r.success) return r.error
        _tr.value = _tr.value.copy(text = r.text, loading = false, service = r.service.label, note = r.note)
        cache.put(AiCacheKeys.of("translate", text, target, "online/" + r.service.key, PromptVersions.TRANSLATE), "translate", r.text)
        android.util.Log.i("BookNext", "阅读助手：通用翻译用了${r.service.label}" + (r.note?.let { "（$it）" } ?: ""))
        return null
    }

    // ── 解读（完整版：一句话结论 + 按内容类型分角度展开 + 现场生成的追问建议）──
    private fun bookCtx(p: SelectionPayload) = Prompts.BookCtx(bookTitle, bookAuthor, p.chapter, p.before, p.paragraph)

    private fun explainKey(p: SelectionPayload, cfg: AiConfig, kind: ContentKind, depth: ExplainDepth, tag: String) =
        AiCacheKeys.of("explain2", p.text + "\u0002" + p.chapter, kind.name + "|" + depth.key + "|" + cfg.customPrompt.hashCode(), tag, PromptVersions.EXPLAIN)

    /** 解读页换 AI 引擎：记住选择；这一段马上用新的引擎重新解读（换回来时上次的结果从本机缓存里直接出来） */
    fun setExplainSource(s: AiSource) {
        if (s == _exSource.value) return
        settings.explainSource = s.key
        _exSource.value = s
        exJob?.cancel()
        _turns.value = emptyList(); history = emptyList(); turnInputs.clear()
        exStarted = false
        if (_tab.value == "explain") startTab("explain")
    }

    /** 解读页显示时还没开始解读（例如刚下载好模型）：能用就开始 */
    fun ensureExplain() {
        if (_turns.value.isEmpty() && config.value.usable(_exSource.value)) { exStarted = true; explainFirst(false) }
    }

    fun setDepth(d: ExplainDepth) {
        if (d == _depth.value) return
        _depth.value = d
        settings.explainDepth = d.key
        if (exStarted) explainFirst(false)
    }

    fun explainFirst(regenerate: Boolean) {
        val p = _payload.value ?: return
        val cfg = config.value
        exJob?.cancel()
        val kind = ReadPrompts.detectKind(p.text, p.before.takeLast(800) + p.paragraph, bookTitle)
        _kind.value = kind
        val depth = _depth.value
        val msgs = ReadPrompts.explainMessages(p.text, bookCtx(p), kind, depth, cfg.customPrompt)
        _turns.value = listOf(ExplainTurn("解读"))
        turnInputs.clear(); turnInputs.add(msgs)
        val gen = aiEngine.chat(_exSource.value, feature = "explain", bookKey = bookId)
        exJob = viewModelScope.launch {
            val key = explainKey(p, cfg, kind, depth, gen.cacheTag)
            if (!regenerate) cache.get(key)?.let {
                history = msgs + ChatMessage("assistant", it)
                _turns.value = listOf(ExplainTurn("解读", it, loading = false, fromCache = true))
                return@launch
            }
            val ans = runTurn(msgs, 0)
            if (ans != null) cache.put(key, "explain", ans)
        }
    }

    /** 点一条指令（换个角度问） */
    fun askInstruction(ins: AiInstruction) = ask(ins.name, ReadPrompts.instructionMessages(history, ins.prompt))

    /** 自由追问或点追问建议 */
    fun askFollowUp(question: String) {
        if (question.isBlank()) return
        ask(question.trim().take(20), ReadPrompts.followUpMessages(history, question))
    }

    /** 在下面接着回答 */
    private fun ask(label: String, msgs: List<ChatMessage>) {
        if (_payload.value == null || history.isEmpty()) return
        exJob?.cancel()
        val idx = _turns.value.size
        _turns.value = _turns.value + ExplainTurn(label)
        while (turnInputs.size > idx) turnInputs.removeAt(turnInputs.size - 1)
        turnInputs.add(msgs)
        exJob = viewModelScope.launch { runTurn(msgs, idx) }
    }

    /** 重新生成最后一次回答 */
    fun regenerateLast() {
        val list = _turns.value
        if (list.size <= 1) { explainFirst(true); return }
        val idx = list.size - 1
        val msgs = turnInputs.getOrNull(idx) ?: return
        exJob?.cancel()
        _turns.value = list.mapIndexed { i, t -> if (i == idx) ExplainTurn(t.question) else t }
        exJob = viewModelScope.launch { runTurn(msgs, idx) }
    }

    private suspend fun runTurn(msgs: List<ChatMessage>, idx: Int): String? {
        val gen = aiEngine.chat(_exSource.value, feature = "explain", bookKey = bookId)
        android.util.Log.i("BookNext", "AI 解读请求：第 ${idx + 1} 问，${msgs.size} 条消息，${gen.label}")
        val sb = StringBuilder()
        var failed: AiChunk.Failed? = null
        fun upd(t: ExplainTurn.() -> ExplainTurn) { _turns.value = _turns.value.mapIndexed { i, x -> if (i == idx) x.t() else x } }
        gen.stream(msgs).collect { c ->
            when (c) {
                is AiChunk.Text -> { sb.append(c.text); upd { copy(answer = sb.toString()) } }
                is AiChunk.Failed -> failed = c
                is AiChunk.Stalled -> {}
                AiChunk.Done -> {}
            }
        }
        val f = failed
        upd { copy(loading = false, error = f?.message) }
        if (f != null && !f.partial) return null
        history = msgs + ChatMessage("assistant", sb.toString())
        return if (f == null) sb.toString() else null
    }

    // ── 存为想法 ──
    fun saveAsNote(text: String, source: String) {
        val p = _payload.value ?: return
        if (text.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val ex = p.existing
            if (ex != null) {
                val note = if (ex.note.isBlank()) text.trim() else ex.note + "\n\n" + text.trim()
                annotations.upsert(ex.copy(note = note, source = if (ex.note.isBlank()) source else ex.source.ifBlank { source }))
            } else {
                val mp = SelectionMenuPrefs(ctx)
                annotations.upsert(AnnotationEntity(
                    id = UUID.randomUUID().toString(), bookId = bookId, locatorJson = p.locatorJson,
                    type = mp.lastKind.key, color = mp.lastColor.color, note = text.trim(), selectedText = p.text, source = source,
                ))
            }
            _toast.value = "已存为想法，可以在笔记里看到"
        }
    }

    // ── 面板里三步配置 ──
    fun setupProvider(p: AiProvider) {
        val remembered = settings.configFor(p)
        _setup.value = _setup.value.copy(provider = p, base = remembered.baseUrl, model = remembered.model,
            key = settings.key(p.id), message = null, ok = false)
    }
    fun setupKey(k: String) { _setup.value = _setup.value.copy(key = k, message = null) }
    fun setupBase(v: String) { _setup.value = _setup.value.copy(base = v.trim(), message = null) }
    fun setupModel(v: String) { _setup.value = _setup.value.copy(model = v.trim(), message = null) }

    fun connect() {
        val s = _setup.value
        if (s.provider.needsKey && s.key.isBlank()) { _setup.value = s.copy(message = "请先粘贴 API Key"); return }
        settings.selectProvider(s.provider)
        settings.save(s.base.ifBlank { s.provider.baseUrl }, s.model.ifBlank { s.provider.defaultModel }, settings.config.value.translateModel)
        if (s.key.isNotBlank()) settings.saveKey(s.key)
        val cfg = settings.config.value
        _setup.value = s.copy(testing = true, message = null)
        android.util.Log.i("BookNext", "三步配置提交：服务=${cfg.provider.id} 地址=${cfg.baseUrl} 模型=${cfg.model} 有Key=${cfg.hasKey}")
        viewModelScope.launch {
            val r = client.test(
                AiClient.Target(
                    cfg.baseUrl,
                    settings.key(),
                    cfg.model,
                    cfg.effectiveThinkingBody,
                ),
            )
            android.util.Log.i("BookNext", "三步配置结果：${r.ok} ${r.message}")
            settings.setConnected(r.ok)
            _setup.value = _setup.value.copy(testing = false, ok = r.ok, message = r.message)
            if (r.ok) {
                // 连好以后：解读页选的是在线 AI 就开始解读；翻译页选的是在线 AI 就重新翻译
                if (_exSource.value == AiSource.CLOUD) { exStarted = true; explainFirst(false) }
                if (trStarted && _trEngine.value == TrEngine.CLOUD) translate(false)
            }
        }
    }
}

/** 简单格式：**加粗**、# 标题、- 列表 → AnnotatedString */
fun mdLite(text: String): AnnotatedString = buildAnnotatedString {
    val lines = text.split('\n')
    lines.forEachIndexed { li, raw ->
        var line = raw
        var bold = false
        when {
            line.trimStart().startsWith("#") -> { line = line.trimStart().trimStart('#').trim(); bold = true }
            line.trimStart().startsWith("- ") || line.trimStart().startsWith("* ") -> line = "• " + line.trimStart().substring(2)
        }
        var i = 0
        while (i < line.length) {
            val st = line.indexOf("**", i)
            if (st < 0) { appendStyled(line.substring(i), bold); break }
            appendStyled(line.substring(i, st), bold)
            val en = line.indexOf("**", st + 2)
            if (en < 0) { appendStyled(line.substring(st + 2), bold); break }
            pushStyle(SpanStyle(fontWeight = FontWeight.Bold)); append(line.substring(st + 2, en)); pop()
            i = en + 2
        }
        if (li < lines.size - 1) append('\n')
    }
}

private fun AnnotatedString.Builder.appendStyled(s: String, bold: Boolean) {
    if (s.isEmpty()) return
    if (bold) { pushStyle(SpanStyle(fontWeight = FontWeight.Bold)); append(s); pop() } else append(s)
}

/** 能处理选中文字的其他 App（ACTION_PROCESS_TEXT），例如词典、翻译、AI 助手 */
data class TextApp(val label: String, val component: ComponentName)

fun queryTextApps(ctx: Context, pinned: List<String>): List<TextApp> {
    val pm = ctx.packageManager
    val intent = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
    val list = runCatching {
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(intent, 0)
    }.getOrDefault(emptyList())
    val apps = list.filter { it.activityInfo != null && it.activityInfo.packageName != ctx.packageName }.map {
        TextApp(it.loadLabel(pm).toString(), ComponentName(it.activityInfo.packageName, it.activityInfo.name))
    }.distinctBy { it.component.flattenToString() }
    return apps.sortedWith(compareBy({ val i = pinned.indexOf(it.component.flattenToString()); if (i < 0) Int.MAX_VALUE else i }, { it.label }))
}

fun launchTextApp(ctx: Context, app: TextApp, text: String) {
    val i = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
        .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
        .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
        .setComponent(app.component)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try { ctx.startActivity(i) } catch (e: Exception) { Toast.makeText(ctx, "打不开「${app.label}」", Toast.LENGTH_SHORT).show() }
}

private fun copy(ctx: Context, text: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    cm.setPrimaryClip(android.content.ClipData.newPlainText("BookNext", text))
    Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
}

/** 阅读助手面板：底部半屏，可以拖高；顶部两个页签「翻译 | 解读」 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AssistantSheet(
    vm: AssistantViewModel,
    onDismiss: () -> Unit,
    onOpenAiSettings: () -> Unit,
    /** 「做金句卡片」：选中的文字 + 一句话结论（作为卡片上的想法） */
    onQuote: (SelectionPayload, String) -> Unit = { _, _ -> },
) {
    val payload by vm.payload.collectAsState()
    val p = payload ?: return
    val tab by vm.tab.collectAsState()
    val cfg by vm.config.collectAsState()
    val toast by vm.toast.collectAsState()
    val ctx = LocalContext.current
    LaunchedEffect(toast) { toast?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show(); vm.consumeToast() } }
    // 卡片一打开就是固定高度（内容占满卡片，在里面滚动）：先停在半屏，随时都能拖到全屏，
    // 不再跟着 AI 生成的字一点点变高（以前结果没出完时往上拖没地方去，松手就弹回去）。
    // 要做三步配置（输入框多）时直接全屏，和以前一样：解读页或翻译页选的是在线 AI、但还没连接
    val trEngine by vm.trEngine.collectAsState()
    val exSource by vm.exSource.collectAsState()
    val needSetup = !cfg.cloudUsable && (if (tab == "explain") exSource == AiSource.CLOUD else trEngine == TrEngine.CLOUD)
    // 一打开就要做三步配置：这张卡片只有全屏一档（第 2 轮 T2 定的）。
    // 以前只在 LaunchedEffect 里 expand()，会被 ModalBottomSheet 自己打开时的「停在半屏」动画打断（异常被吞掉），
    // 结果停在半屏，键盘一弹就把 Key、地址、模型和「连接」挡住（11-27 本机测试 92 项）。
    val startFull = remember { needSetup }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = startFull)
    // 打开以后才切到要配置的解读页：等卡片出现再展开，被打断就重试
    ExpandWhen(sheet, needSetup)
    val turns by vm.turns.collectAsState()
    val generating = tab == "explain" && turns.lastOrNull()?.loading == true
    val scroll = rememberScrollState()
    FollowBottom(scroll, generating)
    // 换页签时回到顶部（两个页签共用一个滚动位置）
    LaunchedEffect(tab) { runCatching { scroll.scrollTo(0) } }
    ModalBottomSheet(onDismissRequest = { vm.close(); onDismiss() }, sheetState = sheet) {
        // 键盘弹起（三步配置、继续问、问这本书的输入框）时展开到全屏，输入框和按钮不被键盘挡住。
        // 在卡片自己的内容里读键盘状态：卡片是单独的窗口，外面读不到它的键盘
        val imeShown = WindowInsets.isImeVisible
        ExpandWhen(sheet, imeShown)
        Column(Modifier.fillMaxWidth().fillMaxHeight().imePadding().padding(horizontal = 16.dp).padding(bottom = 12.dp).semantics { contentDescription = "阅读助手" }) {
            TabRow(selectedTabIndex = when (tab) { "explain" -> 1; "people" -> 2; else -> 0 }, containerColor = Color.Transparent) {
                Tab(selected = tab != "explain" && tab != "people", onClick = { vm.selectTab("translate") }, text = { Text(if (Prompts.isLookup(p.text)) "查词" else "翻译") })
                Tab(selected = tab == "explain", onClick = { vm.selectTab("explain") }, text = { Text("解读") })
                Tab(selected = tab == "people", onClick = { vm.selectTab("people") }, text = { Text("人物") })
            }
            Spacer(Modifier.height(10.dp))
            // 解读页：先选好用谁（在线 AI / 离线 AI），再生成；放在最上面（第八批草图 ②）
            if (tab == "explain") {
                val bookPolicy by vm.bookPolicy.collectAsState()
                AiSourceRow(exSource, cfg, "解读用的 AI 引擎") { vm.setExplainSource(it) }
                BookAiPolicyRow(bookPolicy) { vm.setBookPolicy(it) }
                Spacer(Modifier.height(8.dp))
            }
            QuoteBlock(p.text)
            Spacer(Modifier.height(10.dp))
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
                when (tab) { "explain" -> ExplainPage(vm, p, cfg, onOpenAiSettings, onQuote); "people" -> PeoplePage(vm); else -> TranslatePage(vm, p, cfg, onOpenAiSettings) }
            }
        }
    }
}

/**
 * [condition] 为真时把卡片展开到全屏。卡片刚打开时 ModalBottomSheet 自己也在做「停在半屏」的动画，
 * 两个动画抢同一把锁，后来的会把先来的取消掉；所以等卡片出现以后再展开，被打断就再试（最多 6 次）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExpandWhen(sheet: SheetState, condition: Boolean) {
    LaunchedEffect(condition) {
        if (!condition) return@LaunchedEffect
        repeat(6) {
            androidx.compose.runtime.snapshotFlow { sheet.currentValue }.first { it != SheetValue.Hidden }
            try {
                sheet.expand()
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (!isActive) throw e
            }
            if (sheet.currentValue == SheetValue.Expanded && sheet.targetValue == SheetValue.Expanded) return@LaunchedEffect
            kotlinx.coroutines.delay(150)
        }
    }
}

/**
 * 生成时自动滚到最新的字：用户自己往上翻了就不跟（停在用户看的地方），翻回底部附近再恢复。
 * 只在 [generating] 为真时跟随，生成完就停（不把用户正在看的内容滚走）。
 */
@Composable
fun FollowBottom(scroll: androidx.compose.foundation.ScrollState, generating: Boolean) {
    val slack = with(androidx.compose.ui.platform.LocalDensity.current) { 48.dp.roundToPx() }
    var follow by remember { mutableStateOf(true) }
    // 手指拖动停下时看停在哪：在底部附近就继续跟，否则不跟
    LaunchedEffect(scroll) {
        androidx.compose.runtime.snapshotFlow { scroll.isScrollInProgress }.collect { moving ->
            if (!moving) follow = scroll.value >= scroll.maxValue - slack
        }
    }
    LaunchedEffect(generating) {
        if (!generating) return@LaunchedEffect
        follow = true
        androidx.compose.runtime.snapshotFlow { scroll.maxValue }.collect { max ->
            if (follow && scroll.value < max && !scroll.isScrollInProgress) runCatching { scroll.scrollTo(max) }
        }
    }
}

@Composable
private fun QuoteBlock(text: String) {
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clickable { expanded = !expanded }) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) 12 else 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SmallAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 8.dp)) {
        Icon(icon, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun TranslatePage(vm: AssistantViewModel, p: SelectionPayload, cfg: AiConfig, onOpenAiSettings: () -> Unit) {
    val st by vm.tr.collectAsState()
    val eng by vm.trEngine.collectAsState()
    val ctx = LocalContext.current
    // 译成
    var langOpen by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (st.lookup) "解释用语" else "译成", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Box {
            AssistChip(onClick = { langOpen = true }, label = {
                Text(if (st.chosen == "auto") "自动（${Prompts.langName(st.target)}）" else Prompts.langName(st.chosen))
            }, trailingIcon = { Icon(Icons.Default.ArrowDropDown, null) })
            DropdownMenu(expanded = langOpen, onDismissRequest = { langOpen = false }) {
                DropdownMenuItem(text = { Text("自动（中文译英文，其他语言译中文）") }, onClick = { langOpen = false; vm.setTarget("auto") })
                Prompts.LANGS.forEach { (code, name) -> DropdownMenuItem(text = { Text(name) }, onClick = { langOpen = false; vm.setTarget(code) }) }
            }
        }
        Spacer(Modifier.weight(1f))
        if (st.loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
    }
    Spacer(Modifier.height(8.dp))
    // 选中的引擎还没配好：显示它的配置引导（在线 AI 就在面板里三步连好；其他去设置里下载）
    when (st.setup) {
        TrEngine.CLOUD -> QuickSetup(vm, onOpenAiSettings)
        TrEngine.LOCAL -> EngineNotReadyCard("离线 AI 还没准备好",
            "设置里选的本机模型「${cfg.localLabel}」还没下载或导入。下载好以后，查词、翻译、解读都能不联网用它；也可以先换一个上面已经能用的引擎。",
            "去下载本机模型", onOpenAiSettings)
        TrEngine.HUNYUAN -> EngineNotReadyCard("混元翻译还没准备好",
            (st.setupReason ?: "还没有下载混元翻译模型") + "。下载好以后没网也能翻译；也可以先换一个能用的引擎。",
            "去下载混元翻译模型", onOpenAiSettings)
        else -> Unit
    }
    if (st.setup == null) Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            when {
                st.error != null && st.text.isEmpty() -> Text(st.error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                st.text.isEmpty() && st.loading -> Text(if (st.lookup) "正在查词…" else "正在翻译…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> Text(mdLite(st.text), style = MaterialTheme.typography.bodyLarge)
            }
            if (st.note != null) {
                Spacer(Modifier.height(6.dp))
                Text(st.note!!, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (st.fromCache) Text("（上次的结果，已存在本机）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (st.setup == null) Row(Modifier.horizontalScroll(rememberScrollState())) {
        SmallAction(Icons.Default.ContentCopy, "复制") { if (st.text.isNotBlank()) copy(ctx, st.text) }
        SmallAction(Icons.Default.Refresh, if (st.lookup) "重新查" else "重新翻译") { vm.translate(true) }
        SmallAction(Icons.Default.EditNote, "存为想法") { vm.saveAsNote(st.text, "translate") }
    }
    // 用其他应用
    val settingsPinned = remember { mutableStateOf<List<String>>(emptyList()) }
    val apps = remember(settingsPinned.value) { queryTextApps(ctx, settingsPinned.value.ifEmpty { pinnedFromPrefs(ctx) }) }
    var showAll by remember { mutableStateOf(false) }
    Spacer(Modifier.height(8.dp))
    Text("用其他应用", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (apps.isEmpty()) {
        Text("手机上没有能处理文字的应用（词典、翻译类 App 装好后会出现在这里）", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
    } else {
        val shown = if (showAll) apps else apps.take(4)
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
            shown.forEach { a ->
                val pinned = pinnedFromPrefs(ctx).contains(a.component.flattenToString())
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.padding(end = 8.dp).clip(RoundedCornerShape(16.dp)).combinedClickable(
                        onClick = { launchTextApp(ctx, a, p.text) },
                        onLongClick = {
                            val cur = pinnedFromPrefs(ctx).toMutableList()
                            val k = a.component.flattenToString()
                            if (k in cur) cur.remove(k) else cur.add(0, k)
                            savePinned(ctx, cur); settingsPinned.value = cur
                            Toast.makeText(ctx, if (k in cur) "已固定到前面" else "已取消固定", Toast.LENGTH_SHORT).show()
                        },
                    )) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (pinned) { Icon(Icons.Default.PushPin, null, Modifier.size(14.dp)); Spacer(Modifier.width(4.dp)) }
                        Text(a.label, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if (!showAll && apps.size > 4) AssistChip(onClick = { showAll = true }, label = { Text("更多 ${apps.size - 4}") })
        }
        Text("长按可以固定到前面", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    // AI 引擎（第八批：原来叫「翻译引擎」）：四个按钮，选中谁就用谁；每个用的是设置里给这一类选好的那一个
    Spacer(Modifier.height(8.dp))
    Text("AI 引擎", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    // 四个一行放不下时可以左右滑
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        TrEngine.entries.forEach { e ->
            FilterChip(selected = eng == e, onClick = { vm.setEngine(e) }, label = { Text(e.chipLabel) })
            Spacer(Modifier.width(8.dp))
        }
    }
    val line = when (eng) {
        TrEngine.CLOUD -> if (cfg.cloudUsable) "在线 AI：${cfg.provider.name} · ${cfg.effectiveTranslateModel}" else "在线 AI：还没连接"
        TrEngine.HUNYUAN -> "混元翻译：${vm.hunyuanLabel}，不联网"
        TrEngine.LOCAL -> "离线 AI：本机 ${cfg.localLabel}，不联网"
        TrEngine.GENERAL -> "通用翻译：${st.service.ifBlank { vm.onlineLabel }}"
    }
    Text(line, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("用哪一家、哪个模型，在「我的 → 设置 → AI 助手」里选", style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * 解读页、AI 读书页上的「AI 引擎」一排：在线 AI / 离线 AI（第八批）。下面一行小字写明这一类用的是谁。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiSourceRow(selected: AiSource, cfg: AiConfig, desc: String, onSelect: (AiSource) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("AI 引擎", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { contentDescription = desc })
            Spacer(Modifier.width(10.dp))
            AiSource.entries.forEach { s ->
                FilterChip(selected = selected == s, onClick = { onSelect(s) }, label = { Text(s.label) })
                Spacer(Modifier.width(8.dp))
            }
        }
        val line = when (selected) {
            AiSource.CLOUD -> if (cfg.cloudUsable) "在线 AI：${cfg.provider.name} · ${cfg.model}" else "在线 AI：还没连接"
            AiSource.LOCAL -> "离线 AI：本机 ${cfg.localLabel}，不联网" + if (cfg.localReady) "" else "（还没下载）"
        }
        Text(line, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * A3：这本书的 AI 策略（跟随全局 / 仅本机 / 关闭 AI）。只在 AI 读书、解读两处显示——范围见 [BookAiPolicy] 的注释。
 * 和 [AiSourceRow] 放在一起但各自独立：换这本书的策略不会改全局的「AI 引擎」选择，反过来也一样。
 */
@Composable
fun BookAiPolicyRow(policy: BookAiPolicy, onSelect: (BookAiPolicy) -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("这本书的 AI：", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            TextButton(onClick = { menuOpen = true }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                modifier = Modifier.semantics { contentDescription = "这本书的 AI 策略：${policy.label}" }) {
                Text(policy.label, style = MaterialTheme.typography.labelSmall)
                Icon(Icons.Default.ArrowDropDown, null, Modifier.size(16.dp))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                BookAiPolicy.entries.forEach { opt ->
                    DropdownMenuItem(text = { Text(opt.label) }, onClick = { menuOpen = false; onSelect(opt) })
                }
            }
        }
    }
}

/** 选中的引擎还没配好（离线 AI / 混元翻译的模型没下载）时的引导卡片 */
@Composable
fun EngineNotReadyCard(title: String, body: String, button: String? = null, onClick: (() -> Unit)? = null) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics { contentDescription = title }) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall)
            if (button != null && onClick != null) TextButton(onClick = onClick) { Text(button) }
        }
    }
}

private fun pinnedFromPrefs(ctx: Context): List<String> =
    (ctx.getSharedPreferences(AiSettings.PREFS, Context.MODE_PRIVATE).getString("pinned", "") ?: "").split('|').filter { it.isNotBlank() }

private fun savePinned(ctx: Context, list: List<String>) =
    ctx.getSharedPreferences(AiSettings.PREFS, Context.MODE_PRIVATE).edit().putString("pinned", list.distinct().joinToString("|")).apply()

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ExplainPage(
    vm: AssistantViewModel,
    p: SelectionPayload,
    cfg: AiConfig,
    onOpenAiSettings: () -> Unit,
    onQuote: (SelectionPayload, String) -> Unit,
) {
    val turns by vm.turns.collectAsState()
    val depth by vm.depth.collectAsState()
    val kind by vm.kind.collectAsState()
    val instructions by vm.instructions.collectAsState()
    val src by vm.exSource.collectAsState()
    val bookPolicy by vm.bookPolicy.collectAsState()
    val ctx = LocalContext.current
    // 选中的那一类还没配好：在线 AI 显示三步配置，离线 AI 显示去下载（不自动换成另一类）
    if (bookPolicy.blocks(src)) {
        // A3：这本书的策略挡住了，和"没配置好"分开提示；没有可点的按钮——改策略的入口就在上面那一行
        val title = if (bookPolicy == BookAiPolicy.OFF) "这本书已关闭 AI" else "这本书已设置为「仅本机」"
        val body = if (bookPolicy == BookAiPolicy.OFF) "解读不可用；可以在上面把本书 AI 策略改回「跟随全局」或「仅本机」。"
            else "不能用在线 AI；可以在上面换成离线 AI，或把本书 AI 策略改回「跟随全局」。"
        EngineNotReadyCard(title, body)
        return
    }
    if (!cfg.usable(src)) {
        if (src == AiSource.CLOUD) QuickSetup(vm, onOpenAiSettings)
        else EngineNotReadyCard("离线 AI 还没准备好",
            "设置里选的本机模型「${cfg.localLabel}」还没下载或导入。下载好以后解读不联网也能用；也可以在上面换成在线 AI。",
            "去下载本机模型", onOpenAiSettings)
        return
    }
    if (turns.isEmpty()) {
        LaunchedEffect(src, cfg.usable(src)) { vm.ensureExplain() }
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("正在解读…")
        }
        return
    }
    // 顶部：按什么角度解读 + 简要 / 详细
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("按「${kind.label}」解读", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f))
        SingleChoiceSegmentedButtonRow {
            ExplainDepth.entries.forEachIndexed { i, d ->
                SegmentedButton(selected = depth == d, onClick = { vm.setDepth(d) },
                    shape = SegmentedButtonDefaults.itemShape(i, ExplainDepth.entries.size)) { Text(d.label) }
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    turns.forEachIndexed { i, t ->
        if (i > 0) {
            Text(t.question, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
        }
        when {
            t.answer.isEmpty() && t.loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("正在解读…")
            }
            t.loading -> Text(mdLite(ReadPrompts.visiblePart(t.answer)), style = MaterialTheme.typography.bodyLarge)
            else -> {
                val parsed = remember(t.answer) { ReadPrompts.parseAnswer(t.answer) }
                if (parsed.oneLine.isNotBlank()) {
                    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text("一句话", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            Text(mdLite(parsed.oneLine), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                }
                if (parsed.body.isNotBlank()) Text(mdLite(parsed.body), style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (t.error != null) Text(t.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        if (t.fromCache) Text("（上次的结果，已存在本机；想要新的就点「重新生成」）", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val last = turns.last()
    if (!last.loading) {
        val parsed = remember(last.answer) { ReadPrompts.parseAnswer(last.answer) }
        val plain = listOf(parsed.oneLine, parsed.body).filter { it.isNotBlank() }.joinToString("\n\n").ifBlank { last.answer }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            SmallAction(Icons.Default.ContentCopy, "复制") { if (plain.isNotBlank()) copy(ctx, plain) }
            SmallAction(Icons.Default.Refresh, "重新生成") { vm.regenerateLast() }
            SmallAction(Icons.Default.EditNote, "存为想法") { vm.saveAsNote(plain, "ai") }
            SmallAction(Icons.Default.Style, "做金句卡片") { onQuote(p, parsed.oneLine) }
        }
        // 根据这次回答现场生成的追问建议
        if (parsed.followUps.isNotEmpty()) {
            Text("接着问", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            parsed.followUps.forEach { q ->
                SuggestionChip(onClick = { vm.askFollowUp(q) }, label = { Text(q) }, modifier = Modifier.fillMaxWidth())
            }
        }
        // 指令：内置 + 自建，可在「AI 助手」设置里增删、排序
        Text("换个角度", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            instructions.forEach { ins -> SuggestionChip(onClick = { vm.askInstruction(ins) }, label = { Text(ins.name) }) }
            AssistChip(onClick = onOpenAiSettings, label = { Text("管理指令") }, leadingIcon = { Icon(Icons.Default.Tune, null, Modifier.size(16.dp)) })
        }
    }
    var q by remember { mutableStateOf("") }
    OutlinedTextField(
        value = q, onValueChange = { q = it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        placeholder = { Text("继续问…") }, singleLine = true,
        trailingIcon = {
            IconButton(onClick = { val t = q; q = ""; vm.askFollowUp(t) }, enabled = q.isNotBlank() && !last.loading) {
                Icon(Icons.Default.Send, contentDescription = "发送")
            }
        },
    )
    Text("只发送选中文字、所在段落和这一章里它前面的内容，不发后文", style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
}

/** 没配置 AI 时，就在面板里三步配好：选服务 → 粘贴 Key → 连接 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickSetup(vm: AssistantViewModel, onOpenAiSettings: () -> Unit) {
    val s by vm.setup.collectAsState()
    val cfg by vm.config.collectAsState()
    val ctx = LocalContext.current
    var more by remember { mutableStateOf(false) }
    Text("连接在线 AI，三步就好", style = MaterialTheme.typography.titleMedium)
    Text("用你自己的 API Key；选中的文字只在你点按钮时才发给你选的服务，Key 只加密保存在这台手机上。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(10.dp))
    Text("1. 选一个服务", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val list = if (more) AiProviders.ALL else AiProviders.ALL.filter { it.common }
        list.forEach { pr -> FilterChip(selected = s.provider.id == pr.id, onClick = { vm.setupProvider(pr) }, label = { Text(pr.name) }) }
        if (!more) AssistChip(onClick = { more = true }, label = { Text("更多") })
    }
    if (s.provider.hint.isNotBlank()) Text(s.provider.hint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
    // 电脑上的模型（Ollama）和自定义服务：地址一定要自己填；自定义服务和豆包还要填模型 / 接入点
    if (s.provider.id == "ollama" || s.provider.id == "custom") {
        OutlinedTextField(value = s.base, onValueChange = { vm.setupBase(it) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text("接口地址") }, placeholder = { Text("http://192.168.1.2:11434/v1") })
    }
    if (s.provider.id == "custom" || s.provider.id == "doubao" || s.provider.id == "ollama") {
        OutlinedTextField(value = s.model, onValueChange = { vm.setupModel(it) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(s.provider.modelLabel) })
    }
    if (s.provider.needsKey) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("2. 粘贴 API Key", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = { openUrl(ctx, s.provider.keyUrl) }) { Text("去哪里获取 ↗") }
        }
        var visible by remember { mutableStateOf(false) }
        OutlinedTextField(
            value = s.key, onValueChange = { vm.setupKey(it) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("sk-…") },
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                Row {
                    IconButton(onClick = { visible = !visible }) { Icon(if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = "显示或隐藏 Key") }
                    IconButton(onClick = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.let { vm.setupKey(it.trim()) }
                    }) { Icon(Icons.Default.ContentPaste, contentDescription = "粘贴") }
                }
            },
        )
    } else {
        Text("2. 这个服务不需要 Key（地址可以在「我的 → 设置 → AI 助手」里改）", style = MaterialTheme.typography.labelLarge)
    }
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { vm.connect() }, enabled = !s.testing) { Text(if (s.testing) "正在连接…" else "3. 连接") }
        Spacer(Modifier.width(12.dp))
        TextButton(onClick = onOpenAiSettings) { Text("完整设置") }
    }
    s.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (s.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
}

fun openUrl(ctx: Context, url: String) {
    if (url.isBlank()) return
    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    catch (_: Exception) { Toast.makeText(ctx, "打不开浏览器", Toast.LENGTH_SHORT).show() }
}

/**
 * B9：长按面板的「人物」页签——内容直接来自知识库（[AssistantViewModel.people]），不经过 AI；
 * 命中就显示卡片，没命中（查过了但 card 为空）显示「未收录」，还没查完显示加载中。
 */
@Composable
private fun PeoplePage(vm: AssistantViewModel) {
    val st by vm.people.collectAsState()
    when {
        !st.checked -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("正在查…")
        }
        st.card == null -> Text("未收录：这段文字不是已知的人物名字，或者这本书的人物整理还没跑到这里", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        else -> CharacterCardBlock(st, onSummarize = { vm.summarizeCharacter() })
    }
}

/** 人物卡本体：姓名/别名、出场范围和章数、身份变化时间线（按章节顺序）、底部「让AI总结」按钮和结果 */
@Composable
fun CharacterCardBlock(st: PeopleUi, onSummarize: () -> Unit) {
    val card = st.card ?: return
    val c = card.character
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(c.name, style = MaterialTheme.typography.titleMedium)
            if (card.aliases.isNotEmpty()) {
                Spacer(Modifier.width(6.dp))
                Text("（别名：${card.aliases.joinToString("、")}，待确认）", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text("出场 ${c.appearances} 章 · 第 ${c.firstChapter + 1}～${c.lastChapter + 1} 章", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (c.possibleAliasOf != null) {
            Text("可能和「${c.possibleAliasOf}」是同一人，待确认", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        }
        if (c.notes.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("出场记录", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            c.notes.forEach { n -> Text("第${n.chapterIndex + 1}章：${n.note}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp)) }
        }
        Spacer(Modifier.height(10.dp))
        if (st.summary.isBlank() && !st.summaryLoading) {
            TextButton(onClick = onSummarize) { Icon(com.booknext.app.ui.common.BookNextIcons.AiAssistant, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("让 AI 总结他到目前为止的经历") }
        } else {
            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    when {
                        st.summaryLoading && st.summary.isBlank() -> Text("正在总结…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        st.summaryError != null && st.summary.isBlank() -> Text(st.summaryError!!, color = MaterialTheme.colorScheme.error)
                        else -> Text(mdLite(st.summary), style = MaterialTheme.typography.bodyMedium)
                    }
                    if (st.summaryFromCache) Text("（上次的结果，已存在本机）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
