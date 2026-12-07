package com.booknext.app.ui.reader.epub

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.ai.AiCache
import com.booknext.app.ai.AiCacheKeys
import com.booknext.app.ai.AiChunk
import com.booknext.app.ai.AiConfig
import com.booknext.app.ai.AiEngine
import com.booknext.app.ai.AiProviders
import com.booknext.app.ai.PromptVersions
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.AiSettings
import com.booknext.app.ai.MiniJson
import com.booknext.app.ai.Prompts
import com.booknext.app.data.local.db.BilingualTranslationDao
import com.booknext.app.data.local.db.BilingualTranslationEntity
import com.booknext.app.data.local.db.BilingualSentenceTranslationDao
import com.booknext.app.data.local.db.BilingualSentenceTranslationEntity
import com.booknext.app.data.remote.OnlineService
import com.booknext.app.data.remote.OnlineTranslator
import com.booknext.app.localai.LocalLlm
import com.booknext.app.localai.LocalModelManager
import com.booknext.app.localai.LocalModels
import com.booknext.app.offline.OfflineModelManager
import com.booknext.app.offline.OfflineModels
import com.booknext.app.offline.OfflineTranslator
import com.booknext.app.offline.TrEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.ArrayDeque
import javax.inject.Inject

internal suspend fun <T> runCancellable(block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

/** 阅读正文的显示方式。翻译只写入 data-bn-tr 属性，不改变原文文字。 */
enum class BilingualMode(val key: String, val label: String) {
    ORIGINAL("original", "原文"),
    DUAL("dual", "对照"),
    ONLY_TRANSLATION("only", "仅译文");

    companion object {
        fun of(key: String?): BilingualMode = entries.firstOrNull { it.key == key } ?: ORIGINAL
    }
}

/**
 * D6～D7：翻译单元。PARAGRAPH 是发布版本一直在用的行为（默认值，保证没碰过这个开关的用户
 * 体验不变）；SENTENCE 是研究中的新排版，靠 BilingualAnchorWriter 预先写好的句锚点逐句翻译。
 */
enum class BilingualUnitMode(val key: String, val label: String) {
    PARAGRAPH("paragraph", "按段"),
    SENTENCE("sentence", "按句");

    companion object {
        fun of(key: String?): BilingualUnitMode = entries.firstOrNull { it.key == key } ?: PARAGRAPH
    }
}

/** 自动翻译下一页允许使用什么网络。默认关闭，由用户在双语菜单里主动选择。 */
enum class BilingualPrefetch(val key: String, val label: String) {
    OFF("off", "关闭"),
    WIFI("wifi", "仅 Wi-Fi"),
    ANY("any", "Wi-Fi 和移动数据");

    companion object {
        fun of(key: String?): BilingualPrefetch = entries.firstOrNull { it.key == key } ?: OFF
    }
}

data class BilingualParagraph(val key: String, val text: String)

data class BilingualPage(val page: String, val paragraphs: List<BilingualParagraph>)

data class BilingualPages(
    val page: String,
    val view: String,
    val current: List<BilingualParagraph>,
    val next: List<BilingualParagraph>,
)

data class BilingualChoice(
    val id: String,
    val label: String,
    /** 在线服务是否已配置好 Key / 模型；离线模型是否已经下载完成 */
    val available: Boolean,
)

data class BilingualUi(
    val mode: BilingualMode = BilingualMode.ORIGINAL,
    val engine: TrEngine = TrEngine.GENERAL,
    val engineLabel: String = TrEngine.GENERAL.label,
    val status: String? = null,
    /** 四个类别下可以切换的具体服务 / 模型；名字和 AI 助手共用同一份配置 */
    val onlineProviders: List<BilingualChoice> = emptyList(),
    val onlineProviderId: String = "",
    val offlineModels: List<BilingualChoice> = emptyList(),
    val offlineModelId: String = "",
    val localModels: List<BilingualChoice> = emptyList(),
    val localModelId: String = "",
    val generalServices: List<BilingualChoice> = emptyList(),
    val generalServiceKey: String = "",
    val done: Int = 0,
    val total: Int = 0,
    val prefetch: BilingualPrefetch = BilingualPrefetch.OFF,
    val prefetchDone: Int = 0,
    val prefetchTotal: Int = 0,
    val switchingMode: Boolean = false,
    val cacheCount: Int = 0,
    val unusableCount: Int = 0,
    val fontScale: Float = 0.90f,
    val opacity: Float = 0.72f,
    val fontFamily: String = "inherit",
    val lineHeight: Float = 1.5f,
    val color: String = "auto",
    /** D6～D7：当前翻译单元；默认 PARAGRAPH，不碰这个开关的用户行为和发布版本完全一致。 */
    val unitMode: BilingualUnitMode = BilingualUnitMode.PARAGRAPH,
    /** 句级翻译的完成数/总数——和上面段级的 done/total 是两套独立计数，互不覆盖；
     * 状态文案（bilingualStatus）按 unitMode 决定读哪一套，不会出现「切到按句，提示还说按段」。 */
    val sentenceDone: Int = 0,
    val sentenceTotal: Int = 0,
    val sentencePrefetchDone: Int = 0,
    val sentencePrefetchTotal: Int = 0,
    /** 句级译文外观，和上面段级的 fontScale/opacity/... 完全独立的一套配置。 */
    val sentenceFontScale: Float = 0.90f,
    val sentenceOpacity: Float = 0.72f,
    val sentenceFontFamily: String = "inherit",
    val sentenceLineHeight: Float = 1.5f,
    val sentenceColor: String = "auto",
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
    /** 在线 AI / 离线 AI 一次最多翻 2 段，首批尽快显示，避免长批次期间整页空白。 */
    const val AI_BATCH_SIZE = 2
    private val BLOCK_TAGS = setOf("p", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote", "dd", "dt", "figcaption")
    private val TAG = Regex("(?s)<!--.*?-->|<![^>]*>|</?\\s*([A-Za-z][A-Za-z0-9:_-]*)(?:\\s[^>]*)?/?>")
    private val ENTITY = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos|nbsp);")

    private fun css(
        fontScale: Float,
        opacity: Float,
        fontFamily: String,
        lineHeight: Float,
        colorName: String,
    ): String {
        val scale = fontScale.coerceIn(0.80f, 1.05f)
        val alpha = opacity.coerceIn(0.60f, 1f)
        val family = fontFamily.takeIf { it in setOf("inherit", "serif", "sans-serif") } ?: "inherit"
        val leading = lineHeight.coerceIn(1.4f, 1.7f)
        val color = when (colorName) {
            "warm" -> "#8A8179"
            "blue" -> "#7890A2"
            "sage" -> "#7C8C78"
            "clay" -> "#A07B6F"
            "plum" -> "#8A7887"
            else -> "inherit"
        }
        // D6~D7：选择器都加上 html:not(.bn-unit-sentence) 范围限定——段级显示只在“翻译单元=按段”
        // 时生效，和句级的 html.bn-unit-sentence 范围互斥，避免切换单元后两套译文同屏出现
        // （根因是两套属性各自独立写入/清除，互不相关，必须靠 CSS 范围本身来互斥显示）。
        return "html:not(.bn-unit-sentence) [data-bn-tr]::after{content:attr(data-bn-tr);display:block;margin-top:.3em;" +
            "font-size:calc(1em * $scale);line-height:$leading;opacity:$alpha;font-family:$family;color:$color;" +
            "text-indent:0;font-style:normal;font-weight:normal;-webkit-user-select:none;user-select:none;}" +
            // 仅译文：连还没有译文的段落也隐藏原文，用「翻译中…」占位，避免半个屏幕还是英文原文
            "html.bn-only:not(.bn-unit-sentence) [data-bn-key]{font-size:0!important;}" +
            "html.bn-only:not(.bn-unit-sentence) [data-bn-key] *{display:none!important;}" +
            "html.bn-only:not(.bn-unit-sentence) [data-bn-tr]::after{font-size:var(--bn-fs)!important;opacity:1;}" +
            "html.bn-only:not(.bn-unit-sentence) [data-bn-key]:not([data-bn-tr])::after{content:'翻译中…';" +
            "display:block;margin-top:.3em;font-size:var(--bn-fs)!important;line-height:$leading;opacity:.55;" +
            "font-family:$family;color:$color;text-indent:0;font-style:normal;font-weight:normal;" +
            "-webkit-user-select:none;user-select:none;}"
    }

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

    /**
     * 采集当前页和下一页的段落。翻页模式按横向两屏判断；上下滚动和竖排也兼容。
     * 跨页段落会先放入当前页，下一页按稳定 key 去重。
     */
    fun collectPagesJs(): String = """
(function(){try{
var sel=${MiniJson.quote(BLOCK_SELECTOR)};
var d=document,W=innerWidth,H=innerHeight,se=d.scrollingElement||d.documentElement;
var horizontal=!!se&&se.scrollWidth>W+2;
var all=d.querySelectorAll(sel),current=[],next=[],anchor='';
function leaf(el){return !el.querySelector(sel);}
function hash(s){var h=5381;for(var i=0;i<s.length;i++)h=((h<<5)+h+s.charCodeAt(i))|0;return (h>>>0).toString(36);}
function hit(r,x0,y0,x1,y1){return r.right>x0&&r.left<x1&&r.bottom>y0&&r.top<y1;}
var page=(location.pathname.split('/').pop()||'chapter.xhtml');
for(var i=0;i<all.length;i++){
 var el=all[i];if(!leaf(el)||el.closest('aside'))continue;
 var text=(el.textContent||'').replace(/[\s\u00A0]+/g,' ').trim();if(!text)continue;
 var cs=getComputedStyle(el);if(cs.display==='none'||cs.visibility==='hidden')continue;
 var key=page+'|'+i+'|'+hash(text);el.setAttribute('data-bn-key',key);
 var r=el.getBoundingClientRect(),item={key:key,text:text};
 if(hit(r,0,0,W,H)){current.push(item);if(!anchor)anchor=key;}
 if(horizontal ? (hit(r,W,0,W*2,H)||hit(r,-W,0,0,H)) : hit(r,0,H,W,H*2))next.push(item);
}
current=current.filter(function(v,i,a){return a.findIndex(function(x){return x.key===v.key})===i;});
next=next.filter(function(v,i,a){return a.findIndex(function(x){return x.key===v.key})===i&&!current.some(function(x){return x.key===v.key});});
if(!anchor&&next.length)anchor=next[0].key;
return JSON.stringify({page:page,view:anchor||page+'|0',current:current,next:next});
}catch(e){return JSON.stringify({page:'',current:[],next:[],error:''+e});}})()
"""

    /** 判断当前网络是否允许预翻；纯函数，方便单元测试。 */
    fun canPrefetch(policy: BilingualPrefetch, connected: Boolean, metered: Boolean): Boolean =
        connected && when (policy) {
            BilingualPrefetch.OFF -> false
            BilingualPrefetch.WIFI -> !metered
            BilingualPrefetch.ANY -> true
        }

    /**
     * 从 EPUB 章节 XHTML 里提取与 collectJs 相近的段落文字，用于兼容旧的整章采集入口。
     * 段落键和网页里的 data-bn-key 使用同一规则；逐段 AI 缓存还会按原文兜底命中。
     */
    fun parseChapterParagraphs(page: String, html: String): BilingualPage {
        data class Frame(
            val tag: String,
            val index: Int,
            val aside: Boolean,
            val text: StringBuilder = StringBuilder(),
            var hasBlockChild: Boolean = false,
        )

        val stack = ArrayDeque<Frame>()
        val result = mutableListOf<BilingualParagraph>()
        var allIndex = 0
        var asideDepth = 0
        var cursor = 0

        fun appendText(raw: String) {
            if (raw.isEmpty()) return
            val decoded = decodeEntities(raw)
            stack.peekLast()?.text?.append(decoded)
        }

        fun closeFrame(frame: Frame) {
            if (!frame.aside && !frame.hasBlockChild) {
                val text = normalizeParagraph(frame.text.toString())
                if (text.isNotBlank()) {
                    result += BilingualParagraph("$page|${frame.index}|${hash(text)}", text)
                }
            }
        }

        for (m in TAG.findAll(html)) {
            appendText(html.substring(cursor, m.range.first))
            cursor = m.range.last + 1
            val raw = m.value
            if (raw.startsWith("<!--") || raw.startsWith("<!")) continue
            val name = (m.groups[1]?.value ?: "").substringAfterLast(':').lowercase()
            val closing = raw.startsWith("</")
            val selfClosing = raw.endsWith("/>")
            if (name == "br") {
                stack.peekLast()?.text?.append(' ')
                continue
            }
            if (name == "aside") {
                if (closing) asideDepth = (asideDepth - 1).coerceAtLeast(0) else if (!selfClosing) asideDepth++
                continue
            }
            if (name !in BLOCK_TAGS) continue
            if (closing) {
                val at = stack.indexOfLast { it.tag == name }
                if (at >= 0) {
                    while (stack.size > at) closeFrame(stack.removeLast())
                }
            } else {
                val parent = stack.peekLast()
                parent?.hasBlockChild = true
                val frame = Frame(name, allIndex++, asideDepth > 0)
                stack.addLast(frame)
                if (parent != null) parent.text.append(frame.text)
                if (selfClosing) closeFrame(stack.removeLast())
            }
        }
        appendText(html.substring(cursor))
        while (stack.isNotEmpty()) closeFrame(stack.removeLast())
        return BilingualPage(page, result.distinctBy { it.text })
    }

    /** 长按文字所在的段落；没有 data-bn-key 时返回空。 */
    fun findParagraphJs(): String = """
(function(){try{
var s=window.getSelection();if(!s||!s.rangeCount)return '{}';
var n=s.getRangeAt(0).startContainer;
var el=n.nodeType===1?n:n.parentElement;
var b=el&&el.closest?el.closest('[data-bn-key]'):null;
if(!b)return '{}';
var text=(b.textContent||'').replace(/[\s\u00A0]+/g,' ').trim();
return JSON.stringify({key:b.getAttribute('data-bn-key')||'',text:text,page:(b.ownerDocument.location.pathname.split('/').pop()||'')});
}catch(e){return '{}';}})()
"""

    /** 排版或 WebView 重新加载后，核对译文属性是否真的还挂在当前 DOM 上。 */
    fun countAppliedJs(): String =
        "(function(){return document.querySelectorAll('[data-bn-tr]').length;})()"

    /** 仅译文核对：bn-only 已生效、原文文字宽度为零、子节点被隐藏、伪元素译文仍显示。 */
    fun verifyOnlyTranslationJs(): String = """
(function(){try{
var on=document.documentElement.classList.contains('bn-only');
var xs=document.querySelectorAll('[data-bn-tr]');
var keys=document.querySelectorAll('[data-bn-key]');
if(!keys.length)return JSON.stringify({on:on,n:xs.length,keyed:0,bad:0,ok:false});
var bad=0;for(var i=0;i<keys.length;i++){if(parseFloat(getComputedStyle(keys[i]).fontSize)!==0)bad++;}
var el=xs[0]||keys[0],cs=getComputedStyle(el),child=el.querySelector('*');
return JSON.stringify({on:on,n:xs.length,keyed:keys.length,bad:bad,size:cs.fontSize,child:child?getComputedStyle(child).display:'none',
 ok:on&&bad===0&&(!child||getComputedStyle(child).display==='none')});
}catch(e){return 'false';}})()
"""

    fun parseParagraph(raw: String?): BilingualParagraph? {
        if (raw.isNullOrBlank() || raw == "null" || raw == "{}") return null
        val value = MiniJson.parseOrNull(raw)
        val text = value as? String ?: raw
        val obj = MiniJson.obj(MiniJson.parseOrNull(text)) ?: return null
        val key = MiniJson.str(obj["key"]).orEmpty()
        val body = MiniJson.str(obj["text"]).orEmpty()
        return if (key.isBlank() || body.isBlank()) null else BilingualParagraph(key, body)
    }

    private fun normalizeParagraph(text: String): String =
        text.replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()

    private fun hash(text: String): String {
        var h = 5381
        for (ch in text) h = (h shl 5) + h + ch.code
        return h.toUInt().toString(36)
    }

    private fun decodeEntities(text: String): String = ENTITY.replace(text) { m ->
        when (val e = m.groupValues[1]) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "nbsp" -> " "
            else -> {
                val code = when {
                    e.startsWith("#x", ignoreCase = true) -> e.drop(2).toIntOrNull(16)
                    e.startsWith("#") -> e.drop(1).toIntOrNull()
                    else -> null
                }
                code?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: m.value
            }
        }
    }

    /** 把已翻译的段落应用到网页；[translations] 的 key 由 [collectJs] 生成。 */
    fun applyJs(
        mode: BilingualMode,
        translations: Map<String, String>,
        fontScale: Float = 0.90f,
        opacity: Float = 0.72f,
        fontFamily: String = "inherit",
        lineHeight: Float = 1.5f,
        color: String = "auto",
    ): String {
        val data = translations.entries.joinToString(prefix = "{", postfix = "}") {
            MiniJson.quote(it.key) + ":" + MiniJson.quote(it.value)
        }
        val css = css(fontScale, opacity, fontFamily, lineHeight, color)
        return """
(function(mode,data){try{
var sel=${MiniJson.quote(BLOCK_SELECTOR)};
var d=document;
if(!document.getElementById('bn-c1-style')){var s=d.createElement('style');s.id='bn-c1-style';(d.head||d.documentElement).appendChild(s);}
// 这是段级的应用函数：每次运行都把“翻译单元=按句”标志摘掉，让段级 CSS 范围生效、句级范围失效。
d.documentElement.classList.remove('bn-unit-sentence');
document.getElementById('bn-c1-style').textContent=${MiniJson.quote(css)};
function leaf(el){return !el.querySelector(sel);}
function first(){var xs=d.querySelectorAll(sel);for(var i=0;i<xs.length;i++){var el=xs[i];if(!leaf(el)||el.closest('aside'))continue;var r=el.getBoundingClientRect();if(r.bottom>0&&r.top<innerHeight&&r.right>0&&r.left<innerWidth&&(el.textContent||'').trim())return el;}return null;}
var anchor=first();var old=anchor?anchor.getBoundingClientRect():null;var beforeKey=anchor?(anchor.getAttribute('data-bn-key')||''):'';var n=0;
d.documentElement.classList.remove('bn-only');
var xs=d.querySelectorAll('[data-bn-key]');
for(var i=0;i<xs.length;i++){var el=xs[i],key=el.getAttribute('data-bn-key')||'',tr=data[key],cs=getComputedStyle(el);
 el.style.setProperty('--bn-fs',cs.fontSize);
 if(mode!=='original'&&tr){el.setAttribute('data-bn-tr',tr);void el.offsetHeight;n++;}else{el.removeAttribute('data-bn-tr');}}
if(mode==='only')d.documentElement.classList.add('bn-only');else d.documentElement.classList.remove('bn-only');
void (document.body&&document.body.offsetHeight);
var moved=false;
if(anchor&&old&&anchor.isConnected){var now=anchor.getBoundingClientRect();var se=d.scrollingElement||d.documentElement;
 var dx=now.left-old.left,dy=now.top-old.top;
 if(Math.abs(dx)>.5){se.scrollLeft+=dx;moved=true;}
 if(Math.abs(dy)>.5){se.scrollTop+=dy;moved=true;}}
var after=first();var afterKey=after?(after.getAttribute('data-bn-key')||''):'';
if(beforeKey&&afterKey!==beforeKey){
 var target=null,xs2=d.querySelectorAll('[data-bn-key]');
 for(var j=0;j<xs2.length;j++){if(xs2[j].getAttribute('data-bn-key')===beforeKey){target=xs2[j];break;}}
 if(target&&target.isConnected){target.scrollIntoView({block:'start',inline:'nearest'});moved=true;after=first();afterKey=after?(after.getAttribute('data-bn-key')||''):'';}
}
return JSON.stringify({page:(location.pathname.split('/').pop()||'chapter.xhtml'),href:location.href,keyed:d.querySelectorAll('[data-bn-key]').length,withTr:d.querySelectorAll('[data-bn-tr]').length,shown:n,mid:mode,moved:moved,before:beforeKey,after:afterKey,same:beforeKey===afterKey});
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

    /** 解析 collectPagesJs 的当前页 / 下一页结果。 */
    fun parseCollectedPages(raw: String?): BilingualPages? {
        if (raw.isNullOrBlank() || raw == "null") return null
        val value = MiniJson.parseOrNull(raw)
        val text = value as? String ?: raw
        val obj = MiniJson.obj(MiniJson.parseOrNull(text)) ?: return null
        val page = MiniJson.str(obj["page"]).orEmpty()
        fun items(name: String): List<BilingualParagraph> =
            MiniJson.arr(obj[name]).orEmpty().mapNotNull { v ->
                val o = MiniJson.obj(v) ?: return@mapNotNull null
                val key = MiniJson.str(o["key"]).orEmpty()
                val body = MiniJson.str(o["text"]).orEmpty()
                if (key.isBlank() || body.isBlank()) null else BilingualParagraph(key, body)
            }
        val view = MiniJson.str(obj["view"]).orEmpty()
        return if (page.isBlank()) null else BilingualPages(page, view, items("current"), items("next"))
    }

    /** 和句级缓存表里存的 sourceHash 用同一个哈希函数，纯函数、不依赖数据库/网络，可单测。 */
    fun sentenceHash(text: String): String {
        var h = 5381
        for (ch in text) h = (h shl 5) + h + ch.code
        return h.toUInt().toString(36)
    }

    /**
     * 真机复现过的真实 bug：缓存命中只按「书+章节+段落位置+句子序号」匹配，没有核对缓存行
     * 记录的原文是否和现在这一句的原文一致——切句/锚点规则调整后，旧缓存的「位置编号」可能
     * 对应着不同的原文，直接复用会出现「两句不同的原文显示相同旧译文」的张冠李戴。
     * 这个函数只做哈希核对这一步判断，不碰数据库，方便单测；真正的缓存查询仍在
     * BilingualViewModel.translateSentenceGroup 里，查完以后调这个函数做最后把关。
     */
    fun sentenceCacheIsStale(cachedSourceHashesByIndex: List<String>, currentSentenceTexts: List<String>): Boolean {
        if (cachedSourceHashesByIndex.size != currentSentenceTexts.size) return true
        return cachedSourceHashesByIndex.withIndex().any { (i, hash) -> hash != sentenceHash(currentSentenceTexts[i]) }
    }
}

@HiltViewModel
class BilingualViewModel @Inject constructor(
    private val settings: AiSettings,
    private val aiEngine: AiEngine,
    private val offline: OfflineTranslator,
    private val offlineManager: OfflineModelManager,
    private val online: OnlineTranslator,
    private val localManager: LocalModelManager,
    private val localLlm: LocalLlm,
    private val cache: AiCache,
    private val store: BilingualTranslationDao,
    private val sentenceStore: BilingualSentenceTranslationDao,
) : ViewModel() {
    private val _ui = MutableStateFlow(
        BilingualUi(
            engine = TrEngine.of(settings.bilingualEngine),
            engineLabel = engineLabel(TrEngine.of(settings.bilingualEngine)),
            prefetch = BilingualPrefetch.of(settings.bilingualPrefetch),
            fontScale = settings.bilingualFontScale,
            opacity = settings.bilingualOpacity,
            fontFamily = settings.bilingualFontFamily,
            lineHeight = settings.bilingualLineHeight,
            color = settings.bilingualColor,
            unitMode = BilingualUnitMode.of(settings.bilingualUnitMode),
            sentenceFontScale = settings.bilingualSentenceFontScale,
            sentenceOpacity = settings.bilingualSentenceOpacity,
            sentenceFontFamily = settings.bilingualSentenceFontFamily,
            sentenceLineHeight = settings.bilingualSentenceLineHeight,
            sentenceColor = settings.bilingualSentenceColor,
        ),
    )
    val ui: StateFlow<BilingualUi> = _ui.asStateFlow()

    init {
        refreshChoices()
        // AI 助手里换了服务或模型时，双语的引擎标签和服务商列表都要跟着刷新。
        viewModelScope.launch {
            settings.config.collect { refreshChoices() }
        }
        viewModelScope.launch {
            settings.customProviders.collect { refreshChoices() }
        }
        OfflineModels.ALL.forEach { m ->
            viewModelScope.launch { offlineManager.state(m).collect { refreshChoices() } }
        }
        LocalModels.ALL.forEach { m ->
            viewModelScope.launch { localManager.state(m).collect { refreshChoices() } }
        }
    }

    private val _translations = MutableStateFlow<Map<String, String>>(emptyMap())
    val translations: StateFlow<Map<String, String>> = _translations.asStateFlow()

    private var bookId = ""
    private var activePage = ""
    private var activeView = ""
    private var worker: Job? = null
    private var workerGeneration = 0L
    private var retranslateJob: Job? = null
    private val queue = LinkedHashMap<String, BilingualParagraph>()
    private val queued = HashSet<String>()
    private val prefetchKeys = HashSet<String>()

    // ── D6～D7 句级翻译队列：和上面段级的 queue/queued/prefetchKeys 完全独立，不混用 ──
    private var sentenceWorker: Job? = null
    private val sentenceQueue = LinkedHashMap<String, BilingualSentenceParagraph>()
    private val sentenceQueued = HashSet<String>()
    private val sentencePrefetchKeys = HashSet<String>()
    // requestSentencePages 跨页重置计数时（没有取消整个 worker，只是清空队列、把 done/total 清零）
    // 会递增这个值；正在翻译中的段落（已经从 sentenceQueue 里取出、还没跑完网络请求）继续完成后，
    // 不能再往“已经被清零的新一轮计数”里加——否则会出现“完成数超过总数”的错乱（真机实测复现过
    // 5/2 这种数字）。翻译结果本身（缓存、_sentenceTranslations）不受影响，只挡计数更新。
    private var sentenceEpoch = 0L
    private var activeSentenceView = ""
    private val _sentenceTranslations = MutableStateFlow<Map<String, String>>(emptyMap())
    val sentenceTranslations: StateFlow<Map<String, String>> = _sentenceTranslations.asStateFlow()

    private data class SentencePrepared(val paragraph: BilingualSentenceParagraph, val target: String, val tag: String)
    private class SentenceBatchFailure(val paragraph: BilingualSentenceParagraph, message: String) : Exception(message)

    private data class Prepared(
        val paragraph: BilingualParagraph,
        val target: String,
        val tag: String,
        val chapter: String,
        val sourceHash: String,
        val prefetch: Boolean,
    )

    private class BatchFailure(val paragraph: BilingualParagraph, message: String) : Exception(message)

    fun open(id: String) {
        if (id == bookId) return
        bookId = id
        activePage = ""
        cancelWorker("打开新书")
        queue.clear()
        queued.clear()
        prefetchKeys.clear()
        sentenceQueue.clear()
        sentenceQueued.clear()
        sentencePrefetchKeys.clear()
        activeSentenceView = ""
        _translations.value = emptyMap()
        _sentenceTranslations.value = emptyMap()
        _ui.update {
            it.copy(
                mode = BilingualMode.ORIGINAL, status = null,
                done = 0, total = 0, prefetchDone = 0, prefetchTotal = 0,
                sentenceDone = 0, sentenceTotal = 0, sentencePrefetchDone = 0, sentencePrefetchTotal = 0,
                cacheCount = 0, unusableCount = 0, revision = it.revision + 1,
            )
        }
        viewModelScope.launch {
            runCancellable {
                store.expireOldVersions(id, BILINGUAL_PROMPT_VERSION, BILINGUAL_GLOSSARY_VERSION, System.currentTimeMillis())
            }
            refreshCounts()
        }
    }

    fun setMode(mode: BilingualMode) {
        if (mode == _ui.value.mode) return
        if (mode == BilingualMode.ORIGINAL) {
            cancelWorker("切回原文")
            queue.clear()
            queued.clear()
            prefetchKeys.clear()
            sentenceQueue.clear()
            sentenceQueued.clear()
            sentencePrefetchKeys.clear()
            activeView = ""
            activeSentenceView = ""
            _ui.update { it.copy(done = 0, total = 0, prefetchDone = 0, prefetchTotal = 0, sentenceDone = 0, sentenceTotal = 0, sentencePrefetchDone = 0, sentencePrefetchTotal = 0) }
        }
        _ui.update {
            it.copy(
                mode = mode,
                status = null,
                switchingMode = mode == BilingualMode.ONLY_TRANSLATION && _translations.value.isNotEmpty(),
                revision = it.revision + 1,
            )
        }
    }

    /** D6～D7：切换翻译单元（按段/按句）。切换时清空两条队列，避免旧单元的半成品译文串场。 */
    fun setUnitMode(mode: BilingualUnitMode) {
        if (mode == _ui.value.unitMode) return
        settings.bilingualUnitMode = mode.key
        cancelWorker("切换翻译单元→${mode.label}")
        queue.clear(); queued.clear(); prefetchKeys.clear()
        sentenceQueue.clear(); sentenceQueued.clear()
        sentencePrefetchKeys.clear()
        activeView = ""; activeSentenceView = ""
        _translations.value = emptyMap()
        _sentenceTranslations.value = emptyMap()
        _ui.update {
            it.copy(
                unitMode = mode, status = null,
                done = 0, total = 0, prefetchDone = 0, prefetchTotal = 0,
                sentenceDone = 0, sentenceTotal = 0, sentencePrefetchDone = 0, sentencePrefetchTotal = 0,
                revision = it.revision + 1,
            )
        }
    }

    fun setSentenceFontScale(value: Float) {
        settings.bilingualSentenceFontScale = value
        _ui.update { it.copy(sentenceFontScale = settings.bilingualSentenceFontScale, revision = it.revision + 1) }
    }

    fun setSentenceOpacity(value: Float) {
        settings.bilingualSentenceOpacity = value
        _ui.update { it.copy(sentenceOpacity = settings.bilingualSentenceOpacity, revision = it.revision + 1) }
    }

    fun setSentenceFontFamily(value: String) {
        settings.bilingualSentenceFontFamily = value
        _ui.update { it.copy(sentenceFontFamily = settings.bilingualSentenceFontFamily, revision = it.revision + 1) }
    }

    fun setSentenceLineHeight(value: Float) {
        settings.bilingualSentenceLineHeight = value
        _ui.update { it.copy(sentenceLineHeight = settings.bilingualSentenceLineHeight, revision = it.revision + 1) }
    }

    fun setSentenceColor(value: String) {
        settings.bilingualSentenceColor = value
        _ui.update { it.copy(sentenceColor = settings.bilingualSentenceColor, revision = it.revision + 1) }
    }

    fun setEngine(engine: TrEngine) {
        switchEngine(engine, false)
    }

    /** [force]：类别没变、但具体服务商 / 离线模型变了，也要清掉旧模型生成的译文 */
    private fun switchEngine(engine: TrEngine, force: Boolean) {
        if (engine == _ui.value.engine && !force) return
        settings.bilingualEngine = engine.key
        cancelWorker("切换引擎→${engine.label}")
        queue.clear()
        queued.clear()
        prefetchKeys.clear()
        sentenceQueue.clear()
        sentenceQueued.clear()
        sentencePrefetchKeys.clear()
        _translations.value = emptyMap()
        _sentenceTranslations.value = emptyMap()
        _ui.update {
            it.copy(
                engine = engine,
                engineLabel = engineLabel(engine),
                status = notReady(engine),
                done = 0,
                total = 0,
                prefetchDone = 0,
                prefetchTotal = 0,
                sentenceDone = 0,
                sentenceTotal = 0,
                sentencePrefetchDone = 0,
                sentencePrefetchTotal = 0,
                switchingMode = false,
                revision = it.revision + 1,
            )
        }
    }

    /** 在线 AI：选服务商；配置在 AI 助手那份设置里，这里只切过去 */
    fun selectOnlineProvider(id: String): Boolean {
        val cfg = settings.config.value
        val p = AiProviders.byId(id) ?: settings.customProviders.value.firstOrNull { it.id == id } ?: return false
        if (!settings.configFor(p).cloudUsable) {
            _ui.update { it.copy(status = "${displayName(p.name)} 还没配置，去 AI 助手设置里选好模型并填 Key") }
            return false
        }
        val changed = cfg.provider.id != p.id
        settings.selectProvider(p)
        switchEngine(TrEngine.CLOUD, force = _ui.value.engine == TrEngine.CLOUD && changed)
        refreshChoices()
        return true
    }

    /** 混元翻译：在标准版 / 更准确版之间切；没下载的只提示，不切换 */
    fun selectOfflineModel(id: String): Boolean {
        val m = OfflineModels.byId(id) ?: return false
        if (!offlineManager.isReady(m)) {
            _ui.update { it.copy(status = "${m.label} 还没下载，去 AI 助手 → 翻译里下载") }
            return false
        }
        val changed = offline.model.id != m.id
        settings.offlineModelId = m.id
        offline.release()
        switchEngine(TrEngine.HUNYUAN, force = _ui.value.engine == TrEngine.HUNYUAN && changed)
        refreshChoices()
        return true
    }

    /** 离线 AI：选已经下载好的本机模型 */
    fun selectLocalModel(id: String): Boolean {
        val m = LocalModels.byId(id) ?: return false
        if (!localManager.isReady(m)) {
            _ui.update { it.copy(status = "${m.label} 还没下载，去 AI 助手 → 本机模型里下载") }
            return false
        }
        val changed = localLlm.model.id != m.id
        settings.localModelId = m.id
        localLlm.release()
        switchEngine(TrEngine.LOCAL, force = _ui.value.engine == TrEngine.LOCAL && changed)
        refreshChoices()
        return true
    }

    /** 通用翻译：微软 / 谷歌 */
    fun selectGeneralService(key: String): Boolean {
        val svc = OnlineService.of(key)
        val changed = settings.onlineService != svc.key
        settings.onlineService = svc.key
        switchEngine(TrEngine.GENERAL, force = _ui.value.engine == TrEngine.GENERAL && changed)
        refreshChoices()
        return true
    }

    private fun refreshChoices() {
        val cfg = settings.config.value
        val online = buildList {
            AiProviders.ALL.forEach { p ->
                val c = settings.configFor(p)
                if (p.id != AiProviders.CUSTOM.id || p.id == cfg.provider.id || c.cloudUsable) {
                    add(BilingualChoice(p.id, displayName(p.name), c.cloudUsable))
                }
            }
            settings.customProviders.value.forEach { p ->
                if (none { it.id == p.id }) {
                    add(BilingualChoice(p.id, p.name, settings.configFor(p).cloudUsable))
                }
            }
        }
        _ui.update {
            it.copy(
                engineLabel = engineLabel(it.engine, cfg),
                onlineProviders = online,
                onlineProviderId = cfg.provider.id,
                offlineModels = OfflineModels.ALL.map { m -> BilingualChoice(m.id, m.label, offlineManager.isReady(m)) },
                offlineModelId = offline.model.id,
                localModels = LocalModels.ALL.map { m -> BilingualChoice(m.id, m.label, localManager.isReady(m)) },
                localModelId = LocalModels.chosen(settings.localModelId).id,
                generalServices = OnlineService.entries.map { s -> BilingualChoice(s.key, s.label, true) },
                generalServiceKey = settings.onlineService,
            )
        }
    }

    private fun displayName(name: String): String =
        name.replace("（电脑上的模型）", "（电脑）").replace("自定义服务", "自定义")

    fun request(page: BilingualPage) {
        if (activePage.isNotBlank() && activePage != page.page) {
            // 切到新章节：丢弃旧章尚未开始的任务，但保留正在生成的一句话，避免截成半句。
            queue.clear()
            queued.clear()
            prefetchKeys.clear()
            _ui.update {
                it.copy(done = 0, total = 0, prefetchDone = 0, prefetchTotal = 0, status = null)
            }
        }
        activePage = page.page
        // 当前页永远优先：临时取下已排队的下一页任务，当前页入队后再放回队尾。
        val heldPrefetch = queue.entries.filter { prefetchKeys.contains(it.key) }.toList()
        heldPrefetch.forEach { queue.remove(it.key); queued.remove(it.key) }
        enqueue(page, prefetch = false)
        heldPrefetch.forEach {
            if (!queued.contains(it.key)) {
                queue[it.key] = it.value
                queued += it.key
            }
        }
    }

    /** 当前页优先入队，下一页随后预取；重复段落由 queued 集合自动去重。 */
    fun requestPages(pages: BilingualPages, includeNext: Boolean = true) {
        if (pages.view.isNotBlank() && activeView.isNotBlank() && activeView != pages.view) {
            // 译文插入本身会改变滚动位置，不能把每次 view 变化都当成用户换页去取消模型。
            // 未开始的任务重排到新当前页；正在生成的一段允许完整结束。
            queue.clear()
            queued.clear()
            prefetchKeys.clear()
            _ui.update {
                it.copy(done = 0, total = 0, prefetchDone = 0, prefetchTotal = 0, status = null)
            }
        }
        if (pages.view.isNotBlank()) activeView = pages.view
        if (pages.current.isNotEmpty()) request(BilingualPage(pages.page, pages.current))
        if (includeNext && pages.next.isNotEmpty()) prefetch(BilingualPage(pages.page, pages.next))
    }

    /** 下一页预取：排在当前页之后，不改变当前译文和显示方式。 */
    fun prefetch(page: BilingualPage) {
        enqueue(page, prefetch = true)
    }

    private fun enqueue(page: BilingualPage, prefetch: Boolean) {
        if (_ui.value.mode == BilingualMode.ORIGINAL || page.paragraphs.isEmpty()) return
        val current = _translations.value
        var added = 0
        for (p in page.paragraphs) {
            if (current.containsKey(p.key) || queued.contains(p.key)) continue
            queue[p.key] = p
            queued += p.key
            if (prefetch) prefetchKeys += p.key
            added++
        }
        if (added == 0) return
        _ui.update {
            val next = if (prefetch) it.copy(prefetchTotal = it.prefetchTotal + added)
            else it.copy(total = it.total + added)
            next.copy(status = bilingualStatus(next))
        }
        Log.i(
            "BookNext",
            if (prefetch) "双语预翻：下一页=${page.page} 段落=${page.paragraphs.size} 引擎=${engineLabel(_ui.value.engine)}"
            else "双语翻译队列：网页=${page.page} 请求=${queue.size} 引擎=${engineLabel(_ui.value.engine)}",
        )
        if (worker?.isActive != true) {
            val generation = workerGeneration
            val runEngine = _ui.value.engine
            worker = viewModelScope.launch { runQueue(generation, runEngine) }
        }
    }

    /**
     * D6～D7：句级入队的共用实现，和段级的 [enqueue] 结构对称（当前页/下一页都走这一个函数，
     * 用 [prefetch] 区分）。[page] 的每个元素是「一段 + 它按锚点顺序排好的句子列表」（来自
     * [BilingualSentenceReader.collectJs]/[BilingualSentenceReader.collectPagesJs] 的采集结果）
     * ——发请求以整段为单位（带整段原文做语境 + 这一段的句子列表），不是逐句发。
     */
    private fun enqueueSentences(page: BilingualSentencePage, prefetch: Boolean) {
        if (_ui.value.unitMode != BilingualUnitMode.SENTENCE || _ui.value.mode == BilingualMode.ORIGINAL) return
        if (page.paragraphs.isEmpty()) return
        val current = _sentenceTranslations.value
        var addedParagraphs = 0
        var addedSentences = 0
        for (p in page.paragraphs) {
            if (sentenceQueued.contains(p.key)) continue
            // 这一段里还有没翻过的句子才值得入队；已经全部翻过的段落跳过。
            if (p.sentences.all { current.containsKey(it.key) }) continue
            sentenceQueue[p.key] = p
            sentenceQueued += p.key
            if (prefetch) sentencePrefetchKeys += p.key
            addedParagraphs++
            addedSentences += p.sentences.count { !current.containsKey(it.key) }
        }
        if (addedParagraphs == 0) return
        _ui.update {
            val next = if (prefetch) it.copy(sentencePrefetchTotal = it.sentencePrefetchTotal + addedSentences)
            else it.copy(sentenceTotal = it.sentenceTotal + addedSentences)
            next.copy(status = bilingualStatus(next))
        }
        Log.i(
            "BookNext",
            if (prefetch) "双语句级预翻：下一页=${page.page} 段落=$addedParagraphs 句子=$addedSentences 引擎=${engineLabel(_ui.value.engine)}"
            else "双语句级翻译队列：网页=${page.page} 段落=$addedParagraphs 句子=$addedSentences 引擎=${engineLabel(_ui.value.engine)}",
        )
        if (sentenceWorker?.isActive != true) {
            val generation = workerGeneration
            val runEngine = _ui.value.engine
            sentenceWorker = viewModelScope.launch { runSentenceQueue(generation, runEngine) }
        }
    }

    /** D6～D7 句级：当前页入口，和段级的 [request] 对称。 */
    fun requestSentences(page: BilingualSentencePage) {
        enqueueSentences(page, prefetch = false)
    }

    /** D6～D7 句级：下一页预翻入口，和段级的 [prefetch] 对称——排在当前页之后，不改变当前译文和显示方式。 */
    fun prefetchSentences(page: BilingualSentencePage) {
        enqueueSentences(page, prefetch = true)
    }

    /**
     * D6～D7 句级：当前页 + 下一页一次性处理的入口，和段级的 [requestPages] 对称。按
     * [BilingualSentencePages.view]（当前可见的句锚点）判断是不是真的换页了——译文插入本身
     * 会改变滚动位置，不能把每次 view 变化都当成用户换页去清空队列。
     */
    fun requestSentencePages(pages: BilingualSentencePages, includeNext: Boolean = true) {
        if (pages.view.isNotBlank() && activeSentenceView.isNotBlank() && activeSentenceView != pages.view) {
            sentenceQueue.clear()
            sentenceQueued.clear()
            sentencePrefetchKeys.clear()
            sentenceEpoch++
            _ui.update {
                it.copy(sentenceDone = 0, sentenceTotal = 0, sentencePrefetchDone = 0, sentencePrefetchTotal = 0, status = null)
            }
        }
        if (pages.view.isNotBlank()) activeSentenceView = pages.view
        if (pages.current.isNotEmpty()) requestSentences(BilingualSentencePage(pages.page, pages.current))
        if (includeNext && pages.next.isNotEmpty()) prefetchSentences(BilingualSentencePage(pages.page, pages.next))
    }

    /** D6～D7 句级：取消下一页预翻——清掉还没开始翻的预翻段落，不影响当前页正在进行的翻译。 */
    fun cancelSentencePrefetch() {
        val pending = sentencePrefetchKeys.toList()
        var pendingSentences = 0
        val current = _sentenceTranslations.value
        pending.forEach { key ->
            if (sentenceQueued.contains(key)) {
                sentenceQueue.remove(key)?.let { p -> pendingSentences += p.sentences.count { !current.containsKey(it.key) } }
            }
        }
        sentenceQueued.removeAll(sentencePrefetchKeys.toSet())
        sentencePrefetchKeys.clear()
        _ui.update {
            val next = it.copy(sentencePrefetchTotal = (it.sentencePrefetchTotal - pendingSentences).coerceAtLeast(it.sentencePrefetchDone))
            next.copy(status = if (sentenceQueue.isEmpty() && sentenceWorker?.isActive != true) null else bilingualStatus(next))
        }
    }

    fun cancelPrefetch() {
        val pending = prefetchKeys.toList()
        pending.forEach { key -> if (queued.contains(key)) queue.remove(key) }
        queued.removeAll(prefetchKeys.toSet())
        prefetchKeys.clear()
        _ui.update {
            val next = it.copy(prefetchTotal = (it.prefetchTotal - pending.size).coerceAtLeast(it.prefetchDone))
            next.copy(status = if (queue.isEmpty() && worker?.isActive != true) null else bilingualStatus(next))
        }
    }

    fun modeRenderReady() {
        if (_ui.value.switchingMode) _ui.update { it.copy(switchingMode = false) }
    }

    fun modeRenderFailed(reason: String? = null) {
        if (_ui.value.switchingMode) {
            _ui.update { it.copy(switchingMode = false, status = reason ?: it.status) }
        }
    }

    fun setPrefetch(policy: BilingualPrefetch) {
        settings.bilingualPrefetch = policy.key
        if (policy == BilingualPrefetch.OFF) {
            cancelPrefetch()
            cancelSentencePrefetch()
        }
        _ui.update { it.copy(prefetch = policy) }
    }

    fun setFontScale(value: Float) {
        settings.bilingualFontScale = value
        _ui.update { it.copy(fontScale = settings.bilingualFontScale, revision = it.revision + 1) }
    }

    fun setOpacity(value: Float) {
        settings.bilingualOpacity = value
        _ui.update { it.copy(opacity = settings.bilingualOpacity, revision = it.revision + 1) }
    }

    fun setFontFamily(value: String) {
        settings.bilingualFontFamily = value
        _ui.update { it.copy(fontFamily = settings.bilingualFontFamily, revision = it.revision + 1) }
    }

    fun setLineHeight(value: Float) {
        settings.bilingualLineHeight = value
        _ui.update { it.copy(lineHeight = settings.bilingualLineHeight, revision = it.revision + 1) }
    }

    fun setColor(value: String) {
        settings.bilingualColor = value
        _ui.update { it.copy(color = settings.bilingualColor, revision = it.revision + 1) }
    }

    suspend fun exportChapter(
        chapter: String,
        chapterIndex: Int,
        chapterTitle: String,
        bookTitle: String,
        author: String,
        titles: Map<String, String>,
        chapterOrder: Map<String, Int>,
    ): BilingualExportDocument {
        val rows = store.doneForChapter(bookId, chapter)
            .groupBy { it.paragraphKey }
            .values
            .map { versions -> versions.maxBy { it.updatedAt } }
            .map {
            BilingualExportRow(
                chapter = it.chapter,
                chapterTitle = titles[it.chapter] ?: chapterTitle.ifBlank { it.chapter },
                paragraphKey = it.paragraphKey,
                source = it.sourceText,
                translation = it.translation,
            )
        }
        return BilingualExport.build(
            bookTitle = bookTitle,
            author = author,
            mode = exportMode(),
            rows = rows,
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            chapterOrder = chapterOrder,
        )
    }

    suspend fun exportBook(
        bookTitle: String,
        author: String,
        titles: Map<String, String>,
        chapterOrder: Map<String, Int>,
    ): BilingualExportDocument {
        val rows = store.doneForBook(bookId)
            .groupBy { it.paragraphKey }
            .values
            .map { versions -> versions.maxBy { it.updatedAt } }
            .map {
            BilingualExportRow(
                chapter = it.chapter,
                chapterTitle = titles[it.chapter] ?: it.chapter,
                paragraphKey = it.paragraphKey,
                source = it.sourceText,
                translation = it.translation,
            )
        }
        return BilingualExport.build(
            bookTitle = bookTitle,
            author = author,
            mode = exportMode(),
            rows = rows,
            chapterOrder = chapterOrder,
        )
    }

    private fun exportMode(): BilingualMode =
        if (_ui.value.mode == BilingualMode.ONLY_TRANSLATION) BilingualMode.ONLY_TRANSLATION else BilingualMode.DUAL

    private fun cancelWorker(reason: String) {
        val active = worker?.isActive == true
        val sentenceActive = sentenceWorker?.isActive == true
        workerGeneration++
        worker?.cancel()
        worker = null
        sentenceWorker?.cancel()
        sentenceWorker = null
        Log.i("BookNext", "双语：取消翻译任务，原因=$reason，段任务进行中=$active，句任务进行中=$sentenceActive")
    }

    private fun ensureCurrent(generation: Long) {
        if (generation != workerGeneration) throw CancellationException("翻译任务已切换")
    }

    private suspend fun runQueue(generation: Long, engine: TrEngine) {
        var firstAiItem = true
        while (queue.isNotEmpty()) {
            ensureCurrent(generation)
            val aiEngine = engine == TrEngine.CLOUD || engine == TrEngine.LOCAL
            // 首批先逐段流式显示；后续再按 2 段批量，兼顾首屏速度和总请求数。
            if (aiEngine && queue.size >= 2 && !firstAiItem) {
                val r = runCancellable { translateAiBatch(engine, generation) }
                val failure = r.exceptionOrNull()
                if (failure is CancellationException) throw failure
                ensureCurrent(generation)
                if (r.isFailure) {
                    val e = failure!!
                    val p = (e as? BatchFailure)?.paragraph ?: queue.values.firstOrNull()
                        ?: BilingualParagraph("", "")
                    val msg = e.message ?: "批量翻译失败"
                    if (p.key.isNotBlank()) markFailed(p, engine, msg)
                    Log.w("BookNext", "双语批量翻译失败：$msg")
                    _ui.update { it.copy(status = msg) }
                    queue.clear()
                    queued.clear()
                    prefetchKeys.clear()
                    refreshCounts()
                    return
                }
                continue
            }
            val entry = queue.entries.first()
            queue.remove(entry.key)
            val p = entry.value
            val wasPrefetch = prefetchKeys.contains(p.key)
            val r = runCancellable {
                translateOne(
                    p,
                    engine,
                    onPartial = if (wasPrefetch) null else previewer(p, generation),
                )
            }
            val failure = r.exceptionOrNull()
            if (failure is CancellationException) throw failure
            ensureCurrent(generation)
            queued.remove(p.key)
            prefetchKeys.remove(p.key)
            if (r.isSuccess) {
                val text = r.getOrNull().orEmpty().trim()
                if (text.isNotBlank()) {
                    accept(p, text, wasPrefetch, generation)
                }
            } else {
                val msg = failure?.message ?: "翻译失败"
                if (!wasPrefetch) markFailed(p, engine, msg)
                Log.w("BookNext", if (wasPrefetch) "双语预翻失败：$msg" else "双语翻译失败：$msg")
                _ui.update { it.copy(status = msg) }
                Log.w("BookNext", "双语翻译队列停止：$msg")
                queue.clear()
                queued.clear()
                prefetchKeys.clear()
                refreshCounts()
                return
            }
            if (aiEngine) firstAiItem = false
            if (engine == TrEngine.GENERAL && queue.isNotEmpty()) delay(900)
        }
        ensureCurrent(generation)
        _ui.update { it.copy(status = null) }
        refreshCounts()
        Log.i("BookNext", "双语翻译完成：${_ui.value.done}/${_ui.value.total} 段，引擎=${_ui.value.engineLabel}")
    }

    /**
     * D6～D7 句级翻译队列的主循环，和上面段级的 [runQueue] 完全独立（不同的队列、不同的缓存表、
     * 不同的进度计数）。每次只处理一个「段落单元」（整段原文 + 这一段的句子列表），因为
     * [SentenceTranslation.buildMessages] 本身就是以整段语境为单位发请求，不需要再跨段批量。
     */
    private suspend fun runSentenceQueue(generation: Long, engine: TrEngine) {
        // 严格单线程、一条一条处理（和段级 runQueue 结构完全对齐），不用并发通道。
        //
        // 之前为了提速用过“多个并发通道各自抢队列”的写法（SENTENCE_CONCURRENCY），结果引入了
        // 一个真实的竞态漏洞：队列排空的瞬间，多个通道会同时判断“没活干了”各自退出；几乎同一时刻
        // 如果主线程因为翻页/滚动把新内容塞进队列，塞入前检查“worker 是否还在跑”
        // （sentenceWorker?.isActive）会看到旧 worker 还没收尾、显示“在跑”，于是不会启动新 worker
        // 去处理——但旧 worker 的几个通道其实已经全部退出循环了，没有人会再去看这条新内容。
        // 结果是：这条内容卡在队列里，可能很久都不会被处理，如果中途又触发了翻页重置，
        // 还会被直接清空、连请求都没发出去。这极可能是“标题不翻译、长段落偶尔漏译”的真正原因——
        // 不是提示词或超时问题，是这些段落进队列的时机刚好撞上了这个并发漏洞的窗口。
        //
        // 严格单线程没有这个漏洞：任何时刻只有一个处理者，队列状态和“是否在跑”永远一致，
        // 不会有“判断在跑但实际已经退出”的歧义。代价是放弃了这次为提速加的并发，按句翻译
        // 重新变回逐条顺序请求——正确性优先于速度。
        while (sentenceQueue.isNotEmpty()) {
            ensureCurrent(generation)
            val entry = sentenceQueue.entries.first()
            val epoch = sentenceEpoch
            sentenceQueue.remove(entry.key)
            sentenceQueued.remove(entry.key)
            val wasPrefetch = sentencePrefetchKeys.remove(entry.key)
            val paragraph = entry.value
            val r = runCancellable { translateSentenceGroup(paragraph, engine, generation, wasPrefetch, epoch) }
            val failure = r.exceptionOrNull()
            if (failure is CancellationException) throw failure
            ensureCurrent(generation)
            if (r.isFailure) {
                val msg = failure?.message ?: "句级翻译失败"
                Log.w("BookNext", "双语句级翻译失败：$msg")
                _ui.update { it.copy(status = msg) }
                sentenceQueue.clear()
                sentenceQueued.clear()
                sentencePrefetchKeys.clear()
                return
            }
            if (engine == TrEngine.GENERAL && sentenceQueue.isNotEmpty()) delay(900)
        }
        ensureCurrent(generation)
        _ui.update { it.copy(status = null) }
        Log.i("BookNext", "双语句级翻译完成：${_ui.value.sentenceDone}/${_ui.value.sentenceTotal} 句，引擎=${_ui.value.engineLabel}")
    }

    /** 翻一个段落单元：先查句级缓存，没有再发请求。只有一句（标题、引文落款等）时不走编号协议，
     * 模型任何非空回复都当译文；多句时句数对不上最多再重试 2 次（一共最多 3 次请求），仍对不上
     * 标记待处理——绝不按比例猜拆，详见 translateSentenceGroup 内部注释。 */
    private suspend fun translateSentenceGroup(paragraph: BilingualSentenceParagraph, engine: TrEngine, generation: Long, prefetch: Boolean, epoch: Long) {
        ensureCurrent(generation)
        val target = Prompts.autoTarget(paragraph.text, settings.bilingualTargetLang)
        val tag = modelTag(engine)
        val chapter = BilingualAnchor.parseParagraph(paragraph.key)?.resourcePath ?: paragraph.key.substringBeforeLast('#')
        val sentenceTexts = paragraph.sentences.map { it.text }
        val expected = sentenceTexts.size
        if (expected == 0) return

        if (bookId.isNotBlank()) {
            val cached = runCancellable {
                sentenceStore.forParagraph(
                    bookId, chapter, paragraph.key, target, engine.key, tag,
                    SENTENCE_PROMPT_VERSION, SENTENCE_GLOSSARY_VERSION,
                )
            }.getOrNull().orEmpty()
            val sorted = cached.sortedBy { it.sentenceIndex }
            // 真机复现过的真实 bug：缓存命中只按「书+章节+段落位置+句子序号」匹配，完全没有
            // 核对缓存行记录的原文（sourceHash）是否和现在这一句的原文一致。切句/锚点规则
            // 多次调整后，旧缓存的「位置编号」可能对应着不同的原文，直接复用会出现「两句
            // 不同的原文显示相同的旧译文」这种张冠李戴。这里补上原文哈希核对：任何一句的
            // sourceHash 不匹配，整批缓存视为不可信，一律重新发真实翻译请求，不会只替换
            // 对不上的那一句去凑数。
            val sizeMatches = sorted.size == expected
            val staleCache = sizeMatches &&
                BilingualReader.sentenceCacheIsStale(sorted.map { it.sourceHash }, paragraph.sentences.map { it.text })
            if (sizeMatches && !staleCache) {
                val map = paragraph.sentences.mapIndexed { i, s -> s.key to sorted[i].translation }
                    .filter { it.second.isNotBlank() }.toMap()
                acceptSentences(map, expected, generation, prefetch, epoch)
                return
            }
        }

        notReady(engine)?.let { throw SentenceBatchFailure(paragraph, it) }
        val outcome = if (expected == 1) {
            // 单句段落（标题、引文落款等）：没有编号/顺序需要校验，用更简单的提示词，模型返回的
            // 任何非空文本本身就是译文——这是问题1（标题/引文不翻译）的根因修复，详见
            // Prompts.translateSingleSentenceMessages 文档注释。
            var lastError: String? = null
            suspend fun once(): String? = try {
                generateAiText(Prompts.translateSingleSentenceMessages(sentenceTexts[0], target), engine).ifBlank { null }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e.message
                null
            }
            val first = once()
            ensureCurrent(generation)
            val text = first ?: once()
            if (text != null) {
                SentenceTranslation.Outcome.Done(listOf(text))
            } else {
                // 补上和多句分支同样的失败诊断日志——这是单句（标题/引文落款）翻译仍然失败时
                // 用来定位真正原因的证据，不能再靠猜测。
                Log.w(
                    "BookNext",
                    "双语句级翻译：单句两次请求都失败或为空，段=${paragraph.key} 原文=${sentenceTexts[0].take(80)} 最后异常=$lastError",
                )
                SentenceTranslation.Outcome.Pending
            }
        } else {
            val firstRaw = try {
                generateAiText(SentenceTranslation.buildMessages(paragraph.text, sentenceTexts, target), engine)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw SentenceBatchFailure(paragraph, e.message ?: "句级翻译失败")
            }
            val firstOk = SentenceTranslation.validate(firstRaw, expected)
            if (firstOk != null) {
                SentenceTranslation.Outcome.Done(firstOk)
            } else {
                // 句数越多，编号标记协议被模型破坏的概率越高（真机实测反馈的“长段落偶尔漏译”）；
                // 多给一轮重试机会再放弃，仍然绝不猜拆——两轮都失败才进 Pending。
                var lastRaw: String? = null
                var done: List<String>? = null
                repeat(2) {
                    if (done != null) return@repeat
                    ensureCurrent(generation)
                    val retryRaw = try {
                        generateAiText(SentenceTranslation.buildRetryMessages(paragraph.text, sentenceTexts, target), engine)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                    lastRaw = retryRaw
                    done = retryRaw?.let { SentenceTranslation.validate(it, expected) }
                }
                done?.let { SentenceTranslation.Outcome.Done(it) } ?: run {
                    Log.w(
                        "BookNext",
                        "双语句级翻译：两次重试句数仍对不上，段=${paragraph.key} 期望句数=$expected " +
                            "首次响应片段=${firstRaw.take(120)} 末次重试响应片段=${lastRaw?.take(120)}",
                    )
                    SentenceTranslation.Outcome.Pending
                }
            }
        }
        when (outcome) {
            is SentenceTranslation.Outcome.Done -> {
                ensureCurrent(generation)
                val translations = outcome.translations
                if (bookId.isNotBlank()) {
                    val rows = paragraph.sentences.mapIndexed { i, s ->
                        BilingualSentenceTranslationEntity.explicit(
                            bookId = bookId, chapter = chapter, paragraphKey = paragraph.key,
                            sentenceIndex = i, sourceHash = sentenceHash(s.text), sourceText = s.text,
                            targetLang = target, engine = engine.key, model = tag,
                            promptVersion = SENTENCE_PROMPT_VERSION, glossaryVersion = SENTENCE_GLOSSARY_VERSION,
                            translation = translations.getOrElse(i) { "" },
                        )
                    }
                    runCancellable { sentenceStore.putAll(rows) }.onFailure { Log.w("BookNext", "句级译文写缓存失败", it) }
                }
                val map = paragraph.sentences.mapIndexed { i, s -> s.key to translations.getOrElse(i) { "" } }
                    .filter { it.second.isNotBlank() }.toMap()
                acceptSentences(map, expected, generation, prefetch, epoch)
            }
            SentenceTranslation.Outcome.Pending -> {
                Log.w(
                    "BookNext",
                    "双语句级翻译：两次句数都对不上，这一段标记待处理，不写入缓存，段=${paragraph.key}",
                )
                // 不写缓存、不显示译文，但进度仍要往前走，不能让进度条卡在这一段上。
                acceptSentences(emptyMap(), expected, generation, prefetch, epoch)
            }
        }
    }

    private fun acceptSentences(map: Map<String, String>, processedCount: Int, generation: Long, prefetch: Boolean, epoch: Long) {
        ensureCurrent(generation)
        if (map.isNotEmpty()) _sentenceTranslations.update { it + map }
        // 翻译结果本身（缓存/译文 map）不区分 epoch，始终写入——只有下面这个“完成数”的累加要防止
        // 跨页重置之后，旧一轮还没完成的在途请求回来把新一轮刚清零的计数又加乱（详见 sentenceEpoch 注释）。
        if (epoch != sentenceEpoch) return
        _ui.update {
            val next = if (prefetch) it.copy(sentencePrefetchDone = it.sentencePrefetchDone + processedCount)
            else it.copy(sentenceDone = it.sentenceDone + processedCount)
            next.copy(status = if (sentenceQueue.isEmpty()) null else bilingualStatus(next), revision = next.revision + 1)
        }
    }

    // sentenceHash 已经搬到 BilingualReader 这个纯函数对象里（方便单测），
    // 这里不再自己维护一份，统一调用同一个实现：BilingualReader.sentenceHash(text)。
    private fun sentenceHash(text: String): String = BilingualReader.sentenceHash(text)

    /** 在线 AI / 离线 AI 每批最多 2 段；首批完成就立刻刷新页面，解析失败自动退回逐段。 */
    private suspend fun translateAiBatch(engine: TrEngine, generation: Long) {
        ensureCurrent(generation)
        val entries = queue.entries.take(BilingualReader.AI_BATCH_SIZE).toList()
        val missing = mutableListOf<Prepared>()
        for ((key, paragraph) in entries) {
            queue.remove(key)
            queued.remove(key)
            val wasPrefetch = prefetchKeys.remove(key)
            val prepared = prepared(paragraph, engine, wasPrefetch)
            val cached = lookupCached(prepared, engine)
            if (cached != null) accept(paragraph, cached, wasPrefetch, generation) else missing += prepared
        }
        for ((target, group) in missing.groupBy { it.target }) {
            ensureCurrent(generation)
            if (group.size >= 2) {
                val raw = try {
                    generateAiText(
                        Prompts.translateBatchMessages(group.map { it.paragraph.text }, target),
                        engine,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw BatchFailure(group.first().paragraph, e.message ?: "批量翻译失败")
                }
                val parsed = Prompts.parseBatchTranslations(raw, group.size)
                if (parsed != null) {
                    group.forEachIndexed { i, p ->
                        ensureCurrent(generation)
                        save(p, engine, parsed[i], generation)
                        accept(p.paragraph, parsed[i], p.prefetch, generation)
                    }
                } else {
                    Log.w(
                        "BookNext",
                        "双语批量翻译解析失败，退回逐段：期望=${group.size} " +
                            "标记=${Regex("<<<\\d+>>>").findAll(raw).count()} 长度=${raw.length} 引擎=${engine.label}",
                    )
                    for (p in group) translatePreparedOne(p, engine, generation)
                }
            } else {
                group.singleOrNull()?.let { translatePreparedOne(it, engine, generation) }
            }
        }
    }

    private suspend fun translatePreparedOne(prepared: Prepared, engine: TrEngine, generation: Long) {
        val out = generateAiText(
            Prompts.translateMessages(prepared.paragraph.text, prepared.target),
            engine,
        )
        if (out.isBlank()) throw BatchFailure(prepared.paragraph, "${engine.label}没有返回译文")
        ensureCurrent(generation)
        save(prepared, engine, out, generation)
        accept(prepared.paragraph, out, prepared.prefetch, generation)
    }

    private suspend fun generateAiText(
        messages: List<com.booknext.app.ai.ChatMessage>,
        engine: TrEngine,
    ): String {
        notReady(engine)?.let { throw IllegalStateException(it) }
        val source = if (engine == TrEngine.LOCAL) AiSource.LOCAL else AiSource.CLOUD
        val gen = aiEngine.translator(source, feature = "bilingual", bookKey = bookId)
        val sb = StringBuilder()
        var failure: String? = null
        gen.stream(messages).collect { c ->
            when (c) {
                is AiChunk.Text -> sb.append(c.text)
                is AiChunk.Failed -> failure = c.message
                is AiChunk.Stalled -> Unit
                AiChunk.Done -> Unit
            }
        }
        // 诊断日志（问题E，只记录不改逻辑）：注意下面这行判断——中途收到 Failed 但 sb 已有
        // 内容时不会抛异常，会把这些不完整的文字当成成功结果返回。这是真实存在的行为，不是猜测：
        // 对有 <<<编号>>> 校验的多句路径（SentenceTranslation.validate/parseBatchTranslations）来说，
        // 不完整的文字通常缺编号或编号不连续，会被那边校验拒掉触发重试，不至于直接显示出来；
        // 但单句路径（once() 用 translateSingleSentenceMessages，没有编号校验）没有这层保护，收到半句
        // 就会被当作完整译文显示。这段日志只是记录「是否真的发生过这种中途失败但有部分文字」，
        // 下次复现时用来证实或推翻这个怀疑，这轮不动现有逻辑。
        if (failure != null && sb.isNotEmpty()) {
            Log.w(
                "BookNext",
                "双语翻译诊断：流式请求中途失败但已收到部分文字，当前逻辑仍会把这部分文字当成成功返回。" +
                    " 引擎=${engine.key} 失败信息=$failure 已收字数=${sb.length}" +
                    " 已收内容结尾=${sb.takeLast(60)}",
            )
        }
        failure?.takeIf { sb.isEmpty() }?.let { throw IllegalStateException(it) }
        return sb.toString().trim()
    }

    private fun prepared(paragraph: BilingualParagraph, engine: TrEngine, prefetch: Boolean): Prepared {
        val target = Prompts.autoTarget(paragraph.text, settings.bilingualTargetLang)
        return Prepared(
            paragraph = paragraph,
            target = target,
            tag = modelTag(engine),
            chapter = paragraph.key.substringBefore('|'),
            sourceHash = paragraph.key.split('|').getOrNull(2).orEmpty(),
            prefetch = prefetch,
        )
    }

    private suspend fun lookupCached(prepared: Prepared, engine: TrEngine): String? {
        if (bookId.isNotBlank()) {
            runCancellable {
                store.get(
                    bookId,
                    prepared.chapter,
                    prepared.paragraph.key,
                    prepared.target,
                    engine.key,
                    prepared.tag,
                    BILINGUAL_PROMPT_VERSION,
                    BILINGUAL_GLOSSARY_VERSION,
                )
            }.getOrNull()?.translation?.takeIf { it.isNotBlank() }?.let { return it }
        }
        val key = AiCacheKeys.of(
            "bilingual",
            prepared.paragraph.text,
            prepared.target,
            engine.key + "/" + prepared.tag,
            PromptVersions.BILINGUAL,
        )
        return cache.get(key)
    }

    private suspend fun save(prepared: Prepared, engine: TrEngine, out: String, generation: Long) {
        ensureCurrent(generation)
        val key = AiCacheKeys.of(
            "bilingual",
            prepared.paragraph.text,
            prepared.target,
            engine.key + "/" + prepared.tag,
            PromptVersions.BILINGUAL,
        )
        cache.put(key, "bilingual", out)
        if (bookId.isBlank()) return
        runCancellable {
            store.put(
                BilingualTranslationEntity(
                    bookId = bookId,
                    chapter = prepared.chapter,
                    paragraphKey = prepared.paragraph.key,
                    sourceHash = prepared.sourceHash,
                    sourceText = prepared.paragraph.text,
                    targetLang = prepared.target,
                    engine = engine.key,
                    model = prepared.tag,
                    promptVersion = BILINGUAL_PROMPT_VERSION,
                    glossaryVersion = BILINGUAL_GLOSSARY_VERSION,
                    translation = out,
                ),
            )
        }.onFailure { Log.w("BookNext", "双语译文写缓存失败", it) }
        ensureCurrent(generation)
    }

    private fun accept(paragraph: BilingualParagraph, text: String, prefetch: Boolean, generation: Long) {
        ensureCurrent(generation)
        val out = text.trim()
        if (out.isBlank()) return
        _translations.update { it + (paragraph.key to out) }
        _ui.update {
            val next = if (prefetch) it.copy(prefetchDone = it.prefetchDone + 1)
            else it.copy(done = it.done + 1)
            next.copy(status = if (queue.isEmpty()) null else bilingualStatus(next), revision = next.revision + 1)
        }
    }

    /** 流式预览只更新当前 DOM，不增加完成计数、不写缓存；最多约每 300ms 刷新一次。 */
    private fun previewer(paragraph: BilingualParagraph, generation: Long): (String) -> Unit {
        var lastAt = 0L
        return { text ->
            val now = SystemClock.elapsedRealtime()
            val current = text.trim()
            if (current.isNotBlank() && generation == workerGeneration &&
                (now - lastAt >= 300 || _translations.value[paragraph.key].isNullOrBlank())) {
                lastAt = now
                _translations.update { it + (paragraph.key to current) }
                _ui.update { it.copy(revision = it.revision + 1) }
            }
        }
    }

    private fun bilingualStatus(ui: BilingualUi): String? {
        val parts = buildList {
            // D6～D7：提示文案必须跟着当前真正在用的翻译单元走——按句模式下这里只会看
            // sentenceDone/sentenceTotal，不会出现「已经切到按句，提示还说按段」的真机反馈问题。
            if (ui.unitMode == BilingualUnitMode.SENTENCE) {
                if (ui.sentenceTotal > 0) add("本页翻译 ${ui.sentenceDone}/${ui.sentenceTotal} 句")
                if (ui.sentencePrefetchTotal > 0) add("下一页预翻 ${ui.sentencePrefetchDone}/${ui.sentencePrefetchTotal} 句")
            } else {
                if (ui.total > 0) add("本页翻译 ${ui.done}/${ui.total} 段")
                if (ui.prefetchTotal > 0) add("下一页预翻 ${ui.prefetchDone}/${ui.prefetchTotal} 段")
            }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    private suspend fun translateOne(
        paragraph: BilingualParagraph,
        engine: TrEngine,
        force: Boolean = false,
        onPartial: ((String) -> Unit)? = null,
    ): String {
        val text = paragraph.text
        val target = Prompts.autoTarget(text, settings.bilingualTargetLang)
        val tag = modelTag(engine)
        val chapter = paragraph.key.substringBefore('|')
        val sourceHash = paragraph.key.split('|').getOrNull(2).orEmpty()
        if (bookId.isNotBlank() && !force) {
            runCancellable {
                store.get(
                    bookId, chapter, paragraph.key, target, engine.key, tag,
                    BILINGUAL_PROMPT_VERSION, BILINGUAL_GLOSSARY_VERSION,
                )
            }.getOrNull()?.translation?.takeIf { it.isNotBlank() }?.let { return it }
        }
        val key = AiCacheKeys.of("bilingual", text, target, engine.key + "/" + tag, PromptVersions.BILINGUAL)
        if (!force) cache.get(key)?.let { return it }
        notReady(engine)?.let { throw IllegalStateException(it) }
        val out = when (engine) {
            TrEngine.CLOUD, TrEngine.LOCAL -> {
                val source = if (engine == TrEngine.LOCAL) AiSource.LOCAL else AiSource.CLOUD
                val gen = aiEngine.translator(source, feature = "bilingual", bookKey = bookId)
                val sb = StringBuilder()
                var failure: String? = null
                gen.stream(Prompts.translateMessages(text, target)).collect { c ->
                    when (c) {
                        is AiChunk.Text -> {
                            sb.append(c.text)
                            onPartial?.invoke(sb.toString().trim())
                        }
                        is AiChunk.Failed -> failure = c.message
                        is AiChunk.Stalled -> Unit
                        AiChunk.Done -> Unit
                    }
                }
                failure?.takeIf { sb.isEmpty() }?.let { throw IllegalStateException(it) }
                sb.toString().trim()
            }
            TrEngine.HUNYUAN -> offline.translate(
                text, target, feature = "bilingual", bookKey = bookId, onPartial = onPartial,
            ).getOrThrow()
            TrEngine.GENERAL -> online.translate(text, target).let {
                if (!it.success) throw IllegalStateException(it.error)
                it.text
            }
        }
        if (out.isBlank()) throw IllegalStateException("${engine.label}没有返回译文")
        cache.put(key, "bilingual", out)
        if (bookId.isNotBlank()) {
            runCancellable {
                store.put(
                    BilingualTranslationEntity(
                        bookId = bookId,
                        chapter = chapter,
                        paragraphKey = paragraph.key,
                        sourceHash = sourceHash,
                        sourceText = paragraph.text,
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

    fun retranslate(paragraph: BilingualParagraph, engine: TrEngine) {
        retranslateJob?.cancel()
        retranslateJob = viewModelScope.launch {
            _ui.update { it.copy(status = "正在用 ${engineLabel(engine)} 重翻这一段") }
            try {
                val out = translateOne(
                    paragraph,
                    engine,
                    force = true,
                    onPartial = previewer(paragraph, workerGeneration),
                )
                if (out.isNotBlank()) {
                    _translations.update { it + (paragraph.key to out) }
                    _ui.update { it.copy(status = null, revision = it.revision + 1) }
                    refreshCounts()
                    Log.i("BookNext", "双语重翻完成：引擎=${engineLabel(engine)}，段落=${paragraph.key}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val msg = e.message ?: "重翻失败"
                _ui.update { it.copy(status = msg) }
                markFailed(paragraph, engine, msg)
                Log.w("BookNext", "双语重翻失败：$msg")
            }
        }
    }

    fun clearUnusable() {
        viewModelScope.launch {
            runCancellable { store.clearUnusable(bookId) }
            cache.clearKind("bilingual")
            refreshCounts()
        }
    }

    /**
     * 清理「本章缓存（已翻译）」：严格只删当前这一章的持久化缓存（段级 + 句级两张表都按
     * bookId+chapter 两个条件删），绝不碰同一本书的其他章节、也绝不碰其他书——这是和
     * [clearUnusable]（按状态清全书失败/过期译文）、[store.clearBook]（清整本书）刻意区分
     * 开的第三种清理范围，不能和它们混用同一个 DAO 方法。
     *
     * [chapter] 是资源路径本身（和 [BilingualAnchor.paragraph]/[BilingualAnchor.sentence]
     * 的 resourcePath 同一份值，不含 '#'），调用方传入当前章节对应的 href 文件名。
     *
     * 清库后立刻把内存里这一章的 key 从段级/句级两个 Map 里摘掉，再 bump revision——
     * 复用已有的「有新译文到达就重新 applyJs」那条路径，网页会在下一轮 applyJs 时把这些
     * 锚点的 data-bn-tr/data-bn-str 属性去掉，不需要退出重进书籍才看到清理生效。
     */
    fun clearChapterCache(chapter: String) {
        if (chapter.isBlank()) return
        viewModelScope.launch {
            runCancellable { store.clearChapter(bookId, chapter) }
            runCancellable { sentenceStore.clearChapter(bookId, chapter) }
            _translations.update { map -> map.filterKeys { it.substringBefore('#') != chapter } }
            _sentenceTranslations.update { map -> map.filterKeys { it.substringBefore('#') != chapter } }
            _ui.update { it.copy(revision = it.revision + 1) }
            refreshCounts()
        }
    }

    private suspend fun markFailed(paragraph: BilingualParagraph, engine: TrEngine, reason: String) {
        if (bookId.isBlank()) return
        val text = paragraph.text
        val target = Prompts.autoTarget(text, settings.bilingualTargetLang)
        val tag = modelTag(engine)
        val chapter = paragraph.key.substringBefore('|')
        val sourceHash = paragraph.key.split('|').getOrNull(2).orEmpty()
        runCancellable {
            if (store.get(bookId, chapter, paragraph.key, target, engine.key, tag, BILINGUAL_PROMPT_VERSION, BILINGUAL_GLOSSARY_VERSION) == null) {
                store.put(
                    BilingualTranslationEntity(
                        bookId = bookId,
                        chapter = chapter,
                        paragraphKey = paragraph.key,
                        sourceHash = sourceHash,
                        sourceText = text,
                        targetLang = target,
                        engine = engine.key,
                        model = tag,
                        promptVersion = BILINGUAL_PROMPT_VERSION,
                        glossaryVersion = BILINGUAL_GLOSSARY_VERSION,
                        translation = "",
                        status = "failed",
                    ),
                )
            }
            refreshCounts()
        }.onFailure { Log.w("BookNext", "记录双语失败状态失败：$reason", it) }
    }

    private suspend fun refreshCounts() {
        if (bookId.isBlank()) return
        val done = runCancellable { store.countForBook(bookId) }.getOrDefault(0)
        val bad = runCancellable { store.countUnusable(bookId) }.getOrDefault(0)
        _ui.update { it.copy(cacheCount = done, unusableCount = bad) }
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

    private fun engineLabel(engine: TrEngine, cfg: AiConfig = settings.config.value): String {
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
        /** 句级缓存独立的 prompt/glossary 版本号——句级提示词（translateSentenceMessages）和段级不是同一份，不能共用版本号。 */
        private const val SENTENCE_PROMPT_VERSION = 1
        private const val SENTENCE_GLOSSARY_VERSION = 0
    }
}
