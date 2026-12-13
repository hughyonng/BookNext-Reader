package com.booknext.app.ui.reader.epub

import android.os.Bundle
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.FragmentActivity
import com.booknext.app.LocalActivity
import com.booknext.app.ReaderKeys
import com.booknext.app.data.local.db.BookEntity
import com.booknext.app.data.local.db.ReadingSessionEntity
import com.booknext.app.reader.withEpubCompatibility
import com.booknext.app.reader.withBilingualAnchors
import com.booknext.app.ui.reader.EdgeInfo
import com.booknext.app.ui.reader.FootnoteSheet
import com.booknext.app.ui.reader.ImageViewer
import com.booknext.app.ui.reader.LocalReaderBridge
import com.booknext.app.ui.reader.ReaderToolbarOverlay
import com.booknext.app.ui.reader.ReaderToolbarState
import com.booknext.app.ui.reader.TocEntry
import com.booknext.app.ui.reader.TtsState
import com.booknext.app.ui.reader.MarkKind
import com.booknext.app.ui.reader.MenuAction
import com.booknext.app.ui.reader.SelectionMenu
import com.booknext.app.ui.reader.SelectionMenuPrefs
import com.booknext.app.ui.reader.SelectionPayload
import com.booknext.app.ui.reader.HighlightStyles
import com.booknext.app.ui.reader.TtsTag
import com.booknext.app.ui.reader.TtsTags
import androidx.compose.ui.graphics.toArgb
import com.booknext.app.ai.MiniJson
import com.booknext.app.offline.TrEngine
import com.booknext.app.ui.reader.look.Fonts
import com.booknext.app.ui.reader.look.Look
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.Decoration
import org.readium.r2.navigator.DecorableNavigator
import org.readium.r2.navigator.html.HtmlDecorationTemplate
import org.readium.r2.navigator.html.HtmlDecorationTemplates
import org.readium.r2.navigator.preferences.ImageFilter
import org.readium.r2.navigator.preferences.ReadingProgression
import org.readium.r2.navigator.preferences.TextAlign
import org.readium.r2.navigator.preferences.Theme
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.mediatype.MediaType
import java.io.File

private var epubNavigatorRef: EpubNavigatorFragment? = null
private var epubPublicationRef: org.readium.r2.shared.publication.Publication? = null
private var epubSearchIndex: List<Pair<Int, String>>? = null
private var epubPendingHighlight: String = ""
/** AI 读书用的「书的键」（同一本书的原文、繁简转换版、PDF 电子书形态共用 bookId） */
private var epubCorpusKey: String = ""

/** 当前是否有可用网络、是否按流量计费。预翻策略由用户自己选。 */
private fun activeNetwork(ctx: android.content.Context): Pair<Boolean, Boolean> {
    val cm = ctx.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        ?: return false to true
    val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
    val connected = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    return connected to cm.isActiveNetworkMetered
}

private suspend fun buildEpubSearchIndex(
    publication: org.readium.r2.shared.publication.Publication,
): List<Pair<Int, String>> = withContext(Dispatchers.IO) {
    val index = mutableListOf<Pair<Int, String>>()
    for (chIdx in publication.readingOrder.indices) {
        val link = publication.readingOrder.getOrNull(chIdx) ?: continue
        try {
            val bytes = publication.get(link)?.read()?.getOrNull() ?: continue
            val text = bytes.toString(Charsets.UTF_8).replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
            if (text.length > 30) index += chIdx to text
        } catch (_: Exception) {
        }
    }
    index
}

/** 选中文字时从 WebView 取到的信息 */
private class SelInfo(
    val text: String,
    val locatorJson: String,
    val rect: android.graphics.RectF?,
    val before: String,
    val paragraph: String,
    /** PDF 电子书形态：选区所在段落在原版的页码（段落编号 b页码_序号 里取，普通 EPUB 为 null） */
    val page: Int? = null,
)

/** 选区前后的文字、所在段落（AI 解读只用前文，不发后文；「从这里朗读」才取后文） */
private fun selCtxJs(maxAfter: Int): String = """
(function(){${BilingualProbe.BN_TXT_FN}
var s=window.getSelection();if(!s||s.rangeCount==0||s.isCollapsed)return null;var r=s.getRangeAt(0);
var b=document.createRange();b.setStart(document.body,0);b.setEnd(r.startContainer,r.startOffset);var before=bnTxt(b);
var after='';if($maxAfter>0){var a=document.createRange();a.setStart(r.endContainer,r.endOffset);a.setEnd(document.body,document.body.childNodes.length);after=bnTxt(a).slice(0,$maxAfter);}
var n=r.startContainer;var el=n.nodeType==1?n:n.parentElement;
while(el&&el!==document.body&&!/^(p|div|li|blockquote|h[1-6]|dd|dt|td|pre|figcaption)${'$'}/i.test(el.tagName))el=el.parentElement;
var para=(el&&el!==document.body)?el.textContent:'';
var pe=n.nodeType==1?n:n.parentElement;var pg=null;
while(pe&&pe!==document.body){if(pe.id&&/^b\d+_\d+${'$'}/.test(pe.id)){pg=parseInt(pe.id.slice(1),10);break;}pe=pe.parentElement;}
return JSON.stringify({text:s.toString(),before:before.slice(-3000),para:para.slice(0,3000),after:after,pg:pg});})()
"""

/** 把选区扩大到整段（按块级元素找段落） */
private const val SELECT_PARA_JS = """
(function(){var s=window.getSelection();if(!s||s.rangeCount==0)return false;var n=s.getRangeAt(0).startContainer;
var el=n.nodeType==1?n:n.parentElement;
while(el&&el!==document.body&&!/^(p|div|li|blockquote|h[1-6]|dd|dt|td|pre|figcaption)$/i.test(el.tagName))el=el.parentElement;
if(!el||el===document.body)return false;var r=document.createRange();r.selectNodeContents(el);s.removeAllRanges();s.addRange(r);return true;})()
"""

/** evaluateJavascript 返回的是 JSON 编码后的值；我们的脚本返回 JSON 字符串，所以要解两次 */
private fun parseJsJson(raw: String?): Map<String, Any?>? {
    if (raw.isNullOrBlank() || raw == "null") return null
    val inner = MiniJson.parseOrNull(raw) as? String ?: return null
    return MiniJson.obj(MiniJson.parseOrNull(inner))
}

/** 波浪线：Readium 只自带背景高亮和下划线，这里加一种自定义样式 */
class WavyStyle(override val tint: Int, override val isActive: Boolean = false) :
    Decoration.Style, Decoration.Style.Tinted, Decoration.Style.Activable {
    override fun describeContents(): Int = 0
    override fun writeToParcel(dest: android.os.Parcel, flags: Int) { dest.writeInt(tint); dest.writeInt(if (isActive) 1 else 0) }
    override fun equals(other: Any?): Boolean = other is WavyStyle && other.tint == tint && other.isActive == isActive
    override fun hashCode(): Int = tint * 31 + if (isActive) 1 else 0
    companion object {
        @JvmField
        val CREATOR = object : android.os.Parcelable.Creator<WavyStyle> {
            override fun createFromParcel(p: android.os.Parcel) = WavyStyle(p.readInt(), p.readInt() == 1)
            override fun newArray(size: Int) = arrayOfNulls<WavyStyle>(size)
        }
    }
}

/**
 * 听书时正在读的那一句：[shown] 为 false 时只放一个看不见的占位（关掉高亮但仍要「跟着翻页」，
 * 翻页前要知道这一句在不在屏幕上）。
 */
class TtsSentenceStyle(override val tint: Int, val shown: Boolean) : Decoration.Style, Decoration.Style.Tinted {
    override fun describeContents(): Int = 0
    override fun writeToParcel(dest: android.os.Parcel, flags: Int) { dest.writeInt(tint); dest.writeInt(if (shown) 1 else 0) }
    override fun equals(other: Any?): Boolean = other is TtsSentenceStyle && other.tint == tint && other.shown == shown
    override fun hashCode(): Int = tint * 31 + if (shown) 1 else 0
    companion object {
        @JvmField
        val CREATOR = object : android.os.Parcelable.Creator<TtsSentenceStyle> {
            override fun createFromParcel(p: android.os.Parcel) = TtsSentenceStyle(p.readInt(), p.readInt() == 1)
            override fun newArray(size: Int) = arrayOfNulls<TtsSentenceStyle>(size)
        }
    }
}

/** 一次朗读最多取多少字（太长的章节分几次读完） */
private const val TTS_MAX_CHARS = 60000

/**
 * 从屏幕上露出的第一个字开始，取到本章结尾的文字（往前补到这一句的开头）。
 * 翻页模式下正文是分栏排的，caretRangeFromPoint 用的是屏幕坐标，所以能找到当前这一页的字。
 */
private fun ttsFromVisibleJs(maxChars: Int): String = """
(function(){try{${BilingualProbe.BN_TXT_FN}
${BilingualProbe.BN_SKIP_FN}
var W=innerWidth,H=innerHeight,r=null;var xs=[W*0.5,W*0.15,W*0.85,12,W-12];
outer:for(var y=6;y<H*0.7;y+=14){for(var k=0;k<xs.length;k++){var c=document.caretRangeFromPoint(xs[k],y);
if(c&&c.startContainer&&c.startContainer.nodeType==3&&document.body.contains(c.startContainer)&&!bnSkip(c.startContainer)&&c.startContainer.nodeValue.trim().length){r=c;break outer;}}}
if(!r)return null;var a=document.createRange();a.setStart(r.startContainer,r.startOffset);a.setEnd(document.body,document.body.childNodes.length);
var text=bnTxt(a);var b=document.createRange();b.setStart(document.body,0);b.setEnd(r.startContainer,r.startOffset);
var head=bnTxt(b).slice(-400);var m=Math.max(head.lastIndexOf('。'),head.lastIndexOf('！'),head.lastIndexOf('？'),head.lastIndexOf('.'),head.lastIndexOf('!'),head.lastIndexOf('?'),head.lastIndexOf('\n'));
var all=(m>=0?head.slice(m+1):'')+text;var cut=all.length>$maxChars;
return JSON.stringify({text:all.slice(0,$maxChars),cut:cut});}catch(e){return null;}})()
"""

/** 正在读的那一句的开头在不在屏幕上（不在就翻过去） */
private const val TTS_VISIBLE_JS = """
(function(){try{var g=window.readium&&readium.getDecorations?readium.getDecorations('tts'):null;
if(!g||!g.items||!g.items.length||!g.items[0].range)return null;var rs=g.items[0].range.getClientRects();if(!rs.length)return null;
var q=rs[0];return q.right>0&&q.left<innerWidth&&q.bottom>0&&q.top<innerHeight;}catch(e){return null;}})()
"""

/**
 * 听书高亮的诊断（11-27 真机反馈「高亮正在读的句子」开着但正文里没有高亮）：
 * Readium 的 tts 组里有几项、有没有定位到、画出了几个框、第一个框在哪、在不在屏幕上、这是哪个网页。
 * Readium 的容器是 body 下 data-group="tts" 的 div（拆 readium-navigator 3.1.2 的脚本核对过）。
 */
private const val TTS_DIAG_JS = """
(function(){try{var R=window.readium;var g=R&&R.getDecorations?R.getDecorations('tts'):null;
var n=g&&g.items?g.items.length:-1;var it=n>0?g.items[0]:null;var rg=!!(it&&it.range);
var c=document.querySelector('[data-group="tts"]');var bs=c?c.querySelectorAll('.bn-tts,.bn-tts-off'):[];var q=null;
if(bs.length)q=bs[0].getBoundingClientRect();if(!q&&rg){var rs=it.range.getClientRects();if(rs.length)q=rs[0];}
var vis=q?(q.right>0&&q.left<innerWidth&&q.bottom>0&&q.top<innerHeight):null;
return JSON.stringify({items:n,range:rg,boxes:bs.length,vis:vis,x:q?Math.round(q.left):null,y:q?Math.round(q.top):null,
page:location.pathname.split('/').slice(-2).join('/')});}catch(e){return JSON.stringify({err:''+e});}})()
"""

/** 清掉 App 自己画的听书高亮 */
private const val TTS_CLEAR_JS = """
(function(){try{var o=document.getElementById('bn-tts-layer');if(o)o.remove();if(window.CSS&&CSS.highlights)CSS.highlights.delete('bn-tts');
window.__bnTtsRange=null;return 'ok';}catch(e){return 'err';}})()
"""

/** App 自己找到的那一句在不在屏幕上 */
private const val TTS_OWN_VISIBLE_JS = """
(function(){try{var r=window.__bnTtsRange;if(!r)return null;var q=r.getClientRects()[0];if(!q)return null;
return q.right>0&&q.left<innerWidth&&q.bottom>0&&q.top<innerHeight;}catch(e){return null;}})()
"""

/**
 * Readium 翻不过去时，用脚本翻到 App 自己找到的那一句：
 * 翻页模式按页宽对齐 scrollLeft；上下滚动模式把这一句滚到屏幕上方四分之一处；竖排不动（交给 Readium）。
 */
