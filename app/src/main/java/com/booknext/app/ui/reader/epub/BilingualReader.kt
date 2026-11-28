package com.booknext.app.ui.reader.epub

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.ai.AiCache
import com.booknext.app.ai.AiCacheKeys
import com.booknext.app.ai.AiChunk
import com.booknext.app.ai.AiEngine
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.AiSettings
import com.booknext.app.ai.MiniJson
import com.booknext.app.ai.Prompts
import com.booknext.app.data.local.db.BilingualTranslationDao
import com.booknext.app.data.local.db.BilingualTranslationEntity
import com.booknext.app.data.remote.OnlineTranslator
import com.booknext.app.offline.OfflineTranslator
import com.booknext.app.offline.TrEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 阅读正文的显示方式。翻译只写入 data-bn-tr 属性，不改变原文文字。 */
enum class BilingualMode(val key: String, val label: String) {
    ORIGINAL("original", "原文"),
    DUAL("dual", "对照"),
    ONLY_TRANSLATION("only", "仅译文");

    companion object {
        fun of(key: String?): BilingualMode = entries.firstOrNull { it.key == key } ?: ORIGINAL
    }
}

data class BilingualParagraph(val key: String, val text: String)

data class BilingualPage(val page: String, val paragraphs: List<BilingualParagraph>)

data class BilingualUi(
    val mode: BilingualMode = BilingualMode.ORIGINAL,
    val engine: TrEngine = TrEngine.GENERAL,
    val engineLabel: String = TrEngine.GENERAL.label,
    val status: String? = null,
    val done: Int = 0,
    val total: Int = 0,
    /** 每次译文变化加一，阅读页据此重新注入 */
    val revision: Long = 0,
)

/**
 * 候选一正式实现：段落加 data-bn-key / data-bn-tr 属性，CSS 伪元素在段后显示译文。
 * - 伪元素不进入 textContent、选区或 Readium 的 locator；
 * - 只采集当前可见段和后面约 30 段；
 * - 切换显示方式时按同一段原文的相对位置恢复滚动，尽量不跳页；
 * - 原文文字从不修改，因此划线、朗读、搜索仍只针对原文。
 */
object BilingualReader {
    const val BLOCK_SELECTOR = "p,h1,h2,h3,h4,h5,h6,li,blockquote,dd,dt,figcaption"
    const val MAX_AHEAD = 24

    private const val CSS =
        "[data-bn-tr]::after{content:attr(data-bn-tr);display:block;margin-top:.3em;font-size:.88em;" +
            "line-height:1.5;opacity:.72;text-indent:0;font-style:normal;font-weight:normal;" +
            "-webkit-user-select:none;user-select:none;}" +
            "html.bn-only [data-bn-tr]{font-size:0!important;}" +
            "html.bn-only [data-bn-tr]::after{font-size:var(--bn-fs)!important;opacity:1;}"

    /** 采集当前屏可见段 + 后面 [MAX_AHEAD] 段；返回 JSON 字符串（evaluateJavascript 会再包一层引号）。 */
    fun collectJs(): String = """
(function(){try{
var sel=${MiniJson.quote(BLOCK_SELECTOR)};
var d=document,all=d.querySelectorAll(sel),blocks=[],first=-1;
function leaf(el){return !el.querySelector(sel);}
function hash(s){var h=5381;for(var i=0;i<s.length;i++)h=((h<<5)+h+s.charCodeAt(i))|0;return (h>>>0).toString(36);}
var page=(location.pathname.split('/').pop()||'chapter.xhtml');
for(var i=0;i<all.length;i++){
 var el=all[i];if(!leaf(el)||el.closest('aside'))continue;
 var text=(el.textContent||'').replace(/[\s\u00A0]+/g,' ').trim();if(!text)continue;
 var cs=getComputedStyle(el);if(cs.display==='none'||cs.visibility==='hidden')continue;
 var key=page+'|'+i+'|'+hash(text);
 el.setAttribute('data-bn-key',key);
 var r=el.getBoundingClientRect();
 if(first<0&&r.bottom>0&&r.top<innerHeight&&r.right>0&&r.left<innerWidth)first=blocks.length;
 blocks.push({key:key,text:text});
}
if(first<0)first=0;
return JSON.stringify({page:page,paragraphs:blocks.slice(first,first+$MAX_AHEAD)});
}catch(e){return JSON.stringify({page:'',paragraphs:[],error:''+e});}})()
"""

