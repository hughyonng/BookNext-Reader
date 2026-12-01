package com.booknext.app.ui.reader.epub

import com.booknext.app.ai.MiniJson

/**
 * D6～D7 重新设计（阶段四）：句级双语的采集/应用脚本和数据结构，和段级（[BilingualReader] 里的
 * collectJs/applyJs）完全独立——两套显示通道永不互相顶替（设计原则第 3 条）。
 *
 * 和段级的关键区别：
 * - 段级靠运行时扫描 DOM 现算 data-bn-key；句级靠 [BilingualAnchorWriter] 在打开书籍前已经写
 *   进资源字节里的 data-bn-anchor，网页侧只读不算，身份天然稳定。
 * - 段级的译文属性是 data-bn-tr；句级用完全独立的属性 data-bn-str，CSS 选择器和样式变量
 *   （bn-c2-style vs bn-c1-style）也各自一套，避免两条通道互相覆盖、互相顶替。
 * - 只有「锚点格式是句锚点（#N.M）」的 `<span>` 才参与句级采集/应用；带 data-bn-anchor 但没有
 *   句级子 span 的段落（通常是因为含行内标签/实体，[BilingualAnchorWriter] 主动跳过了句注入）
 *   在句模式下不会出现在采集结果里，自然不会被句级逻辑处理——这正是设计稿「含行内标签的段落
 *   退回段级显示」的落地方式，不需要额外的判断代码，是采集逻辑本身的自然结果。
 */
data class BilingualSentenceUnit(val key: String, val text: String)

data class BilingualSentenceParagraph(
    val key: String,
    val text: String,
    val sentences: List<BilingualSentenceUnit>,
)

data class BilingualSentencePage(val page: String, val paragraphs: List<BilingualSentenceParagraph>)

data class BilingualSentencePages(val page: String, val view: String, val current: List<BilingualSentenceParagraph>, val next: List<BilingualSentenceParagraph>)

object BilingualSentenceReader {
    /** 和 [BilingualReader.MAX_AHEAD] 保持一致的可见窗口（这里以「段」为单位数，不是句）。 */
    const val MAX_AHEAD = 24

    private fun sentenceCss(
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
        // D6~D7：选择器都加上 html.bn-unit-sentence 范围限定，和段级的 html:not(.bn-unit-sentence)
        // 互斥——避免切换翻译单元后两套译文同屏出现（根因见 BilingualReader.css() 同一处注释）。
        // 译文显示改成 display:block（跟段级一致：一句原文、换行、一句译文），不再用 inline
        // 首尾相连——这是本轮按用户反馈修正的排版问题，不是切句逻辑本身的改动。
        return "html.bn-unit-sentence [data-bn-str]::after{content:attr(data-bn-str);display:block;margin-top:.3em;" +
            "font-size:calc(1em * $scale);line-height:$leading;opacity:$alpha;font-family:$family;color:$color;" +
            "text-indent:0;font-style:normal;font-weight:normal;-webkit-user-select:none;user-select:none;}" +
            "html.bn-only.bn-unit-sentence [data-bn-anchor]:not([data-bn-str]){font-size:0!important;}" +
            "html.bn-only.bn-unit-sentence [data-bn-str]{font-size:0!important;}" +
            "html.bn-only.bn-unit-sentence [data-bn-str]::after{font-size:var(--bn-fs)!important;opacity:1;display:block;}"
    }

    /** 采集可见区+后面约 [MAX_AHEAD] 段落里，已经带句级锚点的段落及其句子列表。 */
    fun collectJs(): String = """
(function(){try{
var d=document,all=d.querySelectorAll('[data-bn-anchor]'),paras={},order=[],first=-1;
function isSentence(a){return /#\d+\.\d+$/.test(a);}
function isParagraphAnchor(a){return /#\d+$/.test(a)&&!isSentence(a);}
for(var i=0;i<all.length;i++){
 var el=all[i],anchor=el.getAttribute('data-bn-anchor')||'';
 if(!isSentence(anchor))continue;
 if(el.closest('aside'))continue;
 var text=(el.textContent||'').replace(/[\s\u00A0]+/g,' ').trim();if(!text)continue;
 var cs=getComputedStyle(el);if(cs.display==='none'||cs.visibility==='hidden')continue;
 var parentEl=el.parentElement;while(parentEl&&!isParagraphAnchor(parentEl.getAttribute('data-bn-anchor')||'')){parentEl=parentEl.parentElement;}if(!parentEl)continue;var pAnchor=parentEl.getAttribute('data-bn-anchor')||'';
 if(!paras[pAnchor]){paras[pAnchor]={key:pAnchor,text:(parentEl.textContent||'').replace(/[\s\u00A0]+/g,' ').trim(),sentences:[]};order.push(pAnchor);}
 paras[pAnchor].sentences.push({key:anchor,text:text});
 if(first<0){var r=el.getBoundingClientRect();if(r.bottom>0&&r.top<innerHeight&&r.right>0&&r.left<innerWidth)first=order.length-1;}
}
if(first<0)first=0;
var page=(location.pathname.split('/').pop()||'chapter.xhtml');
var out=order.slice(first,first+$MAX_AHEAD).map(function(k){return paras[k];});
return JSON.stringify({page:page,paragraphs:out});
}catch(e){return JSON.stringify({page:'',paragraphs:[],error:''+e});}})()
"""