private const val TTS_SCROLL_JS = """
(function(){try{var r=window.__bnTtsRange;if(!r)return 'none';var q=r.getClientRects()[0];if(!q)return 'norect';
var se=document.scrollingElement;var wm=getComputedStyle(document.body).writingMode||'';if(wm.indexOf('vertical')===0)return 'vertical';
if(se.scrollWidth>innerWidth+2){var pw=innerWidth;se.scrollLeft=Math.floor((se.scrollLeft+q.left)/pw)*pw;return 'paged';}
se.scrollTop=se.scrollTop+q.top-innerHeight*0.25;return 'scroll';}catch(e){return 'err '+e;}})()
"""

/**
 * Readium 没画出听书高亮时，App 自己在网页里找这一句并上色：
 * 在 body.textContent 里按原文找（有多处时用前文挑最像的一处，再挑离上一句最近、在它后面的），
 * 原文完全对不上时退一步按开头 24 个字找；找到后用 TreeWalker 换成网页里的 Range，
 * 优先用 CSS Highlight API 上色（不改网页结构），不支持时叠一层半透明色块。[show] 为 false 时只找位置（用来判断要不要翻页）。
 */
private fun ttsMarkJs(text: String, before: String, color: String, show: Boolean): String = """
(function(t,b,col,show){try{${BilingualProbe.BN_SKIP_FN}
var body=document.body;var hasTr=!!document.querySelector('.bn-tr');
var flt=hasTr?{acceptNode:function(n){return bnSkip(n)?2:1;}}:null;var full;
if(hasTr){var w0=document.createTreeWalker(body,NodeFilter.SHOW_TEXT,flt);var ps=[],n0;while((n0=w0.nextNode()))ps.push(n0.nodeValue);full=ps.join('');}
else full=body.textContent||'';
function sc(i){if(!b)return 0;var k=0,m=Math.min(b.length,i);while(k<m&&full.charCodeAt(i-1-k)===b.charCodeAt(b.length-1-k))k++;return k;}
var last=typeof window.__bnTtsAt==='number'?window.__bnTtsAt:0;var best=-1,bs=-1,cnt=0,i=full.indexOf(t);
while(i>=0&&cnt<500){var s=sc(i)*4+(i>=last?2:0);if(s>bs||(s===bs&&Math.abs(i-last)<Math.abs(best-last))){bs=s;best=i;}i=full.indexOf(t,i+1);cnt++;}
var how='exact';
if(best<0){var h=t.slice(0,Math.min(24,t.length));i=full.indexOf(h,Math.max(0,last-200));if(i<0)i=full.indexOf(h);
if(i>=0){best=i;how='head';t=full.substr(i,t.length);}}
if(best<0)return JSON.stringify({ok:false,found:false});
window.__bnTtsAt=best;var end=best+t.length;
var w=document.createTreeWalker(body,NodeFilter.SHOW_TEXT,flt);var pos=0,sn=null,so=0,en=null,eo=0,nd;
while((nd=w.nextNode())){var L=nd.nodeValue.length;if(!sn&&pos+L>best){sn=nd;so=best-pos;}if(sn&&pos+L>=end){en=nd;eo=end-pos;break;}pos+=L;}
if(!sn||!en)return JSON.stringify({ok:false,found:true,how:how});
var r=document.createRange();r.setStart(sn,so);r.setEnd(en,eo);window.__bnTtsRange=r;
var old=document.getElementById('bn-tts-layer');if(old)old.remove();if(window.CSS&&CSS.highlights)CSS.highlights.delete('bn-tts');
var paint='none';
if(show){if(window.CSS&&CSS.highlights&&window.Highlight){var st=document.getElementById('bn-tts-style');
if(!st){st=document.createElement('style');st.id='bn-tts-style';document.head.appendChild(st);}
st.textContent='::highlight(bn-tts){background-color:'+col+';}';CSS.highlights.set('bn-tts',new Highlight(r));paint='css';}
else{var se=document.scrollingElement;var lay=document.createElement('div');lay.id='bn-tts-layer';lay.style.pointerEvents='none';
var rs=r.getClientRects();for(var k=0;k<rs.length;k++){var q=rs[k];var d=document.createElement('div');
d.style.cssText='position:absolute;pointer-events:none;border-radius:3px;background:'+col+';left:'+(q.left+se.scrollLeft)+'px;top:'+(q.top+se.scrollTop)+'px;width:'+q.width+'px;height:'+q.height+'px';
lay.appendChild(d);}body.appendChild(lay);paint='boxes';}}
var q0=r.getClientRects()[0];var vis=q0?(q0.right>0&&q0.left<innerWidth&&q0.bottom>0&&q0.top<innerHeight):false;
return JSON.stringify({ok:true,found:true,how:how,paint:paint,vis:vis,at:best});}catch(e){return JSON.stringify({ok:false,err:''+e});}})(""" +
    MiniJson.quote(text) + "," + MiniJson.quote(before) + "," + MiniJson.quote(color) + "," + show + ")"

private fun decorationTemplates(): HtmlDecorationTemplates {
    val t = HtmlDecorationTemplates.defaultTemplates(alpha = 0.35, lineWeight = 2)
    t[TtsSentenceStyle::class] = HtmlDecorationTemplate(
        layout = HtmlDecorationTemplate.Layout.BOXES,
        element = { d ->
            val s = d.style as? TtsSentenceStyle
            if (s == null || !s.shown) "<div class=\"bn-tts-off\"/>"
            else {
                val c = s.tint
                "<div class=\"bn-tts\" style=\"background-color:rgba(${(c shr 16) and 255},${(c shr 8) and 255},${c and 255},0.28)\"/>"
            }
        },
        stylesheet = ".bn-tts{border-radius:3px;}",
    )
    t[WavyStyle::class] = HtmlDecorationTemplate(
        layout = HtmlDecorationTemplate.Layout.BOXES,
        element = { d ->
            val c = (d.style as? Decoration.Style.Tinted)?.tint ?: 0xB3422E
            val hex = String.format("%06X", c and 0xFFFFFF)
            "<div class=\"bn-wavy\" style='background-image:url(\"data:image/svg+xml,%3Csvg xmlns=%27http://www.w3.org/2000/svg%27 width=%278%27 height=%274%27%3E%3Cpath d=%27M0 3 Q2 0 4 3 T8 3%27 fill=%27none%27 stroke=%27%23" +
                hex + "%27 stroke-width=%271.4%27/%3E%3C/svg%3E\")'/>"
        },
        stylesheet = ".bn-wavy{background-repeat:repeat-x;background-position:left bottom;background-size:8px 4px;box-sizing:border-box;}" +
            "[data-writing-mode=\"vertical-rl\"].bn-wavy,[data-writing-mode=\"sideways-rl\"].bn-wavy{background-repeat:repeat-y;background-position:left top;background-size:4px 8px;}",
    )
    return t
}

/** 关掉 WebView 自带的选字菜单（复制、全选、分享、AI 写作）：只留我们自己的长按菜单 */
private val NoSystemMenu = object : android.view.ActionMode.Callback {
    override fun onCreateActionMode(mode: android.view.ActionMode, menu: android.view.Menu): Boolean { menu.clear(); return true }
    override fun onPrepareActionMode(mode: android.view.ActionMode, menu: android.view.Menu): Boolean { menu.clear(); return true }
    override fun onActionItemClicked(mode: android.view.ActionMode, item: android.view.MenuItem): Boolean = false
    override fun onDestroyActionMode(mode: android.view.ActionMode) {}
}

private fun annotationDecorations(
    anns: List<com.booknext.app.data.local.db.AnnotationEntity>,
    /** 原版 PDF 上划的线换成电子书里的位置（不是 PDF 电子书形态时为 null，这类划线不画） */
    convert: ((com.booknext.app.data.local.db.AnnotationEntity) -> Locator?)? = null,
): List<Decoration> = anns.mapNotNull { a ->
    if (!a.locatorJson.startsWith("{")) return@mapNotNull null
    val loc = (if (com.booknext.app.pdf.textlayer.PdfAnchor.isOriginal(a.locatorJson)) convert?.invoke(a)
        else runCatching { Locator.fromJSON(org.json.JSONObject(a.locatorJson)) }.getOrNull()) ?: return@mapNotNull null
    val tint = HighlightStyles.colorOf(a).color
    val style: Decoration.Style = when (MarkKind.of(a.type)) {
        MarkKind.HIGHLIGHT -> Decoration.Style.Highlight(tint = tint)
        MarkKind.UNDERLINE -> Decoration.Style.Underline(tint = tint)
        MarkKind.WAVY -> WavyStyle(tint)
    }
    Decoration(id = a.id, locator = loc, style = style)
}

/**
 * 原版 PDF 上划的线 → PDF 电子书形态里对应那一节的 Readium 位置：带上原文和前后文，交给 Readium 在正文里找。
 * [section] 是已经核对过原文在哪一节（null 时按页码推算）。
 */
private fun originalToLocator(a: com.booknext.app.data.local.db.AnnotationEntity, starts: List<Int>, section: Int?): Locator? {
    val pub = epubPublicationRef ?: return null
    val anchor = com.booknext.app.pdf.textlayer.PdfAnchor
    val mark = anchor.parse(a.locatorJson, a.selectedText, starts) ?: return null
    val sec = section ?: anchor.sectionOf(mark, starts)
    val link = pub.readingOrder.firstOrNull { it.href.toString().substringAfterLast('/') == "ch${sec + 1}.xhtml" }
        ?: pub.readingOrder.getOrNull(sec) ?: return null
    val url = org.readium.r2.shared.util.Url(link.href.toString()) ?: return null
    val (b, h, af) = anchor.reflowQuote(mark)
    return Locator(href = url, mediaType = link.mediaType ?: MediaType.XHTML,
        text = Locator.Text(before = b.takeLast(32), highlight = h, after = af.take(32)))
}

/**
 * 原版划的线在电子书里分别落在哪一节：按页码推出一节，再在这一节（以及前后各一节）的正文里找原文。
 * 返回「划线 id → 节序号」和找不到的划线 id。电子书是我们自己生成的（chN.xhtml），直接读 zip。
 */
private fun locateOriginalsInReflow(
    epub: java.io.File,
    anns: List<com.booknext.app.data.local.db.AnnotationEntity>,
    starts: List<Int>,
): Pair<Map<String, Int>, Set<String>> {
    val anchor = com.booknext.app.pdf.textlayer.PdfAnchor
    val found = HashMap<String, Int>()
    val miss = HashSet<String>()
    if (anns.isEmpty()) return found to miss
    try {
        java.util.zip.ZipFile(epub).use { zip ->
            val texts = HashMap<Int, String>()
            fun sectionText(i: Int): String = texts.getOrPut(i) {
                val e = zip.entries().asSequence().firstOrNull { it.name.endsWith("/ch${i + 1}.xhtml") || it.name == "ch${i + 1}.xhtml" }
                if (e == null) "" else anchor.xhtmlToText(zip.getInputStream(e).bufferedReader().readText())
            }
            val n = starts.size.coerceAtLeast(1)
            for (a in anns) {
                val mark = anchor.parse(a.locatorJson, a.selectedText, starts)
                if (mark == null) { miss += a.id; continue }
                val sec = anchor.sectionOf(mark, starts)
                val hit = listOf(sec, sec - 1, sec + 1).filter { it in 0 until n }.firstOrNull { anchor.inSectionText(sectionText(it), mark) }
                if (hit != null) found[a.id] = hit else miss += a.id
            }
        }
    } catch (e: Exception) {
        android.util.Log.w("BookNext", "核对原版划线失败", e)
    }
    return found to miss
}

/** 点击 / 手势设置：View 层的触摸回调里读这里（每次重组更新） */
/** 每本书在章内读到的位置：「章序号:章内进度」 */
private fun epubPositions(ctx: android.content.Context) =
    ctx.getSharedPreferences("epub_positions", android.content.Context.MODE_PRIVATE)

private class EpubTouch {
    var paged = true
    /** 上下滚动模式：不启用左右翻页、单手翻页和上下拉书签。 */
    var scroll = false
    var tb = false
    var rtl = false
    var oneHand = false
    var animated = true
    var onToggle: () -> Unit = {}
    var onBookmark: () -> Unit = {}
    var onImage: (String) -> Unit = {}
    /** 手指按下（关掉「点已有划线」弹出的菜单） */
    var onDown: () -> Unit = {}
    /** 这本书有划线：轻点时先查一下点的是不是划线 */
    var hasMarks = false
    var onMarkTap: (String, android.graphics.RectF?) -> Unit = { _, _ -> }
}

/** 点中的位置有没有划线：返回划线 id 和它的位置（设备像素，相对 WebView） */
private fun markHitJs(x: Float, y: Float): String = """
(function(x,y){try{var g=window.readium&&readium.getDecorations?readium.getDecorations('highlights'):null;if(!g||!g.items)return JSON.stringify({dbg:'no group'});
var p=window.devicePixelRatio||1;var cr=document.caretRangeFromPoint?document.caretRangeFromPoint(x,y):null;var dbg=[];
for(var i=g.items.length-1;i>=0;i--){var it=g.items[i];if(!it.range)continue;var hit=false;var rs=it.range.getClientRects();
for(var k=0;k<rs.length;k++){var r=rs[k];if(x>=r.left-3&&x<=r.right+3&&y>=r.top-3&&y<=r.bottom+3){hit=true;break;}}
if(!hit&&cr){try{hit=it.range.isPointInRange(cr.startContainer,cr.startOffset);}catch(e){}}
if(rs.length)dbg.push([Math.round(rs[0].left),Math.round(rs[0].top),Math.round(rs[0].right),Math.round(rs[0].bottom)]);
if(hit){var b=it.range.getBoundingClientRect();return JSON.stringify({id:it.decoration.id,l:b.left*p,t:b.top*p,r:b.right*p,b:b.bottom*p});}}
return JSON.stringify({dbg:'miss '+Math.round(x)+','+Math.round(y)+' n='+g.items.length+' '+JSON.stringify(dbg.slice(0,3))});}catch(e){return JSON.stringify({dbg:'err '+e});}})($x,$y)
"""