    /** 把已翻译的段落应用到网页；[translations] 的 key 由 [collectJs] 生成。 */
    fun applyJs(mode: BilingualMode, translations: Map<String, String>): String {
        val data = translations.entries.joinToString(prefix = "{", postfix = "}") {
            MiniJson.quote(it.key) + ":" + MiniJson.quote(it.value)
        }
        return """
(function(mode,data){try{
var sel=${MiniJson.quote(BLOCK_SELECTOR)};
var d=document;
if(!document.getElementById('bn-c1-style')){var s=d.createElement('style');s.id='bn-c1-style';s.textContent=${MiniJson.quote(CSS)};(d.head||d.documentElement).appendChild(s);}
function leaf(el){return !el.querySelector(sel);}
function first(){var xs=d.querySelectorAll(sel);for(var i=0;i<xs.length;i++){var el=xs[i];if(!leaf(el)||el.closest('aside'))continue;var r=el.getBoundingClientRect();if(r.bottom>0&&r.top<innerHeight&&r.right>0&&r.left<innerWidth&&(el.textContent||'').trim())return el;}return null;}
var anchor=first();var old=anchor?anchor.getBoundingClientRect():null;var n=0;
var xs=d.querySelectorAll('[data-bn-key]');
for(var i=0;i<xs.length;i++){var el=xs[i],key=el.getAttribute('data-bn-key')||'',tr=data[key];if(mode!=='original'&&tr){var cs=getComputedStyle(el);el.style.setProperty('--bn-fs',cs.fontSize);el.setAttribute('data-bn-tr',tr);n++;}else{el.removeAttribute('data-bn-tr');el.style.removeProperty('--bn-fs');}}
if(mode==='only')d.documentElement.classList.add('bn-only');else d.documentElement.classList.remove('bn-only');
var moved=false;
if(anchor&&old&&anchor.isConnected){var now=anchor.getBoundingClientRect();var se=d.scrollingElement||d.documentElement;
 var dx=now.left-old.left,dy=now.top-old.top;
 if(Math.abs(dx)>.5){se.scrollLeft+=dx;moved=true;}
 if(Math.abs(dy)>.5){se.scrollTop+=dy;moved=true;}}
return JSON.stringify({page:(location.pathname.split('/').pop()||'chapter.xhtml'),shown:n,mid:mode,moved:moved});
}catch(e){return JSON.stringify({error:''+e});}})(${MiniJson.quote(mode.key)},$data)
"""
    }

    /** 解析 collectJs 的返回值（evaluateJavascript 返回的是 JSON 字符串字面量）。 */
    fun parseCollected(raw: String?): BilingualPage? {
        if (raw.isNullOrBlank() || raw == "null") return null
        val value = MiniJson.parseOrNull(raw)
        val text = value as? String ?: raw
        val obj = MiniJson.obj(MiniJson.parseOrNull(text)) ?: return null
        val page = MiniJson.str(obj["page"]).orEmpty()
        val arr = MiniJson.arr(obj["paragraphs"]).orEmpty()
        val items = arr.mapNotNull { v ->
            val o = MiniJson.obj(v) ?: return@mapNotNull null
            val key = MiniJson.str(o["key"]).orEmpty()
            val body = MiniJson.str(o["text"]).orEmpty()
            if (key.isBlank() || body.isBlank()) null else BilingualParagraph(key, body)
        }
        return if (page.isBlank()) null else BilingualPage(page, items)
    }
}