    /**
     * 采集当前屏 + 下一屏（翻页模式下一页，滚动模式下一屏）的句级段落，供「下一页预翻」用。
     * 和段级的 [BilingualReader.collectPagesJs] 结构照抄（current/next 两个桶 + 横竖屏判断），
     * 但按句锚点分类、再按父段锚点分组——因为句级的身份来自锚点而不是现场扫描序号，这一步
     * 不需要像段级那样用 `data-bn-key` 临时写回元素属性。
     */
    fun collectPagesJs(): String = """
(function(){try{
var d=document,W=innerWidth,H=innerHeight,se=d.scrollingElement||d.documentElement;
var horizontal=!!se&&se.scrollWidth>W+2;
var all=d.querySelectorAll('[data-bn-anchor]');
function isSentence(a){return /#\d+\.\d+$/.test(a);}
function isParagraphAnchor(a){return /#\d+$/.test(a)&&!isSentence(a);}
function hit(r,x0,y0,x1,y1){return r.right>x0&&r.left<x1&&r.bottom>y0&&r.top<y1;}
var page=(location.pathname.split('/').pop()||'chapter.xhtml');
var curParas={},curOrder=[],nextParas={},nextOrder=[],view='';
for(var i=0;i<all.length;i++){
 var el=all[i],anchor=el.getAttribute('data-bn-anchor')||'';
 if(!isSentence(anchor))continue;
 if(el.closest('aside'))continue;
 var text=(el.textContent||'').replace(/[\s\u00A0]+/g,' ').trim();if(!text)continue;
 var cs=getComputedStyle(el);if(cs.display==='none'||cs.visibility==='hidden')continue;
 var parentEl=el.parentElement;while(parentEl&&!isParagraphAnchor(parentEl.getAttribute('data-bn-anchor')||'')){parentEl=parentEl.parentElement;}if(!parentEl)continue;var pAnchor=parentEl.getAttribute('data-bn-anchor')||'';
 var r=el.getBoundingClientRect();
 var inCur=hit(r,0,0,W,H);
 var inNext=horizontal?(hit(r,W,0,W*2,H)||hit(r,-W,0,0,H)):hit(r,0,H,W,H*2);
 if(inCur){
  if(!curParas[pAnchor]){curParas[pAnchor]={key:pAnchor,text:(parentEl.textContent||'').replace(/[\s\u00A0]+/g,' ').trim(),sentences:[]};curOrder.push(pAnchor);}
  curParas[pAnchor].sentences.push({key:anchor,text:text});
  if(!view)view=pAnchor;
 } else if(inNext){
  if(!nextParas[pAnchor]){nextParas[pAnchor]={key:pAnchor,text:(parentEl.textContent||'').replace(/[\s\u00A0]+/g,' ').trim(),sentences:[]};nextOrder.push(pAnchor);}
  nextParas[pAnchor].sentences.push({key:anchor,text:text});
 }
}
var current=curOrder.map(function(k){return curParas[k];});
var next=nextOrder.filter(function(k){return !curParas[k];}).map(function(k){return nextParas[k];});
if(!view&&next.length)view=next[0].key;
return JSON.stringify({page:page,view:view||(page+'#0'),current:current,next:next});
}catch(e){return JSON.stringify({page:'',view:'',current:[],next:[],error:''+e});}})()
"""