/** 在 Readium 当前可见的 HTML 资源里执行脚本 */
private var epubContainerRef: android.view.View? = null
private suspend fun evalInPage(script: String): String? {
    return evalInCurrentEpubResource(script)
}

/**
 * 在 Readium 当前可见的 HTML resource 上执行脚本。
 * 翻页模式会预加载前后页，不能从 View 树里按面积或子 View 顺序猜“当前页”。
 */
private suspend fun evalInCurrentEpubResource(script: String): String? {
    val navigator = epubNavigatorRef ?: return null
    return runCatching { navigator.evaluateJavascript(script) }.getOrNull()
}

private suspend fun evalInWebView(wv: WebView, script: String): String? {
    return kotlinx.coroutines.suspendCancellableCoroutine { c ->
        wv.evaluateJavascript(script) { r -> if (c.isActive) c.resumeWith(Result.success(r)) }
    }
}

private fun buildEpubSpannable(text: String, query: String): androidx.compose.ui.text.AnnotatedString {
    val builder = androidx.compose.ui.text.AnnotatedString.Builder(text)
    if (query.isBlank()) return builder.toAnnotatedString()
    var start = 0
    val lower = text.lowercase()
    val qLower = query.lowercase()
    while (true) {
        val idx = lower.indexOf(qLower, start)
        if (idx < 0) break
        builder.addStyle(androidx.compose.ui.text.SpanStyle(color = Color(0xFFB3422E)), idx, idx + qLower.length)
        start = idx + qLower.length
    }
    return builder.toAnnotatedString()
}

/** 阅读外观 → Readium 偏好。夜间类主题用真正的深色背景和浅色文字（不再是半透明遮罩，修掉「灰底深色字」） */
fun buildEpubPrefs(look: Look, sysDark: Boolean, vertical: Boolean): EpubPreferences {
    val night = look.isNight(sysDark)
    val font = Fonts.readium(look.effectiveFont(sysDark))
    return EpubPreferences(
        backgroundColor = org.readium.r2.navigator.preferences.Color(look.bg(sysDark)),
        textColor = org.readium.r2.navigator.preferences.Color(look.fg(sysDark)),
        theme = if (night) Theme.DARK else Theme.LIGHT,
        imageFilter = if (night) ImageFilter.DARKEN else null,
        fontSize = (look.fontSize / 16.0).coerceIn(0.6, 3.0),
        fontFamily = font,
        fontWeight = if (look.boldText) 1.3 else null,
        lineHeight = look.effectiveLineSpacing(sysDark).toDouble(),
        paragraphSpacing = look.paraSpacing.toDouble(),
        paragraphIndent = if (look.indent) 2.0 else 0.0,
        pageMargins = (look.margin / 6.0).coerceIn(0.3, 2.5),
        letterSpacing = look.letterSpacing.toDouble().coerceIn(0.0, 1.0),
        textAlign = if (look.justify) TextAlign.JUSTIFY else TextAlign.START,
        // 竖排只支持翻页
        scroll = !look.paged && !vertical,
        verticalText = vertical,
        readingProgression = if (vertical) ReadingProgression.RTL else ReadingProgression.LTR,
        publisherStyles = false,
    )
}

/** 阅读区里所有的 WebView（翻页模式下前后章各有一个） */
private fun allWebViews(root: android.view.View): List<WebView> {
    val out = ArrayList<WebView>()
    fun walk(v: android.view.View) {
        if (v is WebView) out += v else if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
    }
    walk(root)
    return out
}

/**
 * 第 4 轮 C0（只在测试版）：把双语小样的当前选择应用到这些网页。网页里已经是这个状态时脚本直接返回（翻页时不重复改），
 * 真改了网页就写一行「双语小样：…」日志，并让阅读页重画划线（Readium 画框时还没有译文，位置会偏）。
 */
private fun applyBilingualProbe(webs: List<WebView>, s: BilingualProbe.State) {
    if (!com.booknext.app.BuildConfig.DEBUG) return
    val js = BilingualProbe.applyJs(s)
    webs.forEach { w ->
        runCatching {
            w.evaluateJavascript(js) { raw ->
                val line = BilingualProbe.describe(parseJsJson(raw))
                if (line != null) {
                    android.util.Log.i("BookNext", line)
                    BilingualProbe.applied.value = BilingualProbe.applied.value + 1
                }
            }
        }.onFailure { android.util.Log.w("BookNext", "双语小样：注入失败", it) }
    }
}

/** 测试版：把当前网页里每条划线的位置写进日志（没有划线时不写） */
private suspend fun logMarks(moment: String) {
    if (!com.booknext.app.BuildConfig.DEBUG) return
    val r = parseJsJson(runCatching { evalInPage(BilingualProbe.MARKS_DIAG_JS) }.getOrNull())
    val n = (r?.get("n") as? Number)?.toInt() ?: 0
    if (n > 0 || r?.get("err") != null) android.util.Log.i("BookNext", BilingualProbe.describeMarks(moment, r))
}

/** 找当前屏幕上露出面积最大的 WebView（翻页模式下每章各有一个） */
private fun currentWebView(root: android.view.View): WebView? {
    val all = ArrayList<WebView>()
    fun walk(v: android.view.View) {
        if (v is WebView) all += v
        else if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
    }
    walk(root)
    val r = android.graphics.Rect()
    return all.maxByOrNull { w -> if (w.isShown && w.getGlobalVisibleRect(r)) r.width() * r.height() else 0 }
}

/** 避头尾、标点挤压；竖排时引号换成「」『』、两位以内数字横排合并 */
private fun typographyJs(vertical: Boolean, scroll: Boolean): String = """
(function(){
 if(!document.getElementById('bn-typo')){var s=document.createElement('style');s.id='bn-typo';
  var css='html,body{line-break:strict;text-spacing-trim:trim-start;}.bn-tcy{text-combine-upright:all;-webkit-text-combine:horizontal;}';
  if($scroll)css+='html,body{overflow-x:hidden!important;overscroll-behavior-x:none!important;}';
  s.textContent=css;
  (document.head||document.documentElement).appendChild(s);}
 document.querySelectorAll('aside').forEach(function(a){var t=(a.getAttributeNS('http://www.idpf.org/2007/ops','type')||a.getAttribute('epub:type')||'');if(/footnote|endnote|rearnote/.test(t))a.style.display='none';});
 if(!$vertical||window.__bnVert)return; window.__bnVert=1;
 var w=document.createTreeWalker(document.body,4,null,false),ns=[];while(w.nextNode())ns.push(w.currentNode);
 ns.forEach(function(n){var p=n.parentNode;if(!p||/^(SCRIPT|STYLE)$/.test(p.nodeName))return;
  var t=n.nodeValue,t2=t.replace(/\u201C/g,'\u300C').replace(/\u201D/g,'\u300D').replace(/\u2018/g,'\u300E').replace(/\u2019/g,'\u300F');
  var re=/[0-9]+/g,m,last=0,f=null;
  while((m=re.exec(t2))){if(m[0].length<=2){f=f||document.createDocumentFragment();f.appendChild(document.createTextNode(t2.slice(last,m.index)));var sp=document.createElement('span');sp.className='bn-tcy';sp.textContent=m[0];f.appendChild(sp);last=m.index+m[0].length;}}
  if(f){f.appendChild(document.createTextNode(t2.slice(last)));p.replaceChild(f,n);}else if(t2!==t)n.nodeValue=t2;});
})();
"""