@HiltViewModel
class BilingualViewModel @Inject constructor(
    private val settings: AiSettings,
    private val aiEngine: AiEngine,
    private val offline: OfflineTranslator,
    private val online: OnlineTranslator,
    private val cache: AiCache,
    private val store: BilingualTranslationDao,
) : ViewModel() {
    private val _ui = MutableStateFlow(
        BilingualUi(
            engine = TrEngine.of(settings.bilingualEngine),
            engineLabel = engineLabel(TrEngine.of(settings.bilingualEngine)),
        ),
    )
    val ui: StateFlow<BilingualUi> = _ui.asStateFlow()

    private val _translations = MutableStateFlow<Map<String, String>>(emptyMap())
    val translations: StateFlow<Map<String, String>> = _translations.asStateFlow()

    private var bookId = ""
    private var worker: Job? = null
    private val queue = LinkedHashMap<String, BilingualParagraph>()
    private val queued = HashSet<String>()

    fun open(id: String) {
        if (id == bookId) return
        bookId = id
        worker?.cancel()
        queue.clear()
        queued.clear()
        _translations.value = emptyMap()
        _ui.update {
            it.copy(mode = BilingualMode.ORIGINAL, status = null, done = 0, total = 0, revision = it.revision + 1)
        }
    }

    fun setMode(mode: BilingualMode) {
        if (mode == _ui.value.mode) return
        if (mode == BilingualMode.ORIGINAL) {
            worker?.cancel()
            queue.clear()
            queued.clear()
        }
        _ui.update { it.copy(mode = mode, status = null, revision = it.revision + 1) }
    }

    fun setEngine(engine: TrEngine) {
        if (engine == _ui.value.engine) return
        settings.bilingualEngine = engine.key
        worker?.cancel()
        queue.clear()
        queued.clear()
        _translations.value = emptyMap()
        _ui.update {
            it.copy(
                engine = engine,
                engineLabel = engineLabel(engine),
                status = notReady(engine),
                done = 0,
                total = 0,
                revision = it.revision + 1,
            )
        }
    }

    fun request(page: BilingualPage) {
        if (_ui.value.mode == BilingualMode.ORIGINAL || page.paragraphs.isEmpty()) return
        val current = _translations.value
        for (p in page.paragraphs) {
            if (current.containsKey(p.key) || queued.contains(p.key)) continue
            queue[p.key] = p
            queued += p.key
        }
        if (queue.isEmpty()) return
        _ui.update { it.copy(total = it.done + queue.size, status = "正在翻译 ${it.done}/${it.done + queue.size} 段") }
        Log.i("BookNext", "双语翻译队列：网页=${page.page} 请求=${queue.size} 引擎=${engineLabel(_ui.value.engine)}")
        if (worker?.isActive != true) worker = viewModelScope.launch { runQueue() }
    }

    private suspend fun runQueue() {
        val engine = _ui.value.engine
        notReady(engine)?.let { reason ->
            _ui.update { it.copy(status = reason) }
            queue.clear()
            queued.clear()
            return
        }
        while (queue.isNotEmpty()) {
            val entry = queue.entries.first()
            queue.remove(entry.key)
            val p = entry.value
            val r = runCatching { translateOne(p, engine) }
            queued.remove(p.key)
            if (r.isSuccess) {
                val text = r.getOrNull().orEmpty().trim()
                if (text.isNotBlank()) {
                    _translations.update { it + (p.key to text) }
                    _ui.update {
                        val done = it.done + 1
                        it.copy(done = done, status = if (queue.isEmpty()) null else "正在翻译 $done/${it.total} 段", revision = it.revision + 1)
                    }
                }
            } else {
                val msg = r.exceptionOrNull()?.message ?: "翻译失败"
                Log.w("BookNext", "双语翻译失败：$msg")
                _ui.update { it.copy(status = msg) }
                Log.w("BookNext", "双语翻译队列停止：$msg")
                queue.clear()
                queued.clear()
                return
            }
            if (engine == TrEngine.GENERAL && queue.isNotEmpty()) delay(900)
        }
        _ui.update { it.copy(status = null) }
        Log.i("BookNext", "双语翻译完成：${_ui.value.done}/${_ui.value.total} 段，引擎=${_ui.value.engineLabel}")
    }

    private suspend fun translateOne(paragraph: BilingualParagraph, engine: TrEngine): String {
        val text = paragraph.text
        val target = Prompts.autoTarget(text, settings.bilingualTargetLang)
        val tag = modelTag(engine)
        val chapter = paragraph.key.substringBefore('|')
        val sourceHash = paragraph.key.split('|').getOrNull(2).orEmpty()
        if (bookId.isNotBlank()) {
            runCatching {
                store.get(
                    bookId, chapter, paragraph.key, target, engine.key, tag,
                    BILINGUAL_PROMPT_VERSION, BILINGUAL_GLOSSARY_VERSION,
                )
            }.getOrNull()?.translation?.takeIf { it.isNotBlank() }?.let { return it }
        }
        val key = AiCacheKeys.of("bilingual", text, target, engine.key + "/" + tag)
        cache.get(key)?.let { return it }
        val out = when (engine) {
            TrEngine.CLOUD, TrEngine.LOCAL -> {
                val source = if (engine == TrEngine.LOCAL) AiSource.LOCAL else AiSource.CLOUD
                val gen = aiEngine.translator(source)
                val sb = StringBuilder()
                var failure: String? = null
                gen.stream(Prompts.translateMessages(text, target)).collect { c ->
                    when (c) {
                        is AiChunk.Text -> sb.append(c.text)
                        is AiChunk.Failed -> failure = c.message
                        AiChunk.Done -> Unit
                    }
                }
                failure?.takeIf { sb.isEmpty() }?.let { throw IllegalStateException(it) }
                sb.toString().trim()
            }
            TrEngine.HUNYUAN -> offline.translate(text, target).getOrThrow()
            TrEngine.GENERAL -> online.translate(text, target).let {
                if (!it.success) throw IllegalStateException(it.error)
                it.text
            }
        }
        if (out.isBlank()) throw IllegalStateException("${engine.label}没有返回译文")
        cache.put(key, "bilingual", out)
        if (bookId.isNotBlank()) {
            runCatching {
                store.put(
                    BilingualTranslationEntity(
                        bookId = bookId,
                        chapter = chapter,
                        paragraphKey = paragraph.key,
                        sourceHash = sourceHash,
                        targetLang = target,
                        engine = engine.key,
                        model = tag,
                        promptVersion = BILINGUAL_PROMPT_VERSION,
                        glossaryVersion = BILINGUAL_GLOSSARY_VERSION,
                        translation = out,
                    ),
                )
            }.onFailure { Log.w("BookNext", "双语译文写缓存失败", it) }
        }
        return out
    }

    private fun modelTag(engine: TrEngine): String = when (engine) {
        TrEngine.CLOUD -> aiEngine.translator(AiSource.CLOUD).cacheTag
        TrEngine.LOCAL -> aiEngine.translator(AiSource.LOCAL).cacheTag
        TrEngine.HUNYUAN -> offline.model.id
        TrEngine.GENERAL -> online.preferred.key
    }

    private fun notReady(engine: TrEngine): String? {
        val cfg = settings.config.value
        return when (engine) {
            TrEngine.CLOUD -> if (cfg.cloudUsable) null else "在线 AI 还没连接"
            TrEngine.LOCAL -> if (cfg.localReady) null else "离线 AI 还没下载或导入"
            TrEngine.HUNYUAN -> offline.availability().let { if (it.ready) null else it.reason ?: "混元翻译还不能用" }
            TrEngine.GENERAL -> null
        }
    }

    private fun engineLabel(engine: TrEngine): String {
        val cfg = settings.config.value
        return when (engine) {
            TrEngine.CLOUD -> if (cfg.cloudUsable) "${cfg.provider.name} · ${cfg.effectiveTranslateModel}" else "在线 AI（未配置）"
            TrEngine.LOCAL -> if (cfg.localReady) "本机 ${cfg.localLabel}" else "离线 AI（未下载）"
            TrEngine.HUNYUAN -> if (offline.availability().ready) offline.model.label else "混元翻译（未下载）"
            TrEngine.GENERAL -> online.preferred.label
        }
    }

    companion object {
        private const val BILINGUAL_PROMPT_VERSION = 1
        private const val BILINGUAL_GLOSSARY_VERSION = 0
    }
}