    /**
     * 把句级译文应用到网页：只认 `data-bn-anchor` 是句锚点格式（`#N.M`）的元素，写
     * `data-bn-str` 属性；和段级的 [BilingualReader.applyJs] 用的是完全独立的属性/样式/滚动
     * 锚点逻辑（结构照抄，但一个字段都不共用）。
     */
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
        val css = sentenceCss(fontScale, opacity, fontFamily, lineHeight, color)
        return """
(function(mode,data){try{
var d=document;
// 这是句级的应用函数：每次运行都把"翻译单元=按句"标志打上，让句级 CSS 范围生效、段级范围失效。
d.documentElement.classList.add('bn-unit-sentence');
if(!document.getElementById('bn-c2-style')){var s=d.createElement('style');s.id='bn-c2-style';(d.head||d.documentElement).appendChild(s);}
document.getElementById('bn-c2-style').textContent=${MiniJson.quote(css)};
function isSentence(a){return /#\d+\.\d+$/.test(a);}
function first(){var xs=d.querySelectorAll('[data-bn-anchor]');for(var i=0;i<xs.length;i++){var el=xs[i];if(!isSentence(el.getAttribute('data-bn-anchor')||''))continue;if(el.closest('aside'))continue;var r=el.getBoundingClientRect();if(r.bottom>0&&r.top<innerHeight&&r.right>0&&r.left<innerWidth&&(el.textContent||'').trim())return el;}return null;}
var anchor=first();var old=anchor?anchor.getBoundingClientRect():null;var beforeKey=anchor?(anchor.getAttribute('data-bn-anchor')||''):'';var n=0;
d.documentElement.classList.remove('bn-only');
var xs=d.querySelectorAll('[data-bn-anchor]');
for(var i=0;i<xs.length;i++){var el=xs[i],key=el.getAttribute('data-bn-anchor')||'';if(!isSentence(key))continue;var tr=data[key];if(mode!=='original'&&tr){var cs=getComputedStyle(el);el.style.setProperty('--bn-fs',cs.fontSize);el.setAttribute('data-bn-str',tr);void el.offsetHeight;n++;}else{el.removeAttribute('data-bn-str');el.style.removeProperty('--bn-fs');}}
if(mode==='only')d.documentElement.classList.add('bn-only');else d.documentElement.classList.remove('bn-only');
void (document.body&&document.body.offsetHeight);
var moved=false;
if(anchor&&old&&anchor.isConnected){var now=anchor.getBoundingClientRect();var se=d.scrollingElement||d.documentElement;
 var dx=now.left-old.left,dy=now.top-old.top;
 if(Math.abs(dx)>.5){se.scrollLeft+=dx;moved=true;}
 if(Math.abs(dy)>.5){se.scrollTop+=dy;moved=true;}}
var after=first();var afterKey=after?(after.getAttribute('data-bn-anchor')||''):'';
if(beforeKey&&afterKey!==beforeKey){
 var target=null,xs2=d.querySelectorAll('[data-bn-anchor]');
 for(var j=0;j<xs2.length;j++){if(xs2[j].getAttribute('data-bn-anchor')===beforeKey){target=xs2[j];break;}}
 if(target&&target.isConnected){target.scrollIntoView({block:'start',inline:'nearest'});moved=true;after=first();afterKey=after?(after.getAttribute('data-bn-anchor')||''):'';}
}
return JSON.stringify({page:(location.pathname.split('/').pop()||'chapter.xhtml'),href:location.href,keyed:d.querySelectorAll('[data-bn-anchor]').length,withTr:d.querySelectorAll('[data-bn-str]').length,shown:n,mid:mode,moved:moved,before:beforeKey,after:afterKey,same:beforeKey===afterKey});
}catch(e){return JSON.stringify({error:''+e});}})(${MiniJson.quote(mode.key)},$data)
"""
    }

    /** 排版或 WebView 重新加载后，核对句级译文属性是否真的还挂在当前 DOM 上。 */
    fun countAppliedJs(): String =
        "(function(){return document.querySelectorAll('[data-bn-str]').length;})()"

    /** 解析 [collectJs] 的返回值（evaluateJavascript 返回的是 JSON 字符串字面量）。 */
    fun parseCollected(raw: String?): BilingualSentencePage? {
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
            val sentencesArr = MiniJson.arr(o["sentences"]).orEmpty()
            val sentences = sentencesArr.mapNotNull { sv ->
                val so = MiniJson.obj(sv) ?: return@mapNotNull null
                val sKey = MiniJson.str(so["key"]).orEmpty()
                val sText = MiniJson.str(so["text"]).orEmpty()
                if (sKey.isBlank() || sText.isBlank()) null else BilingualSentenceUnit(sKey, sText)
            }
            if (key.isBlank() || body.isBlank() || sentences.isEmpty()) null
            else BilingualSentenceParagraph(key, body, sentences)
        }
        return if (page.isBlank()) null else BilingualSentencePage(page, items)
    }

    /** 解析 [collectPagesJs] 的返回值，当前页/下一页分成两个列表（供「下一页预翻」用）。 */
    fun parseCollectedPages(raw: String?): BilingualSentencePages? {
        if (raw.isNullOrBlank() || raw == "null") return null
        val value = MiniJson.parseOrNull(raw)
        val text = value as? String ?: raw
        val obj = MiniJson.obj(MiniJson.parseOrNull(text)) ?: return null
        val page = MiniJson.str(obj["page"]).orEmpty()
        val view = MiniJson.str(obj["view"]).orEmpty()
        fun items(name: String): List<BilingualSentenceParagraph> =
            MiniJson.arr(obj[name]).orEmpty().mapNotNull { v ->
                val o = MiniJson.obj(v) ?: return@mapNotNull null
                val key = MiniJson.str(o["key"]).orEmpty()
                val body = MiniJson.str(o["text"]).orEmpty()
                val sentences = MiniJson.arr(o["sentences"]).orEmpty().mapNotNull { sv ->
                    val so = MiniJson.obj(sv) ?: return@mapNotNull null
                    val sKey = MiniJson.str(so["key"]).orEmpty()
                    val sText = MiniJson.str(so["text"]).orEmpty()
                    if (sKey.isBlank() || sText.isBlank()) null else BilingualSentenceUnit(sKey, sText)
                }
                if (key.isBlank() || body.isBlank() || sentences.isEmpty()) null
                else BilingualSentenceParagraph(key, body, sentences)
            }
        return if (page.isBlank()) null else BilingualSentencePages(page, view, items("current"), items("next"))
    }
}