@Composable
fun EpubReaderScreen(
    file: File,
    title: String,
    initialPage: Int = 0,
    fontSize: Int = 17,
    darkMode: Boolean = false,
    onBack: () -> Unit = {},
    onProgressChange: (Int) -> Unit = {},
    onDarkModeChange: (Boolean) -> Unit = {},
    onFontSizeChange: (Int) -> Unit = {},
    onOrientationChange: (String) -> Unit = {},
    onBrightnessChange: (Float) -> Unit = {},
    onToggleUI: () -> Unit = {},
    onTtsRequest: (String) -> Unit = {},
    isTtsPlaying: Boolean = false,
    stopTts: () -> Unit = {},
    ttsLoading: Boolean = false,
    ttsState: TtsState = TtsState(),
    onTtsStateChange: (TtsState) -> Unit = {},
    onOpenTtsSettings: () -> Unit = {},
    ttsNeuralState: com.booknext.app.voice.MeloTtsState = com.booknext.app.voice.MeloTtsState.NotDownloaded,
    ttsUseNeural: Boolean = false,
    onTtsUseNeural: (Boolean) -> Unit = {},
    onDownloadTtsVoice: () -> Unit = {},
    onDeleteTtsVoice: () -> Unit = {},
    onSetCoverFromScreenshot: (bookId: String, filePath: String) -> Unit = { _, _ -> },
    onSaveSetting: (key: String, value: Any) -> Unit = { _, _ -> },
    onSetTranslateEngine: (String) -> Unit = {},
    onSetTranslateTargetLang: (String) -> Unit = {},
    onTranslateText: () -> Unit = {},
    onDictionaryLookup: () -> Unit = {},
    onAnnotationsClick: () -> Unit = {},
    onNoteClick: () -> Unit = {},
    onTextLongPress: (String) -> Unit = {},
    onSetReaderBgColor: (String) -> Unit = {},
    book: BookEntity? = null,
    sessions: List<ReadingSessionEntity> = emptyList(),
    coverUrl: String? = null,
    onToggleFavorite: () -> Unit = {},
    currentVisualOptions: com.booknext.app.ui.reader.options.VisualOptions = com.booknext.app.ui.reader.options.VisualOptions(),
    currentControlOptions: com.booknext.app.ui.reader.options.ControlOptions = com.booknext.app.ui.reader.options.ControlOptions(),
    currentOtherOptions: com.booknext.app.ui.reader.options.OtherOptions = com.booknext.app.ui.reader.options.OtherOptions(),
    onSaveVisualOptions: (com.booknext.app.ui.reader.options.VisualOptions) -> Unit = {},
    onSaveControlOptions: (com.booknext.app.ui.reader.options.ControlOptions) -> Unit = {},
    onSaveOtherOptions: (com.booknext.app.ui.reader.options.OtherOptions) -> Unit = {},
    bookmarks: List<Int> = emptyList(),
    onAddBookmark: (Int) -> Unit = {},
    readerBgColor: String = "",
    showStatusBar: Boolean = false,
    showNavBar: Boolean = false,
    showProgressBar: Boolean = false,
    /** 记住章内位置用的键（同一本书的原文和繁简转换后共用；PDF 电子书形态单独一个） */
    positionKey: String = "",
    bilingual: BilingualViewModel? = null,
) {
    val bridge = LocalReaderBridge.current
    epubCorpusKey = bridge?.bookId?.takeIf { it.isNotBlank() } ?: file.absolutePath
    val look = bridge?.look ?: Look()
    val sysDark = bridge?.systemDark ?: darkMode
    val vertical = bridge?.vertical ?: false
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var uiVisible by remember { mutableStateOf(false) }
    var totalPages by remember { mutableIntStateOf(1) }
    var tocEntries by remember { mutableStateOf<List<TocEntry>>(emptyList()) }
    var epubTtsPlaying by remember { mutableStateOf(false) }
    var ttsChapterText by remember { mutableStateOf("") }
    LaunchedEffect(isTtsPlaying) { epubTtsPlaying = isTtsPlaying }
    // 长按菜单：选中文字（sel）或点了已有划线（tapped）
    var sel by remember { mutableStateOf<SelInfo?>(null) }
    var tapped by remember { mutableStateOf<Pair<com.booknext.app.data.local.db.AnnotationEntity, android.graphics.RectF?>?>(null) }
    var retranslateParagraph by remember { mutableStateOf<BilingualParagraph?>(null) }
    var pendingBilingualExport by remember { mutableStateOf<BilingualExportDocument?>(null) }
    val bilingualExportScope = rememberCoroutineScope()
    val bilingualExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri ->
        val doc = pendingBilingualExport
        pendingBilingualExport = null
        if (uri == null || doc == null) return@rememberLauncherForActivityResult
        bilingualExportScope.launch(Dispatchers.IO) {
            val ok = runCatching {
                ctx.contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8).use { writer ->
                    requireNotNull(writer) { "无法打开导出文件" }
                    writer.write(doc.content)
                }
            }.isSuccess
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    ctx,
                    if (ok) "已导出 ${doc.rowCount} 条译文" else "导出失败",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
    val menuPrefs = remember { SelectionMenuPrefs(ctx) }
    var menuKind by remember { mutableStateOf(menuPrefs.lastKind) }
    var navReady by remember { mutableIntStateOf(0) }
    var pageTick by remember { mutableIntStateOf(0) }
    var areaSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    var epubSearchQuery by remember { mutableStateOf("") }
    var epubSearchMatches by remember { mutableStateOf<List<Pair<Int, String>>>(emptyList()) }
    var showEpubSearchResults by remember { mutableStateOf(false) }
    var showEpubBackToResults by remember { mutableStateOf(false) }
    var epubSearching by remember { mutableStateOf(false) }
    var curChapter by remember { mutableIntStateOf(initialPage) }
    val noBilingualUi = remember { MutableStateFlow(BilingualUi()) }
    val noBilingualMap = remember { MutableStateFlow<Map<String, String>>(emptyMap()) }
    val bilingualUi by (bilingual?.ui ?: noBilingualUi).collectAsState()
    val bilingualTranslations by (bilingual?.translations ?: noBilingualMap).collectAsState()
    val noBilingualSentenceMap = remember { MutableStateFlow<Map<String, String>>(emptyMap()) }
    val bilingualSentenceTranslations by (bilingual?.sentenceTranslations ?: noBilingualSentenceMap).collectAsState()
    // 上次读到这一章的哪里（0～1）；只在章节对得上时用
    val initialProgression = remember(positionKey, initialPage) {
        if (positionKey.isEmpty()) null
        else epubPositions(ctx).getString(positionKey, null)?.split(':')
            ?.takeIf { it.size == 2 && it[0].toIntOrNull() == initialPage }?.get(1)?.toDoubleOrNull()
    }
    var chapterProg by remember { mutableFloatStateOf(0f) }
    var totalProg by remember { mutableFloatStateOf(0f) }
    var footnote by remember { mutableStateOf<String?>(null) }
    var imageBytes by remember { mutableStateOf<ByteArray?>(null) }

    val prefs = remember(look, sysDark, vertical) { buildEpubPrefs(look, sysDark, vertical) }
    LaunchedEffect(prefs) { epubNavigatorRef?.submitPreferences(prefs) }

    fun goChapter(idx: Int) {
        val nav = epubNavigatorRef ?: return
        val pub = epubPublicationRef ?: return
        scope.launch(Dispatchers.Main) {
            val link = pub.readingOrder.getOrNull(idx) ?: return@launch
            val url = org.readium.r2.shared.util.Url(link.href.toString()) ?: return@launch
            nav.go(Locator(href = url, mediaType = link.mediaType ?: MediaType.EPUB), animated = false)
        }
    }

    fun translateCurrentPage() {
        scope.launch {
            val vm = bilingual ?: return@launch
            if (vm.ui.value.unitMode == BilingualUnitMode.SENTENCE) {
                val pages = BilingualSentenceReader.parseCollectedPages(
                    evalInCurrentEpubResource(BilingualSentenceReader.collectPagesJs()),
                )
                if (pages == null || (pages.current.isEmpty() && pages.next.isEmpty())) {
                    Toast.makeText(ctx, "当前页没有可按句翻译的段落（含行内标签/实体的段落暂不支持按句）", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                if (vm.ui.value.mode == BilingualMode.ORIGINAL) vm.setMode(BilingualMode.DUAL)
                vm.requestSentencePages(pages, includeNext = true)
            } else {
                val pages = BilingualReader.parseCollectedPages(
                    evalInCurrentEpubResource(BilingualReader.collectPagesJs()),
                )
                if (pages == null || (pages.current.isEmpty() && pages.next.isEmpty())) {
                    Toast.makeText(ctx, "当前页没有可翻译的段落", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                if (vm.ui.value.mode == BilingualMode.ORIGINAL) vm.setMode(BilingualMode.DUAL)
                vm.requestPages(pages, includeNext = true)
            }
            Toast.makeText(ctx, "开始翻译本页和下一页", Toast.LENGTH_SHORT).show()
        }
    }

    fun translateNextPage() {
        scope.launch {
            val vm = bilingual ?: return@launch
            val hasNext = if (vm.ui.value.unitMode == BilingualUnitMode.SENTENCE) {
                val pages = BilingualSentenceReader.parseCollectedPages(
                    evalInCurrentEpubResource(BilingualSentenceReader.collectPagesJs()),
                )
                if (pages != null && pages.next.isNotEmpty()) {
                    if (vm.ui.value.mode == BilingualMode.ORIGINAL) vm.setMode(BilingualMode.DUAL)
                    vm.prefetchSentences(BilingualSentencePage(pages.page, pages.next))
                    true
                } else false
            } else {
                val pages = BilingualReader.parseCollectedPages(
                    evalInCurrentEpubResource(BilingualReader.collectPagesJs()),
                )
                if (pages != null && pages.next.isNotEmpty()) {
                    if (vm.ui.value.mode == BilingualMode.ORIGINAL) vm.setMode(BilingualMode.DUAL)
                    vm.prefetch(BilingualPage(pages.page, pages.next))
                    true
                } else false
            }
            if (hasNext) {
                Toast.makeText(ctx, "开始翻译下一页", Toast.LENGTH_SHORT).show()
            } else if (epubPublicationRef?.readingOrder?.getOrNull(curChapter + 1) != null) {
                if (vm.ui.value.mode == BilingualMode.ORIGINAL) vm.setMode(BilingualMode.DUAL)
                goChapter(curChapter + 1)
                Toast.makeText(ctx, "本章已到最后一页，翻到下一章", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(ctx, "已经是最后一页", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // 「AI 读书」里点了出处：跳到那一章的那个位置，并高亮开头几个字
    LaunchedEffect(navReady) {
        com.booknext.app.ai.AiCorpus.jumps.collect { j ->
            val nav = epubNavigatorRef ?: return@collect
            val link = epubPublicationRef?.readingOrder?.getOrNull(j.chapter) ?: return@collect
            val url = org.readium.r2.shared.util.Url(link.href.toString()) ?: return@collect
            epubPendingHighlight = j.snippet
            runCatching {
                nav.go(Locator(href = url, mediaType = link.mediaType ?: MediaType.EPUB,
                    locations = Locator.Locations(progression = j.progression.coerceIn(0.0, 1.0))), animated = false)
            }
        }
    }

    val touch = remember { EpubTouch() }
    touch.paged = look.paged || vertical
    touch.scroll = !look.paged && !vertical
    touch.tb = look.tapMode == "tb"
    touch.rtl = vertical
    touch.oneHand = look.oneHand
    touch.animated = look.pageAnim != "none"
    touch.onToggle = { uiVisible = !uiVisible }
    touch.onBookmark = {
        onAddBookmark(curChapter)
        Toast.makeText(ctx, if (curChapter in bookmarks) "已取消书签" else "已加书签", Toast.LENGTH_SHORT).show()
    }
    touch.onDown = { if (tapped != null) tapped = null }
    touch.hasMarks = (bridge?.annotations ?: emptyList()).any { it.locatorJson.startsWith("{") }
    touch.onMarkTap = { id, rect ->
        val a = (bridge?.annotations ?: emptyList()).firstOrNull { it.id == id }
        android.util.Log.i("BookNext", "点中划线 $id，找到=${a != null}，位置=$rect")
        if (a != null) { sel = null; tapped = a to rect }
    }
    // 划线显示在正文里（Readium decorations）；划线列表变了或换了文件就重新提交
    val anns = bridge?.annotations ?: emptyList()
    val annsNow = rememberUpdatedState(anns)
    // PDF 电子书形态：原版里划的线也显示在这里（先核对原文在哪一节，找不到的告诉外层，笔记里标「未能定位」）
    val reflowForm = bridge?.pdfSwitch?.reflow == true
    val pdfStarts = bridge?.pdfStarts ?: emptyList()
    var origSections by remember(file) { mutableStateOf<Map<String, Int>>(emptyMap()) }
    LaunchedEffect(anns, file, reflowForm, pdfStarts) {
        if (!reflowForm) return@LaunchedEffect
        val originals = anns.filter { com.booknext.app.pdf.textlayer.PdfAnchor.isOriginal(it.locatorJson) }
        val (secs, miss) = withContext(Dispatchers.IO) { locateOriginalsInReflow(file, originals, pdfStarts) }
        origSections = secs
        bridge?.reportUnlocated?.invoke(miss)
    }
    // 第 4 轮 C0（只在测试版）：双语小样。改了选择就应用到所有网页；真改了网页（probeTick 加一）就重画划线
    val probe by BilingualProbe.state.collectAsState()
    val probeTick by BilingualProbe.applied.collectAsState()
    LaunchedEffect(probe, navReady) {
        if (!com.booknext.app.BuildConfig.DEBUG) return@LaunchedEffect
        val root = epubContainerRef ?: return@LaunchedEffect
        applyBilingualProbe(allWebViews(root), probe)
    }
    // C1 正式实现：候选一属性 + CSS。先应用已有译文，再把当前可见和后续约 30 段交给翻译队列。
    LaunchedEffect(
        bilingualUi.mode,
        bilingualUi.engine,
        bilingualUi.revision,
        navReady,
        prefs,
        vertical,
        look.paged,
    ) {
        if (bilingual == null) return@LaunchedEffect
        delay(350)
        val sentenceMode = bilingualUi.unitMode == BilingualUnitMode.SENTENCE
        val apply = {
            if (sentenceMode) {
                BilingualSentenceReader.applyJs(
                    bilingualUi.mode,
                    bilingualSentenceTranslations,
                    bilingualUi.sentenceFontScale,
                    bilingualUi.sentenceOpacity,
                    bilingualUi.sentenceFontFamily,
                    bilingualUi.sentenceLineHeight,
                    bilingualUi.sentenceColor,
                )
            } else {
                BilingualReader.applyJs(
                    bilingualUi.mode,
                    bilingualTranslations,
                    bilingualUi.fontScale,
                    bilingualUi.opacity,
                    bilingualUi.fontFamily,
                    bilingualUi.lineHeight,
                    bilingualUi.color,
                )
            }
        }
        // Readium 知道当前可见的 HTML resource；翻页预加载页不要在这里猜。
        // 新页面加载后会由 onPageLoaded → navReady 再触发一次。
        var onlyVerified = false
        repeat(3) { attempt ->
            val raw = runCatching {
                evalInCurrentEpubResource(apply())
            }.onFailure { android.util.Log.w("BookNext", "双语注入失败", it) }.getOrNull()
            delay(300)
            val still = evalInCurrentEpubResource(
                if (sentenceMode) BilingualSentenceReader.countAppliedJs() else BilingualReader.countAppliedJs(),
            )
            val count = still?.toIntOrNull() ?: 0
            // 句级暂不做仅译文的 DOM 核对（verifyOnlyTranslationJs 只认段级的 data-bn-tr 属性），
            // 句模式下 count > 0 即视为已生效——这是已记录的范围限制，不是遗漏。
            val onlyRaw = if (
                !sentenceMode && bilingualUi.mode == BilingualMode.ONLY_TRANSLATION && count > 0
            ) {
                evalInCurrentEpubResource(BilingualReader.verifyOnlyTranslationJs())
            } else null
            val onlyOk = parseJsJson(onlyRaw)?.get("ok") == true
            if (
                bilingualUi.mode == BilingualMode.ONLY_TRANSLATION &&
                count > 0 &&
                (sentenceMode || onlyOk)
            ) {
                onlyVerified = true
            }
            if (com.booknext.app.BuildConfig.DEBUG) {
                val j = parseJsJson(raw)
                android.util.Log.i(
                    "BookNext",
                    "双语C1：单元=${bilingualUi.unitMode.key} 应用=${bilingualUi.mode.key} 显示=${j?.get("shown") ?: 0} 网页=${MiniJson.str(j?.get("page")) ?: "?"} " +
                        "已编号=${j?.get("keyed") ?: 0} 有译文=${j?.get("withTr") ?: 0} " +
                        "地址=${MiniJson.str(j?.get("href")) ?: "?"} 引擎=${bilingualUi.engineLabel} " +
                        "同段=${j?.get("same")} 核对=$count 尝试=${attempt + 1} " +
                        (onlyRaw?.let { "仅译文核对=$it " } ?: "") +
                        "前段=${MiniJson.str(j?.get("before")) ?: "?"} 后段=${MiniJson.str(j?.get("after")) ?: "?"} " +
                        "定位=${epubNavigatorRef?.currentLocator?.value?.href}",
                )
            }
            val translationsEmpty = if (sentenceMode) bilingualSentenceTranslations.isEmpty() else bilingualTranslations.isEmpty()
            if (bilingualUi.mode == BilingualMode.ORIGINAL || translationsEmpty) {
                return@LaunchedEffect
            }
            if (bilingualUi.mode != BilingualMode.ONLY_TRANSLATION && count > 0) {
                return@LaunchedEffect
            }
            if (onlyVerified) {
                bilingual.modeRenderReady()
                return@LaunchedEffect
            }
            delay(250)
        }
        if (bilingualUi.mode == BilingualMode.ONLY_TRANSLATION && bilingualUi.switchingMode) {
            bilingual.modeRenderFailed("译文已生成，但当前页暂未刷新")
        }
    }
    LaunchedEffect(
        bilingualUi.mode,
        bilingualUi.engine,
        bilingualUi.unitMode,
        navReady,
        pageTick,
        prefs,
        vertical,
        look.paged,
    ) {
        if (bilingual == null || bilingualUi.mode == BilingualMode.ORIGINAL) return@LaunchedEffect
        delay(350)
        val includeNext = when (bilingualUi.prefetch) {
            BilingualPrefetch.OFF -> false
            else -> {
                val (connected, metered) = activeNetwork(ctx)
                BilingualReader.canPrefetch(bilingualUi.prefetch, connected, metered)
            }
        }
        if (bilingualUi.unitMode == BilingualUnitMode.SENTENCE) {
            val pages = BilingualSentenceReader.parseCollectedPages(
                evalInCurrentEpubResource(BilingualSentenceReader.collectPagesJs()),
            ) ?: return@LaunchedEffect
            if (com.booknext.app.BuildConfig.DEBUG) {
                android.util.Log.i(
                    "BookNext",
                    "双语句级分页：当前=${pages.current.size} 段，下一页=${pages.next.size} 段，自动下一页=$includeNext",
                )
            }
            bilingual.requestSentencePages(pages, includeNext)
        } else {
            val pages = BilingualReader.parseCollectedPages(
                evalInCurrentEpubResource(BilingualReader.collectPagesJs()),
            ) ?: return@LaunchedEffect
            if (com.booknext.app.BuildConfig.DEBUG) {
                android.util.Log.i(
                    "BookNext",
                    "双语分页：当前=${pages.current.size} 段，下一页=${pages.next.size} 段，自动下一页=$includeNext",
                )
            }
            bilingual.requestPages(pages, includeNext)
        }
    }
    LaunchedEffect(anns, navReady, origSections, probeTick, bilingualUi.revision) {
        val nav = epubNavigatorRef ?: return@LaunchedEffect
        val convert: ((com.booknext.app.data.local.db.AnnotationEntity) -> Locator?)? =
            if (reflowForm) { a -> origSections[a.id]?.let { sec -> originalToLocator(a, pdfStarts, sec) } } else null
        if (probeTick > 0 || bilingualUi.revision > 0) {
            // 先记下 Readium 原来画的框和文字差多少，再清掉重画（看重画能不能把位置纠正过来）
            delay(300)
            logMarks("加或去译文后、重画前")
            runCatching { nav.applyDecorations(emptyList(), "highlights") }
        }
        runCatching { nav.applyDecorations(annotationDecorations(anns, convert), "highlights") }
        // 测试版：划线画好后把每条的位置记进日志（划线、删划线、加 / 去译文后都会走到这里）
        if (com.booknext.app.BuildConfig.DEBUG) {
            delay(800)
            logMarks(if (probeTick > 0 || bilingualUi.revision > 0) "重画后" else "划线更新后")
        }
    }
    touch.onImage = { url ->
        scope.launch(Dispatchers.IO) {
            val pub = epubPublicationRef ?: return@launch
            val href = url.substringAfter("/publication/", "").substringBefore('#').substringBefore('?')
            val u = org.readium.r2.shared.util.Url(href) ?: return@launch
            val bytes = try { pub.get(u)?.read()?.getOrNull() } catch (_: Exception) { null }
            if (bytes != null) withContext(Dispatchers.Main) { imageBytes = bytes }
        }
    }

    // 音量键翻页（设置里打开才生效）
    DisposableEffect(Unit) {
        ReaderKeys.handler = { fwd ->
            val nav = epubNavigatorRef
            if (nav != null) { if (fwd) nav.goForward(animated = touch.animated) else nav.goBackward(animated = touch.animated) }
            nav != null
        }
        onDispose {
            ReaderKeys.handler = null
            epubNavigatorRef = null
            epubPublicationRef = null
            epubSearchIndex = null
            epubContainerRef = null
        }
    }

    // 自动翻页：翻页模式按秒翻，滚动模式慢慢往下滚
    LaunchedEffect(look.autoPage, look.paged, look.autoSeconds, vertical) {
        if (!look.autoPage) return@LaunchedEffect
        val paged = look.paged || vertical
        while (true) {
            if (paged) {
                delay(look.autoSeconds * 1000L)
                if (!uiVisible) epubNavigatorRef?.goForward(animated = touch.animated)
            } else {
                delay(50)
                if (uiVisible) continue
                val root = epubNavigatorRef?.view ?: continue
                val wv = currentWebView(root) ?: continue
                val step = (wv.height / (look.autoSeconds * 20f)).toInt().coerceAtLeast(1)
                wv.evaluateJavascript("(function(){var e=document.scrollingElement;var b=e.scrollTop;window.scrollBy(0,$step);return e.scrollTop==b;})()") { atEnd ->
                    if (atEnd == "true") epubNavigatorRef?.goForward(animated = false)
                }
            }
        }
    }

    val chapterTitle = remember(tocEntries, curChapter) { tocEntries.lastOrNull { it.index <= curChapter }?.title ?: title }
    val progressLine = remember(curChapter, chapterProg, totalProg, totalPages, bridge?.charsPerMinute) {
        val chars = epubSearchIndex?.firstOrNull { it.first == curChapter }?.second?.length ?: 0
        val cpm = (bridge?.charsPerMinute ?: 400).coerceAtLeast(100)
        val left = ((1f - chapterProg) * chars / cpm).toInt()
        buildString {
            append("第 ${curChapter + 1}/$totalPages 节")
            if (chars > 0) append(" · 本章还剩约 ${left.coerceAtLeast(1)} 分钟")
            append(" · 全书 ${(totalProg * 100).toInt()}%")
        }
    }

    // ── 听书：从当前页开始读、正文里高亮当前句、翻页跟随、读完一章接着读下一章 ──
    val ttsB = bridge?.tts
    val fileKey = remember(file) { Integer.toHexString(file.absolutePath.hashCode()) }
    var ttsPendingStart by remember { mutableStateOf<TtsTag?>(null) }

    /** 开始朗读：[preset] 为 null 时从屏幕上露出的第一句读到本章结尾 */
    fun startEpubTts(fromHere: Boolean, preset: String? = null, presetCut: Boolean = false) {
        scope.launch(Dispatchers.Main) {
            val ch = curChapter
            var text = preset
            var cut = presetCut
            if (text == null) {
                val j = parseJsJson(runCatching { evalInPage(ttsFromVisibleJs(TTS_MAX_CHARS)) }.getOrNull())
                text = MiniJson.str(j?.get("text"))
                cut = j?.get("cut") == true
            }
            if (text.isNullOrBlank()) {
                // 取不到屏幕上的字（页面还没排好）：退回整章文字
                text = epubSearchIndex?.firstOrNull { it.first == ch }?.second?.take(TTS_MAX_CHARS) ?: ttsChapterText
                cut = false
            }
            if (text.isNullOrBlank()) {
                Toast.makeText(ctx, "正在准备朗读，请稍候再试", Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (com.booknext.app.BuildConfig.DEBUG) android.util.Log.i("BookNext",
                "听书开始：取到 ${text.length} 字，含译文=${BilingualProbe.containsTranslation(text)}，双语=${BilingualProbe.state.value.key}")
            val tb = ttsB
            if (tb == null) { onTtsRequest(text); return@launch }
            val lengths = epubSearchIndex?.map { it.first to it.second.length } ?: emptyList()
            tb.start(text, fromHere, TtsTags.scopeFor(lengths, ch, text.length), TtsTags.build(TtsTag(fileKey, ch, fromHere, cut)))
        }
    }

    // 当前句：画在正文里（看不见的占位也画，用来判断要不要翻页），不在屏幕上就翻过去
    val ttsCur = ttsB?.current
    val ttsHighlightOn = ttsB?.highlight != false
    val ttsFollowOn = ttsB?.follow != false
    val ttsTint = (bridge?.accent ?: Color(0xFF3D6FB4)).toArgb()
    LaunchedEffect(ttsCur, ttsHighlightOn, ttsFollowOn, navReady) {
        val nav = epubNavigatorRef ?: return@LaunchedEffect
        val tag = TtsTags.parse(ttsCur?.tag)
        val link = tag?.let { epubPublicationRef?.readingOrder?.getOrNull(it.chapter) }
        val url = link?.let { org.readium.r2.shared.util.Url(it.href.toString()) }
        if (ttsCur == null || tag == null || tag.fileKey != fileKey || link == null || url == null) {
            runCatching { nav.applyDecorations(emptyList(), "tts") }
            runCatching { evalInPage(TTS_CLEAR_JS) }
            if (ttsCur != null && ttsCur.tag.startsWith("epub")) android.util.Log.i("BookNext",
                "听书高亮：跳过（标记=${ttsCur.tag}，本书=$fileKey，章=${tag?.chapter}，有链接=${link != null}）")
            return@LaunchedEffect
        }
        val loc = Locator(
            href = url, mediaType = link.mediaType ?: MediaType.EPUB,
            text = Locator.Text(before = ttsCur.before.ifEmpty { null }, highlight = ttsCur.text),
        )
        runCatching { nav.applyDecorations(listOf(Decoration(id = "tts", locator = loc, style = TtsSentenceStyle(ttsTint, ttsHighlightOn))), "tts") }
        // 诊断 + 兜底（11-27）：看 Readium 有没有真的画出来；没画出来就 App 自己在网页里找这一句并上色
        delay(250)
        val diag = parseJsJson(runCatching { evalInPage(TTS_DIAG_JS) }.getOrNull())
        val boxes = (diag?.get("boxes") as? Number)?.toInt() ?: 0
        var visible = diag?.get("vis") as? Boolean
        var own = false
        val base = "听书高亮：第 ${ttsCur.index + 1} 句（${ttsCur.text.length} 字，前文 ${ttsCur.before.length} 字），第 ${tag.chapter + 1} 章，" +
            "href=$url，网页=${MiniJson.str(diag?.get("page")) ?: "?"}，Readium 项=${diag?.get("items")}，定位=${diag?.get("range")}，画出=$boxes"
        if (boxes == 0) {
            val color = "rgba(${(ttsTint shr 16) and 255},${(ttsTint shr 8) and 255},${ttsTint and 255},0.28)"
            val m = parseJsJson(runCatching { evalInPage(ttsMarkJs(ttsCur.text, ttsCur.before, color, ttsHighlightOn)) }.getOrNull())
            own = m?.get("ok") == true
            visible = m?.get("vis") as? Boolean
            android.util.Log.i("BookNext", base + "，自己画=" + (if (own) MiniJson.str(m?.get("paint")) else "失败") +
                "（原文${if (m?.get("found") == true) "找得到" else "找不到"}，${MiniJson.str(m?.get("how")) ?: MiniJson.str(m?.get("err")) ?: "-"}），屏幕内=$visible")
        } else {
            runCatching { evalInPage(TTS_CLEAR_JS) }
            android.util.Log.i("BookNext", base + "，位置=(${diag?.get("x")},${diag?.get("y")})，屏幕内=$visible")
        }
        if (!ttsFollowOn || visible == true) return@LaunchedEffect
        runCatching { nav.go(loc, animated = false) }
        delay(300)
        val again = runCatching { evalInPage(if (own) TTS_OWN_VISIBLE_JS else TTS_VISIBLE_JS) }.getOrNull()
        if (again != "true" && own) {
            val how = runCatching { evalInPage(TTS_SCROLL_JS) }.getOrNull()
            android.util.Log.i("BookNext", "听书高亮：Readium 没翻过去，用脚本翻到这一句（$how）")
        }
    }

    // 一次朗读自然读完：太长被截断的在本章接着读，否则翻到下一章接着读（打开阅读页之前就读完的那次不算）
    val ttsFin = ttsB?.finished
    val staleFinished = remember { ttsFin?.session }
    LaunchedEffect(ttsFin) {
        val f = ttsFin ?: return@LaunchedEffect
        if (f.session == staleFinished || !ttsFollowOn) return@LaunchedEffect
        val tag = TtsTags.parse(f.tag) ?: return@LaunchedEffect
        if (tag.fileKey != fileKey) return@LaunchedEffect
        if (tag.cut) { ttsPendingStart = tag; return@LaunchedEffect }
        val n = epubPublicationRef?.readingOrder?.size ?: return@LaunchedEffect
        if (tag.chapter + 1 >= n) {
            Toast.makeText(ctx, "全书读完了", Toast.LENGTH_SHORT).show()
            return@LaunchedEffect
        }
        ttsPendingStart = tag.copy(chapter = tag.chapter + 1, cut = false)
        goChapter(tag.chapter + 1)
    }
    LaunchedEffect(ttsPendingStart, curChapter) {
        val pending = ttsPendingStart ?: return@LaunchedEffect
        if (curChapter != pending.chapter) return@LaunchedEffect
        delay(800) // 等新的一章排好版，再取屏幕上的字
        if (ttsPendingStart != pending) return@LaunchedEffect
        ttsPendingStart = null
        startEpubTts(pending.fromHere)
    }

    val handlers = bridge?.selection
    // PDF 电子书形态才记原版页码（普通 EPUB 的段落编号不代表页码）
    val isReflow = bridge?.pdfSwitch?.reflow == true
    fun payloadOf(info: SelInfo) = SelectionPayload(
        text = info.text,
        locatorJson = com.booknext.app.ui.reader.Excerpts.tagLocator(info.locatorJson, chapterTitle, info.page.takeIf { isReflow }),
        chapter = chapterTitle,
        before = info.before, paragraph = info.paragraph,
    )
    fun clearSel() {
        sel = null
        epubNavigatorRef?.clearSelection()
    }
    fun onMenuAction(a: MenuAction, info: SelInfo) {
        when (a) {
            MenuAction.COPY -> {
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("BookNext", info.text))
                Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
                clearSel()
            }
            MenuAction.PARAGRAPH -> scope.launch(Dispatchers.Main) {
                // 菜单保持打开：选区变长后轮询会带着新位置重新弹出
                val ok = runCatching { evalInPage(SELECT_PARA_JS) }.getOrNull()
                if (ok != "true") Toast.makeText(ctx, "这里找不到完整的段落", Toast.LENGTH_SHORT).show()
            }
            MenuAction.TTS -> scope.launch(Dispatchers.Main) {
                val j = parseJsJson(runCatching { evalInPage(selCtxJs(TTS_MAX_CHARS)) }.getOrNull())
                val before = MiniJson.str(j?.get("before")) ?: info.before
                val after = MiniJson.str(j?.get("after")) ?: ""
                // 从选区所在的那一句开始往下读
                val head = before.substring(before.indexOfLast { it in "。！？!?.\n" } + 1)
                val text = (head + info.text + after).trim()
                if (ttsB != null) startEpubTts(fromHere = true, preset = text, presetCut = after.length >= TTS_MAX_CHARS)
                else handlers?.onAction?.invoke(a, payloadOf(info).copy(fromHere = text))
                clearSel()
            }
            MenuAction.BILINGUAL_RETRANSLATE -> scope.launch(Dispatchers.Main) {
                val raw = runCatching { evalInPage(BilingualReader.findParagraphJs()) }.getOrNull()
                val paragraph = BilingualReader.parseParagraph(raw)
                clearSel()
                if (paragraph == null) {
                    Toast.makeText(ctx, "这一段还没有译文，先切到对照或仅译文", Toast.LENGTH_SHORT).show()
                } else {
                    retranslateParagraph = paragraph
                }
            }
            else -> {
                handlers?.onAction?.invoke(a, payloadOf(info))
                clearSel()
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color(look.bg(sysDark)))) {
      // 正文不钻到状态栏 / 导航栏下面；开着边缘信息时上下各留一行小字的位置。长按菜单和正文用同一个坐标
      Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
          .padding(vertical = if (look.edgeInfo && (look.paged || vertical)) 22.dp else 0.dp)
          .onSizeChanged { areaSize = it }) {
        key(file.absolutePath) {
            EpubReaderWrapper(
                file = file,
                initialPage = initialPage,
                initialProgression = initialProgression,
                initialPrefs = prefs,
                touch = touch,
                vertical = vertical,
                onPosition = { ch, prog, total ->
                    curChapter = ch; chapterProg = prog; totalProg = total
                    com.booknext.app.ai.AiCorpus.position(ch, prog.toDouble())
                    onProgressChange(ch)
                    if (positionKey.isNotEmpty()) epubPositions(ctx).edit().putString(positionKey, "$ch:$prog").apply()
                    bridge?.onPercent?.invoke(total)
                },
                onTocEntries = { list ->
                    tocEntries = list
                    // 同一个文件里有好几个目录项时，取第一个当这一节的名字
                    com.booknext.app.ai.AiCorpus.setTitles(list.groupBy { it.index }.mapValues { e -> e.value.first().title })
                },
                onTotalPages = { totalPages = it },
                onChapterText = { ttsChapterText = it },
                onTextLongPress = onTextLongPress,
                onSelection = { info -> sel = info; if (info != null) tapped = null },
                onDecorationTap = { id, rect ->
                    val a = annsNow.value.firstOrNull { it.id == id }
                    // 点划线时轻点也会呼出工具栏：这里收起，只显示长按菜单
                    if (a != null) { sel = null; tapped = a to rect; uiVisible = false }
                },
                onReady = { navReady++ },
                onPageTurn = { pageTick++ },
                onFootnote = { footnote = it },
                modifier = Modifier.fillMaxSize(),
            )
        }
        // 长按菜单（只有这一个；WebView 自带的选字菜单已关掉）
        val night = look.isNight(sysDark)
        val cur = sel
        val tap = tapped
        if (handlers != null && (cur != null || tap != null)) {
            val r = cur?.rect ?: tap?.second
            val anchor = if (r != null) androidx.compose.ui.geometry.Rect(r.left, r.top, r.right, r.bottom)
            else androidx.compose.ui.geometry.Rect(areaSize.width / 2f, areaSize.height / 3f, areaSize.width / 2f, areaSize.height / 3f)
            val existing = tap?.first
            SelectionMenu(
                anchor = anchor,
                containerSize = areaSize,
                kind = existing?.let { MarkKind.of(it.type) } ?: menuKind,
                existing = existing,
                actions = run {
                    val visible = menuPrefs.visible
                    val bilingualExtra = if (bilingualUi.mode != BilingualMode.ORIGINAL && MenuAction.BILINGUAL_RETRANSLATE !in visible) {
                        listOf(MenuAction.BILINGUAL_RETRANSLATE)
                    } else emptyList()
                    val all = visible + bilingualExtra
                    if (existing != null) all.filter { it != MenuAction.PARAGRAPH && it != MenuAction.TTS }
                    else all
                },
                night = night,
                onKindChange = { k ->
                    if (existing != null) handlers.onRestyle(existing, k, HighlightStyles.colorOf(existing))
                    else { menuKind = k; menuPrefs.lastKind = k }
                    if (existing != null) tapped = existing.copy(type = k.key) to tap?.second
                },
                onColor = { st ->
                    if (existing != null) { handlers.onRestyle(existing, MarkKind.of(existing.type), st); tapped = null }
                    else if (cur != null) {
                        menuPrefs.lastColor = st
                        if (cur.locatorJson.isBlank()) Toast.makeText(ctx, "这段文字暂时不能划线，请重新选一下", Toast.LENGTH_SHORT).show()
                        else handlers.onMark(payloadOf(cur), menuKind, st)
                        clearSel()
                    }
                },
                onDelete = { if (existing != null) { handlers.onDelete(existing); tapped = null } },
                onAction = { a ->
                    if (cur != null) onMenuAction(a, cur)
                    else if (existing != null) {
                        val info = SelInfo(existing.selectedText, existing.locatorJson, tap?.second, "", "")
                        tapped = null
                        if (a == MenuAction.COPY || a == MenuAction.NOTE || a == MenuAction.TRANSLATE || a == MenuAction.AI || a == MenuAction.QUOTE)
                            handlers.onAction(a, payloadOf(info).copy(existing = existing))
                        if (a == MenuAction.COPY) {
                            // 复制已有的划线 / 想法：带上出处「——《书名》作者 · 章节」
                            val ex = com.booknext.app.ui.reader.Excerpts
                            val clip = ex.copyText(
                                existing.selectedText, existing.note, book?.title ?: title, book?.author ?: "",
                                ex.chapterOf(existing.locatorJson).ifBlank { chapterTitle },
                                page = if (isReflow) ex.pageOf(existing.locatorJson) else null,
                            )
                            val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("BookNext", clip))
                            Toast.makeText(ctx, "已复制（带出处）", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
            )
        }
      }
        if (look.edgeInfo && !uiVisible && (look.paged || vertical)) {
            EdgeInfo(chapterTitle, "${(totalProg * 100).toInt()}%", Color(look.fg(sysDark)).copy(alpha = 0.4f))
        }
        ReaderToolbarOverlay(
            state = ReaderToolbarState(
                title = title,
                currentPage = curChapter,
                totalPages = totalPages,
                darkMode = look.isNight(sysDark),
                fontSize = look.fontSize,
                tocEntries = tocEntries,
                bookmarks = bookmarks,
                isTtsPlaying = epubTtsPlaying,
                isTtsLoading = ttsLoading,
                showStatusBar = showStatusBar,
                showNavBar = showNavBar,
                showProgressBar = true,
                chapterTitle = chapterTitle,
                progressLine = progressLine,
                pageLabel = "节",
                bilingualMode = if (bilingual != null) bilingualUi.mode else null,
                bilingualEngine = bilingualUi.engine,
                bilingualEngineLabel = bilingualUi.engineLabel,
                bilingualStatus = bilingualUi.status,
                bilingualOnlineProviders = bilingualUi.onlineProviders,
                bilingualOnlineProviderId = bilingualUi.onlineProviderId,
                bilingualOfflineModels = bilingualUi.offlineModels,
                bilingualOfflineModelId = bilingualUi.offlineModelId,
                bilingualLocalModels = bilingualUi.localModels,
                bilingualLocalModelId = bilingualUi.localModelId,
                bilingualGeneralServices = bilingualUi.generalServices,
                bilingualGeneralServiceKey = bilingualUi.generalServiceKey,
                bilingualPrefetch = bilingualUi.prefetch,
                bilingualCacheCount = bilingualUi.cacheCount,
                bilingualUnusableCount = bilingualUi.unusableCount,
                // D6～D7：「译文外观」滑块操作的是当前翻译单元（段/句）各自独立的一套样式，
                // 按句时读写 sentenceFontScale 等字段，不会碰到按段的设置，互不影响。
                bilingualUnitMode = bilingualUi.unitMode,
                bilingualFontScale = if (bilingualUi.unitMode == BilingualUnitMode.SENTENCE) bilingualUi.sentenceFontScale else bilingualUi.fontScale,
                bilingualOpacity = if (bilingualUi.unitMode == BilingualUnitMode.SENTENCE) bilingualUi.sentenceOpacity else bilingualUi.opacity,
                bilingualFontFamily = if (bilingualUi.unitMode == BilingualUnitMode.SENTENCE) bilingualUi.sentenceFontFamily else bilingualUi.fontFamily,
                bilingualLineHeight = if (bilingualUi.unitMode == BilingualUnitMode.SENTENCE) bilingualUi.sentenceLineHeight else bilingualUi.lineHeight,
                bilingualColor = if (bilingualUi.unitMode == BilingualUnitMode.SENTENCE) bilingualUi.sentenceColor else bilingualUi.color,
            ),
            visible = uiVisible,
            onVisibleChange = { uiVisible = it },
            onBack = onBack,
            onDarkModeChange = onDarkModeChange,
            onFontSizeChange = onFontSizeChange,
            onBrightnessChange = onBrightnessChange,
            onOrientationChange = onOrientationChange,
            onPageChange = { goChapter(it) },
            onNoteJump = { a ->
                scope.launch(Dispatchers.Main) {
                    val loc = if (com.booknext.app.pdf.textlayer.PdfAnchor.isOriginal(a.locatorJson))
                        originalToLocator(a, pdfStarts, origSections[a.id])
                    else runCatching { Locator.fromJSON(org.json.JSONObject(a.locatorJson)) }.getOrNull()
                    if (loc != null) epubNavigatorRef?.go(loc, animated = false)
                    else Toast.makeText(ctx, "这条笔记没有记下位置", Toast.LENGTH_SHORT).show()
                }
            },
            onTtsStart = {
                epubTtsPlaying = true
                startEpubTts(fromHere = false)
            },
            onTtsStop = { epubTtsPlaying = false; ttsPendingStart = null; stopTts() },
            ttsState = ttsState,
            onTtsStateChange = onTtsStateChange,
            onOpenTtsSettings = onOpenTtsSettings,
            ttsNeuralState = ttsNeuralState,
            ttsUseNeural = ttsUseNeural,
            onTtsUseNeural = onTtsUseNeural,
            onDownloadTtsVoice = onDownloadTtsVoice,
            onDeleteTtsVoice = onDeleteTtsVoice,
            onSetCoverFromScreenshot = onSetCoverFromScreenshot,
            onTocJump = { goChapter(it) },
            onAddBookmark = { onAddBookmark(curChapter) },
            onSearch = { query, _ ->
                if (query.isNotBlank()) {
                    val variants = bridge?.searchVariants?.invoke(query) ?: listOf(query)
                    epubSearchQuery = query
                    epubSearchMatches = emptyList()
                    epubSearching = true
                    showEpubSearchResults = true
                    showEpubBackToResults = false
                    scope.launch {
                        val index = epubSearchIndex ?: epubPublicationRef?.let { buildEpubSearchIndex(it) }.orEmpty()
                        if (epubSearchIndex == null) epubSearchIndex = index
                        epubSearchMatches = index.mapNotNull { (chIdx, text) ->
                            if (variants.any { v -> text.contains(v, ignoreCase = true) }) chIdx to text else null
                        }
                        epubSearching = false
                    }
                }
            },
            onSearchRequest = { if (epubSearchMatches.isNotEmpty()) showEpubSearchResults = true },
            onReplaceAll = { _, _ -> Toast.makeText(ctx, "EPUB 不支持替换", Toast.LENGTH_SHORT).show() },
            book = book,
            sessions = sessions,
            coverUrl = coverUrl,
            onToggleFavorite = onToggleFavorite,
            currentVisualOptions = currentVisualOptions,
            onSaveVisualOptions = onSaveVisualOptions,
            onSaveSetting = onSaveSetting,
            onSetTranslateEngine = onSetTranslateEngine,
            onSetTranslateTargetLang = onSetTranslateTargetLang,
            onTranslateText = onTranslateText,
            onDictionaryLookup = onDictionaryLookup,
            onSetReaderBgColor = onSetReaderBgColor,
            readerBgColor = readerBgColor,
            onBilingualModeChange = { bilingual?.setMode(it) },
            onBilingualOnlineProviderChange = { bilingual?.selectOnlineProvider(it) ?: false },
            onBilingualOfflineModelChange = { bilingual?.selectOfflineModel(it) ?: false },
            onBilingualLocalModelChange = { bilingual?.selectLocalModel(it) ?: false },
            onBilingualGeneralServiceChange = { bilingual?.selectGeneralService(it) ?: false },
            // 修复：这行一直缺失，导致工具栏点“按段/按句”完全没有效果（默认空实现），
            // 一旦设置被保存成“按句”就永远切不回“按段”——不是故意这样设计的，是漏接了。
            onBilingualUnitModeChange = { bilingual?.setUnitMode(it) },
            onBilingualPrefetchChange = { bilingual?.setPrefetch(it) },
            onBilingualClearUnusable = { bilingual?.clearUnusable() },
            onBilingualClearChapterCache = {
                val chapter = epubPublicationRef?.readingOrder?.getOrNull(curChapter)?.href
                    ?.toString()?.substringBefore('#')?.substringAfterLast('/').orEmpty()
                bilingual?.clearChapterCache(chapter)
            },
            onBilingualTranslateCurrentPage = { translateCurrentPage() },
            onBilingualTranslateNextPage = { translateNextPage() },

            onBilingualFontScaleChange = {
                if (bilingualUi.unitMode == BilingualUnitMode.SENTENCE) bilingual?.setSentenceFontScale(it) else bilingual?.setFontScale(it)
            },
            onBilingualOpacityChange = {
                if (bilingualUi.unitMode == BilingualUnitMode.SENTENCE) bilingual?.setSentenceOpacity(it) else bilingual?.setOpacity(it)
            },
            onBilingualFontFamilyChange = {
                if (bilingualUi.unitMode == BilingualUnitMode.SENTENCE) bilingual?.setSentenceFontFamily(it) else bilingual?.setFontFamily(it)
            },
            onBilingualLineHeightChange = {
                if (bilingualUi.unitMode == BilingualUnitMode.SENTENCE) bilingual?.setSentenceLineHeight(it) else bilingual?.setLineHeight(it)
            },
            onBilingualColorChange = {
                if (bilingualUi.unitMode == BilingualUnitMode.SENTENCE) bilingual?.setSentenceColor(it) else bilingual?.setColor(it)
            },
            onBilingualExportCurrent = {
                bilingualExportScope.launch {
                    val currentTitle = tocEntries.lastOrNull { it.index <= curChapter }?.title
                        ?: chapterTitle ?: "章节"
                    val titles = epubPublicationRef?.readingOrder?.mapIndexedNotNull { index, link ->
                        tocEntries.lastOrNull { it.index <= index }?.title?.let { tocTitle ->
                            link.href.toString().substringBefore('#').substringAfterLast('/') to tocTitle
                        }
                    }?.toMap().orEmpty()
                    val order = epubPublicationRef?.readingOrder?.mapIndexedNotNull { index, link ->
                        link.href.toString().substringBefore('#').substringAfterLast('/').let { it to index }
                    }?.toMap().orEmpty()
                    val doc = bilingual?.exportChapter(
                        chapter = epubPublicationRef?.readingOrder?.getOrNull(curChapter)?.href
                            ?.toString()?.substringBefore('#')?.substringAfterLast('/').orEmpty(),
                        chapterIndex = curChapter,
                        chapterTitle = currentTitle,
                        bookTitle = book?.title ?: title,
                        author = book?.author.orEmpty(),
                        titles = titles,
                        chapterOrder = order,
                    )
                    if (doc == null || doc.rowCount == 0) {
                        Toast.makeText(ctx, "当前章节还没有已完成的译文", Toast.LENGTH_SHORT).show()
                    } else {
                        pendingBilingualExport = doc
                        bilingualExportLauncher.launch(doc.fileName)
                    }
                }
            },
            onBilingualExportAll = {
                bilingualExportScope.launch {
                    val titles = epubPublicationRef?.readingOrder?.mapIndexedNotNull { index, link ->
                        tocEntries.lastOrNull { it.index <= index }?.title?.let { tocTitle ->
                            link.href.toString().substringBefore('#').substringAfterLast('/') to tocTitle
                        }
                    }?.toMap().orEmpty()
                    val order = epubPublicationRef?.readingOrder?.mapIndexedNotNull { index, link ->
                        link.href.toString().substringBefore('#').substringAfterLast('/').let { it to index }
                    }?.toMap().orEmpty()
                    val doc = bilingual?.exportBook(
                        bookTitle = book?.title ?: title,
                        author = book?.author.orEmpty(),
                        titles = titles,
                        chapterOrder = order,
                    )
                    if (doc == null || doc.rowCount == 0) {
                        Toast.makeText(ctx, "这本书还没有已完成的译文", Toast.LENGTH_SHORT).show()
                    } else {
                        pendingBilingualExport = doc
                        bilingualExportLauncher.launch(doc.fileName)
                    }
                }
            },
        )
        // 搜索结果
        if (showEpubSearchResults) {
            val srBg = Color(look.bg(sysDark))
            val srFg = Color(look.fg(sysDark))
            val variants = bridge?.searchVariants?.invoke(epubSearchQuery) ?: listOf(epubSearchQuery)
            Surface(color = srBg, modifier = Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().statusBarsPadding()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("搜索：$epubSearchQuery", color = srFg, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (epubSearching) "搜索中…" else "${epubSearchMatches.size} 个章节",
                            color = srFg.copy(alpha = 0.6f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = { showEpubSearchResults = false }) { Text("关闭") }
                    }
                    HorizontalDivider()
                    if (!epubSearching && epubSearchMatches.isEmpty()) {
                        Text("没有找到（已同时搜索简体和繁体写法）", color = srFg.copy(alpha = 0.6f), modifier = Modifier.padding(24.dp))
                    }
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(epubSearchMatches) { (chIdx, text) ->
                            val v = variants.firstOrNull { text.contains(it, ignoreCase = true) } ?: epubSearchQuery
                            val pos = text.indexOf(v, ignoreCase = true).coerceAtLeast(0)
                            val snippet = text.substring((pos - 30).coerceAtLeast(0), (pos + v.length + 60).coerceAtMost(text.length))
                            Column(Modifier.fillMaxWidth().clickable {
                                epubPendingHighlight = v
                                showEpubSearchResults = false
                                showEpubBackToResults = true
                                goChapter(chIdx)
                            }.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                Text("第 ${chIdx + 1} 节", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                Text(buildEpubSpannable(snippet, v), style = MaterialTheme.typography.bodyMedium, color = srFg, maxLines = 3)
                            }
                            HorizontalDivider(color = srFg.copy(alpha = 0.1f))
                        }
                    }
                }
            }
        }
        if (showEpubBackToResults && !showEpubSearchResults) {
            FloatingActionButton(
                onClick = { showEpubBackToResults = false; showEpubSearchResults = true },
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = 120.dp),
            ) { Icon(Icons.Default.Search, "返回搜索结果") }
        }
        if (bilingualUi.switchingMode) {
            Box(
                Modifier.fillMaxSize().background(Color(look.bg(sysDark)).copy(alpha = 0.96f)),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text("正在切换到仅译文…", color = Color(look.fg(sysDark)))
                }
            }
        }
    }
    retranslateParagraph?.let { paragraph ->
        AlertDialog(
            onDismissRequest = { retranslateParagraph = null },
            title = { Text("换个引擎重翻") },
            text = {
                Column {
                    Text(
                        paragraph.text.take(180) + if (paragraph.text.length > 180) "…" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    TrEngine.entries.forEach { e ->
                        TextButton(
                            onClick = {
                                retranslateParagraph = null
                                bilingual?.retranslate(paragraph, e)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(e.chipLabel, modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Start)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { retranslateParagraph = null }) { Text("取消") } },
        )
    }
    footnote?.let { FootnoteSheet(it) { footnote = null } }
    imageBytes?.let { ImageViewer(it) { imageBytes = null } }
}

@Composable
private fun EpubReaderWrapper(
    file: File,
    initialPage: Int,
    initialProgression: Double?,
    initialPrefs: EpubPreferences,
    touch: EpubTouch,
    vertical: Boolean,
    onPosition: (chapter: Int, progression: Float, total: Float) -> Unit,
    onTocEntries: (List<TocEntry>) -> Unit,
    onTotalPages: (Int) -> Unit,
    onChapterText: (String) -> Unit,
    onTextLongPress: (String) -> Unit,
    onSelection: (SelInfo?) -> Unit,
    onDecorationTap: (String, android.graphics.RectF?) -> Unit,
    onReady: () -> Unit,
    onPageTurn: () -> Unit,
    onFootnote: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    if (error != null) {
        Box(modifier, contentAlignment = Alignment.Center) { Text(error!!, color = MaterialTheme.colorScheme.error) }
        return
    }
    var containerId by remember { mutableIntStateOf(0) }
    DisposableEffect(file) {
        onDispose {
            val fm = activity.supportFragmentManager
            val f = if (containerId != 0) fm.findFragmentById(containerId) else null
            if (f != null && !fm.isDestroyed) {
                runCatching { fm.beginTransaction().remove(f).commitNowAllowingStateLoss() }
            }
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            val container = object : FrameLayout(ctx) {
                var downX = 0f
                var downY = 0f
                var downTime = 0L
                var lastTapTime = 0L
                var pendingSingle: Runnable? = null
                override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                    if (event.action == android.view.MotionEvent.ACTION_DOWN) {
                        downX = event.x; downY = event.y; downTime = event.eventTime
                        touch.onDown()
                    }
                    if (event.action == android.view.MotionEvent.ACTION_UP) {
                        val w = width.toFloat()
                        val h = height.toFloat()
                        val dx = event.x - downX
                        val dy = event.y - downY
                        val dt = event.eventTime - downTime
                        val nav = epubNavigatorRef
                        val isTap = kotlin.math.abs(dx) < 12f && kotlin.math.abs(dy) < 12f && dt < 300L
                        if (isTap) android.util.Log.i("BookNext", "轻点 x=${event.x.toInt()} y=${event.y.toInt()} 宽=${w.toInt()} 高=${h.toInt()} 有划线=${touch.hasMarks}")
                        if (touch.paged && !touch.scroll && downY < h * 0.25f && dy > h * 0.12f && kotlin.math.abs(dx) < w * 0.1f) {
                            // 正文顶部往下拉：加 / 取消书签
                            touch.onBookmark()
                        } else if (touch.paged && !touch.scroll && touch.oneHand && !isTap && dy > h * 0.15f && kotlin.math.abs(dx) < w * 0.15f) {
                            nav?.goBackward(animated = touch.animated)
                        } else if (isTap) {
                            val wv = currentWebView(this)
                            val hit = wv?.hitTestResult
                            val ex = event.x; val ey = event.y; val et = event.eventTime
                            val doTap: () -> Unit = {
                                val navNow = epubNavigatorRef
                                if (touch.oneHand) {
                                    // 单手：单击下一页，双击呼出菜单
                                    val p = pendingSingle
                                    if (p != null && et - lastTapTime < 280L) {
                                        handler.removeCallbacks(p); pendingSingle = null; touch.onToggle()
                                    } else {
                                        val r = Runnable { pendingSingle = null; epubNavigatorRef?.goForward(animated = touch.animated) }
                                        pendingSingle = r; handler.postDelayed(r, 280L)
                                    }
                                    lastTapTime = et
                                } else if (touch.paged && !touch.scroll && navNow != null) {
                                    val first = if (touch.tb) ey < h * 0.3f else ex < w * 0.3f
                                    val last = if (touch.tb) ey > h * 0.7f else ex > w * 0.7f
                                    // 竖排从右往左：左边是下一页
                                    val back = if (touch.rtl && !touch.tb) last else first
                                    val fwd = if (touch.rtl && !touch.tb) first else last
                                    when {
                                        back -> navNow.goBackward(animated = touch.animated)
                                        fwd -> navNow.goForward(animated = touch.animated)
                                        else -> touch.onToggle()
                                    }
                                } else if (ex >= w * 0.25f && ex <= w * 0.75f) {
                                    touch.onToggle()
                                }
                            }
                            if (hit != null && (hit.type == WebView.HitTestResult.IMAGE_TYPE || hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) && !hit.extra.isNullOrBlank()) {
                                touch.onImage(hit.extra!!)
                            } else if (touch.hasMarks && wv != null) {
                                // 先看点的是不是已有的划线（是就弹长按菜单，不翻页）
                                val cl = IntArray(2); getLocationOnScreen(cl)
                                val wl = IntArray(2); wv.getLocationOnScreen(wl)
                                val dpr = wv.resources.displayMetrics.density
                                val cx = (ex + cl[0] - wl[0]) / dpr
                                val cy = (ey + cl[1] - wl[1]) / dpr
                                android.util.Log.i("BookNext", "点划线判断：容器=${cl[0]},${cl[1]} 网页=${wl[0]},${wl[1]} dpr=$dpr → $cx,$cy")
                                wv.evaluateJavascript(markHitJs(cx, cy)) { raw ->
                                    val j = parseJsJson(raw)
                                    val id = MiniJson.str(j?.get("id"))
                                    if (id == null) {
                                        android.util.Log.i("BookNext", "点划线判断：没点中 " + (MiniJson.str(j?.get("dbg")) ?: raw))
                                        doTap()
                                    }
                                    else {
                                        fun n(k: String) = (j?.get(k) as? Number)?.toFloat() ?: 0f
                                        val ox = wl[0] - cl[0]; val oy = wl[1] - cl[1]
                                        touch.onMarkTap(id, android.graphics.RectF(n("l") + ox, n("t") + oy, n("r") + ox, n("b") + oy))
                                    }
                                }
                            } else doTap()
                        }
                    }
                    return super.dispatchTouchEvent(event)
                }
            }.apply { id = android.view.View.generateViewId(); containerId = id }
            scope.launch {
                try {
                    openEpubPublication(scope, activity, file, container, initialPrefs, initialPage, initialProgression, vertical, onPosition,
                        onTocEntries, onTotalPages, onChapterText, onTextLongPress, onSelection, onDecorationTap, onReady, onPageTurn, onFootnote) { error = it }
                } catch (e: Exception) {
                    error = "加载失败：${e.message}"
                }
            }
            container
        },
    )
}

private suspend fun openEpubPublication(
    scope: CoroutineScope,
    activity: FragmentActivity,
    file: File,
    container: FrameLayout,
    prefs: EpubPreferences,
    initialPage: Int,
    initialProgression: Double?,
    vertical: Boolean,
    onPosition: (Int, Float, Float) -> Unit,
    onTocEntries: (List<TocEntry>) -> Unit,
    onTotalPages: (Int) -> Unit,
    onChapterText: (String) -> Unit,
    onTextLongPress: (String) -> Unit,
    onSelection: (SelInfo?) -> Unit,
    onDecorationTap: (String, android.graphics.RectF?) -> Unit,
    onReady: () -> Unit,
    onPageTurn: () -> Unit,
    onFootnote: (String) -> Unit,
    onError: (String) -> Unit,
) {
    val httpClient = org.readium.r2.shared.util.http.DefaultHttpClient()
    val assetRetriever = org.readium.r2.shared.util.asset.AssetRetriever(contentResolver = activity.contentResolver, httpClient = httpClient)
    val publicationOpener = org.readium.r2.streamer.PublicationOpener(
        publicationParser = org.readium.r2.streamer.parser.DefaultPublicationParser(
            context = activity, httpClient = httpClient, assetRetriever = assetRetriever, pdfFactory = null,
        )
    )
    val asset = assetRetriever.retrieve(file, org.readium.r2.shared.util.format.FormatHints()).fold(
        onSuccess = { it }, onFailure = { err -> onError("文件读取失败：${err.message}"); return })
    val publication = publicationOpener.open(asset = asset.withEpubCompatibility().withBilingualAnchors(), allowUserInteraction = false).fold(
        onSuccess = { it }, onFailure = { err -> onError("EPUB 解析失败：${err.message}"); return })
    epubPublicationRef = publication
    epubSearchIndex = null
    epubContainerRef = container

    val locator: Locator? = publication.readingOrder.getOrNull(initialPage)?.let { link ->
        Locator(href = org.readium.r2.shared.util.Url(link.href.toString())!!, mediaType = link.mediaType ?: MediaType.EPUB,
            locations = Locator.Locations(progression = initialProgression?.coerceIn(0.0, 1.0)))
    }
    fun flattenToc(links: List<org.readium.r2.shared.publication.Link>): List<TocEntry> {
        val result = mutableListOf<TocEntry>()
        for (link in links) {
            val t = link.title?.toString()?.trim()?.takeIf { it.isNotBlank() }
            if (t != null) {
                val href = link.href.toString().split('#')[0]
                val idx = publication.readingOrder.indexOfFirst { it.href.toString().split('#')[0] == href }.coerceAtLeast(0)
                result.add(TocEntry(title = t, index = idx))
            }
            result.addAll(flattenToc(link.children))
        }
        return result
    }
    withContext(Dispatchers.Main) {
        onTocEntries(flattenToc(publication.tableOfContents))
        onTotalPages(publication.readingOrder.size)
    }

    fun inject() {
        container.postDelayed({
            fun all(v: android.view.View, out: MutableList<WebView>) {
                if (v is WebView) out += v else if (v is android.view.ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out)
            }
            val list = ArrayList<WebView>(); all(container, list)
            list.forEach { it.evaluateJavascript(typographyJs(vertical, prefs.scroll == true), null) }
            // 第 4 轮 C0（只在测试版）：新打开的一章也按双语小样的选择加 / 不加译文；再把划线位置记进日志
            if (com.booknext.app.BuildConfig.DEBUG) {
                applyBilingualProbe(list, BilingualProbe.state.value)
                scope.launch(Dispatchers.Main) { delay(1200); logMarks("打开或翻页后") }
            }
        }, 250)
    }

    val navigatorFactory = EpubNavigatorFactory(publication = publication)
    val fragmentFactory = navigatorFactory.createFragmentFactory(
        initialLocator = locator,
        initialPreferences = prefs,
        listener = object : EpubNavigatorFragment.Listener {
            override fun onExternalLinkActivated(url: org.readium.r2.shared.util.AbsoluteUrl) {}
            override fun shouldFollowInternalLink(
                link: org.readium.r2.shared.publication.Link,
                context: org.readium.r2.navigator.HyperlinkNavigator.LinkContext?,
            ): Boolean {
                // 注释链接：半屏卡片显示内容，不跳走
                if (context is org.readium.r2.navigator.HyperlinkNavigator.FootnoteContext) {
                    onFootnote(context.noteContent)
                    return false
                }
                return true
            }
        },
        configuration = EpubNavigatorFragment.Configuration(
            selectionActionModeCallback = NoSystemMenu,
            decorationTemplates = decorationTemplates(),
        ),
        paginationListener = object : EpubNavigatorFragment.PaginationListener {
            override fun onPageChanged(pageIndex: Int, totalPages: Int, locator: Locator) {
                val chapterIndex = publication.readingOrder.indexOfFirst { it.href.toString() == locator.href.toString() }.coerceAtLeast(0)
                val prog = (locator.locations.progression ?: 0.0).toFloat()
                // 刚打开时 Readium 有时还没算出全书进度（为 0），先按「第几章 + 章内进度」估一个
                val tp = (locator.locations.totalProgression ?: 0.0).toFloat()
                val total = if (tp <= 0f && (chapterIndex > 0 || prog > 0f))
                    (chapterIndex + prog) / publication.readingOrder.size.coerceAtLeast(1) else tp
                onPosition(chapterIndex, prog, total)
                onPageTurn()
                inject()
                val hq = epubPendingHighlight
                if (hq.isNotEmpty()) {
                    epubPendingHighlight = ""
                    scope.launch(Dispatchers.Main) {
                        delay(300)
                        val wv = currentWebView(container) ?: return@launch
                        val q = hq.replace("\\", "\\\\").replace("'", "\\'")
                        wv.evaluateJavascript(
                            "(function(){var q='" + q + "';var walk=document.createTreeWalker(document.body,4,null,false);while(walk.nextNode()){var n=walk.currentNode;var i=n.nodeValue.toLowerCase().indexOf(q.toLowerCase());if(i>=0){var r=document.createRange();r.setStart(n,i);r.setEnd(n,i+q.length);var m=document.createElement('mark');r.surroundContents(m);m.scrollIntoView({block:'center'});break;}}})();",
                            null,
                        )
                    }
                }
                scope.launch(Dispatchers.IO) {
                    val link = publication.readingOrder.getOrNull(chapterIndex) ?: return@launch
                    val bytes = publication.get(link)?.read()?.getOrNull() ?: return@launch
                    val text = bytes.toString(Charsets.UTF_8).replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                    if (text.length > 10) withContext(Dispatchers.Main) { onChapterText(text.take(3000)) }
                }
            }
            override fun onPageLoaded() {
                // 新 WebView 的 DOM 会丢掉 data-bn-* 属性；页面每次加载完都通知外层重新注入。
                onReady()
                inject()
            }
        },
    )

    withContext(Dispatchers.Main) {
        activity.supportFragmentManager.fragmentFactory = fragmentFactory
        activity.supportFragmentManager.beginTransaction().setReorderingAllowed(true)
            .replace(container.id, EpubNavigatorFragment::class.java, Bundle()).commitAllowingStateLoss()
        activity.supportFragmentManager.executePendingTransactions()
        epubNavigatorRef = activity.supportFragmentManager.findFragmentById(container.id) as? EpubNavigatorFragment
        // 点已有的划线：弹出同一个长按菜单（当前颜色带勾、可删除）
        epubNavigatorRef?.addDecorationListener("highlights", object : DecorableNavigator.Listener {
            override fun onDecorationActivated(event: DecorableNavigator.OnActivatedEvent): Boolean {
                onDecorationTap(event.decoration.id, event.rect)
                return true
            }
        })
        onReady()
        // 后台建搜索索引（也用来估算本章剩余时间）
        scope.launch(Dispatchers.IO) {
            val index = buildEpubSearchIndex(publication)
            epubSearchIndex = index
            // 同一份文字交给「AI 读书」（问这本书 / 章节工具）：只在内存里，离开阅读页就清掉
            com.booknext.app.ai.AiCorpus.publish(epubCorpusKey.ifEmpty { file.absolutePath }, index.map { (i, text) ->
                com.booknext.app.ai.BookChapter(i, "", text, publication.readingOrder.getOrNull(i)?.href?.toString().orEmpty())
            })
        }
        // 轮询选中的文字：选区稳定后取位置（Readium 的 Locator，划线要用）、前文和所在段落，弹出长按菜单
        val pollHandler = android.os.Handler(android.os.Looper.getMainLooper())
        var lastSel = ""
        var attached = false
        var seq = 0
        val poll = object : Runnable {
            override fun run() {
                // 离开阅读页（View 被拿掉）后停止轮询
                if (container.isAttachedToWindow) attached = true else if (attached) return
                currentWebView(container)?.evaluateJavascript("(function(){return window.getSelection().toString();})()") { raw ->
                    val text = (MiniJson.parseOrNull(raw ?: "") as? String) ?: ""
                    if (text != lastSel) {
                        lastSel = text
                        val my = ++seq
                        if (text.isBlank()) onSelection(null)
                        else {
                            onTextLongPress(text)
                            scope.launch(Dispatchers.Main) {
                                delay(250)
                                if (my != seq) return@launch
                                val nav = epubNavigatorRef ?: return@launch
                                val selection = runCatching { nav.currentSelection() }.getOrNull()
                                val j = parseJsJson(runCatching { evalInPage(selCtxJs(0)) }.getOrNull())
                                if (my != seq) return@launch
                                // 位置（rect）和长按菜单用的是同一个坐标：相对阅读区（就是 container）。「容器=x,y」是它在屏幕上的左上角，
                                // 测试脚本加上它才是屏幕坐标。run 56 时这里没记容器位置（脚本当 0，点高了约 117 像素）；
                                // run 58 改加正文网页的位置（网页=…，比容器又低了约 117 像素的留白），又点低了。两个都记下来，脚本用容器
                                val cl = IntArray(2).also { a -> runCatching { container.getLocationOnScreen(a) } }
                                val wl = IntArray(2).also { a -> runCatching { currentWebView(container)?.getLocationOnScreen(a) } }
                                android.util.Log.i("BookNext", "选中文字：${text.trim().length} 字，位置=${selection?.rect}，容器=${cl[0]},${cl[1]}，网页=${wl[0]},${wl[1]}，有定位=${selection != null}，段落 ${(MiniJson.str(j?.get("para")) ?: "").length} 字，前文 ${(MiniJson.str(j?.get("before")) ?: "").length} 字" +
                                    (if (com.booknext.app.BuildConfig.DEBUG) "，含译文=${BilingualProbe.containsTranslation(text)}" +
                                        "，段落含译文=${BilingualProbe.containsTranslation(MiniJson.str(j?.get("para")))}" +
                                        "，前文含译文=${BilingualProbe.containsTranslation(MiniJson.str(j?.get("before")))}" +
                                        "，定位前后文含译文=${BilingualProbe.containsTranslation(selection?.locator?.text?.before) || BilingualProbe.containsTranslation(selection?.locator?.text?.after)}" +
                                        "，定位原文含译文=${BilingualProbe.containsTranslation(selection?.locator?.text?.highlight)}" +
                                        "，内容=「${text.trim().take(20)}」，双语=${BilingualProbe.state.value.key}" else ""))
                                onSelection(SelInfo(
                                    text = text.trim(),
                                    locatorJson = selection?.locator?.toJSON()?.toString() ?: "",
                                    rect = selection?.rect,
                                    before = MiniJson.str(j?.get("before")) ?: "",
                                    paragraph = MiniJson.str(j?.get("para")) ?: "",
                                    page = (j?.get("pg") as? Number)?.toInt()?.takeIf { it > 0 },
                                ))
                            }
                        }
                    }
                }
                pollHandler.postDelayed(this, 350)
            }
        }
        pollHandler.postDelayed(poll, 600)
    }
}
