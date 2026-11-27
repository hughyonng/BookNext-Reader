package com.booknext.app.ui.reader.epub

import com.booknext.app.ai.MiniJson
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 第 4 轮 C0：双语对照的技术小样（只在测试版出现，正式版看不到）。
 *
 * 用不联网的假译文给当前章节的每一段加「译文」，比较两种做法对划线、选区、听书、阅读位置、搜索的影响：
 * - 候选一 [Mode.ATTR]：段落加 data-bn-tr 属性，样式 `::after{content:attr(data-bn-tr)}` 把译文显示在段后。
 *   伪元素不进 textContent / 选区 / Range.toString，Readium 和 App 的脚本都看不到它。
 * - 候选二 [Mode.NODE]：段后插入独立节点 `<div class="bn-tr">`（不可选）。App 自己的脚本用 [BN_TXT_FN] 排除它；
 *   Readium 自己的划线定位（在 body.textContent 里找原文）不改，用来观察会不会被带偏。
 *
 * 假译文的格式见 [fakeTranslation]：「〔译〕BNTR 第 N 段 · 原文 M 字 · …」。不用原文片段，
 * 因为真实译文不会重复原文，重复了会在正文里多出一处一模一样的文字，测出来的问题是假的；
 * 「〔译〕」和 ASCII 的「BNTR」用来在日志、选区、搜索里一眼认出读没读到译文（adb 只能输英文，搜索用 BNTR）。
 */
object BilingualProbe {
    enum class Mode(val key: String, val label: String) {
        OFF("off", "不加译文"),
        ATTR("attr", "候选一：属性+样式"),
        NODE("node", "候选二：插入节点");

        companion object {
            fun of(key: String?): Mode = entries.firstOrNull { it.key == key } ?: OFF
        }
    }

    /** 当前小样的选择：只在内存里（测试用，重开 App 回到关） */
    data class State(val mode: Mode = Mode.OFF, val onlyTranslation: Boolean = false) {
        /** 网页里记的「已经应用到哪种状态」，同一状态翻页时不重复改网页 */
        val key: String get() = mode.key + "|" + (if (onlyTranslation && mode != Mode.OFF) "1" else "0")
    }

    val state = MutableStateFlow(State())

    /** 每次真的改了网页就加一，阅读页据此重画划线（Readium 画框时还没有译文，位置会偏） */
    val applied = MutableStateFlow(0)

    const val MARK = "〔译〕"
    const val ASCII_MARK = "BNTR"

    /** 要加译文的块级元素；只取最里层（里面不再套这些元素的那一个） */
    const val BLOCK_SELECTOR = "p,h1,h2,h3,h4,h5,h6,li,blockquote,dd,dt,figcaption"

    /** 和网页脚本里同一条规则：去掉多余空白后的原文长度 */
    fun collapsedLength(original: String): Int = original.replace(Regex("[\\s\\u00A0]+"), " ").trim().length

    /** 第 [index] 段（从 0 起）的假译文；原文是空白时返回 null（这段不加译文） */
    fun fakeTranslation(index: Int, original: String): String? {
        require(index >= 0) { "段落序号不能是负数：$index" }
        val len = collapsedLength(original)
        if (len == 0) return null
        return "$MARK$ASCII_MARK 第 ${index + 1} 段 · 原文 $len 字 · 双语对照测试用假译文"
    }

    /** 一段文字里有没有混进译文（日志、选区、听书用） */
    fun containsTranslation(text: String?): Boolean = text != null && (text.contains(MARK) || text.contains(ASCII_MARK))

    /** 选区 / 段落文字去掉候选二插入的译文节点；网页里没有译文节点时和 Range.toString() 完全一样 */
    const val BN_TXT_FN =
        "function bnTxt(r){try{if(!document.querySelector('.bn-tr'))return r.toString();var f=r.cloneContents();" +
            "var xs=f.querySelectorAll('.bn-tr');for(var i=0;i<xs.length;i++)xs[i].remove();return f.textContent;}catch(e){return r.toString();}}"

    /** 文字节点在不在候选二的译文节点里（听书找句子时跳过） */
    const val BN_SKIP_FN =
        "function bnSkip(n){var p=n.parentNode;while(p&&p!==document.body){if(p.classList&&p.classList.contains('bn-tr'))return true;p=p.parentNode;}return false;}"

    /** 两种候选共用的样式：译文略小、淡一点、不可选；「仅译文」时原文隐藏 */
    const val CSS =
        "[data-bn-tr]::after{content:attr(data-bn-tr);display:block;margin-top:.3em;font-size:.88em;line-height:1.5;" +
            "opacity:.72;text-indent:0;font-style:normal;font-weight:normal;-webkit-user-select:none;user-select:none;}" +
            ".bn-tr{display:block;margin:.2em 0 .8em;font-size:.88em;line-height:1.5;opacity:.72;text-indent:0;" +
            "-webkit-user-select:none;user-select:none;}" +
            "html.bn-only [data-bn-tr]{font-size:0 !important;}" +
            "html.bn-only [data-bn-tr]::after{font-size:var(--bn-fs) !important;opacity:1;}" +
            "html.bn-only [data-bn-src]{display:none !important;}" +
            "html.bn-only .bn-tr{font-size:1em;opacity:1;}"

    /**
     * 把网页改成 [s] 的样子（先清掉以前加的，再按模式加），并保持屏幕上第一段原文不动。
     * 网页里已经是这个状态时什么都不做（返回 skip），所以每次翻页都调用也没关系。
     * 返回 JSON：mode、only、n（加了几段）、removed、ms（用时）、before / after（改前 / 改后屏幕上第一段原文的开头）、
     * same（是不是同一段）、moved（怎么恢复位置的）、page、cross（跨两段选区里有没有混进译文）。
     */
    fun applyJs(s: State): String {
        val mode = MiniJson.quote(s.mode.key)
        val only = s.onlyTranslation && s.mode != Mode.OFF
        return """
(function(mode,only,key,sel,mark,am,css){try{var d=document;if(!d.body)return JSON.stringify({err:'no body'});
if(window.__bnProbeKey===key||(key==='off|0'&&!window.__bnProbeKey&&!d.querySelector('.bn-tr,[data-bn-tr]'))){window.__bnProbeKey=key;return JSON.stringify({skip:1});}
var t0=(window.performance?performance.now():Date.now());
$BN_TXT_FN
function leaf(el){return !el.querySelector(sel);}
function vis(el){var r=el.getBoundingClientRect();return r.width>0&&r.height>0&&r.right>0&&r.left<innerWidth&&r.bottom>0&&r.top<innerHeight;}
function first(){var bl=d.querySelectorAll(sel);for(var i=0;i<bl.length;i++){var el=bl[i];if(!leaf(el)||el.closest('aside'))continue;
 if((el.textContent||'').trim()&&vis(el))return el;}return null;}
function head(el){return el?(el.textContent||'').replace(/[\s\u00A0]+/g,' ').trim().slice(0,30):'';}
var anchor=first();var before=head(anchor);
var removed=0;var xs=d.querySelectorAll('.bn-tr');for(var i=0;i<xs.length;i++){xs[i].remove();removed++;}
var ys=d.querySelectorAll('[data-bn-tr]');for(var j=0;j<ys.length;j++){ys[j].removeAttribute('data-bn-tr');ys[j].style.removeProperty('--bn-fs');removed++;}
var zs=d.querySelectorAll('[data-bn-src]');for(var k=0;k<zs.length;k++)zs[k].removeAttribute('data-bn-src');
d.documentElement.classList.remove('bn-only');
var st=d.getElementById('bn-tr-style');if(!st){st=d.createElement('style');st.id='bn-tr-style';(d.head||d.documentElement).appendChild(st);}st.textContent=css;
var n=0;var firstTwo=[];
if(mode!=='off'){var bl=d.querySelectorAll(sel);
 for(var b=0;b<bl.length;b++){var el=bl[b];if(!leaf(el)||el.closest('aside'))continue;var cs=getComputedStyle(el);if(cs.display==='none'||cs.visibility==='hidden')continue;
  var len=(el.textContent||'').replace(/[\s\u00A0]+/g,' ').trim().length;if(!len)continue;
  var tr=mark+am+' 第 '+(n+1)+' 段 · 原文 '+len+' 字 · 双语对照测试用假译文';
  if(mode==='attr'){el.style.setProperty('--bn-fs',cs.fontSize);el.setAttribute('data-bn-tr',tr);}
  else{var x=d.createElement('div');x.className='bn-tr';x.setAttribute('data-bn-tr-node','1');x.setAttribute('aria-hidden','true');x.textContent=tr;
   el.setAttribute('data-bn-src','1');el.parentNode.insertBefore(x,el.nextSibling);}
  if(firstTwo.length<2)firstTwo.push(el);n++;}
 if(only)d.documentElement.classList.add('bn-only');}
window.__bnProbeKey=key;
var moved='none';var changed=n>0||removed>0;
if(changed&&anchor&&anchor.isConnected&&!(only&&mode==='node')){var wm=getComputedStyle(d.body).writingMode||'';
 if(wm.indexOf('vertical')===0)moved='vertical';
 else{var se=d.scrollingElement;var q=anchor.getBoundingClientRect();
  if(se.scrollWidth>innerWidth+2){se.scrollLeft=Math.floor((se.scrollLeft+q.left+1)/innerWidth)*innerWidth;moved='paged';}
  else{se.scrollTop=se.scrollTop+q.top-8;moved='scroll';}}}
var after=head(first());
var cross=null;
if(firstTwo.length===2){try{var r=d.createRange();r.setStart(firstTwo[0],0);r.setEnd(firstTwo[1],firstTwo[1].childNodes.length);
 var s=window.getSelection();s.removeAllRanges();s.addRange(r);var st2=s.toString();s.removeAllRanges();
 var has=function(t){return t.indexOf(mark)>=0||t.indexOf(am)>=0;};
 cross={sel:has(st2),range:has(r.toString()),clean:has(bnTxt(r)),body:has(d.body.textContent||'')};}catch(e){cross={err:''+e};}}
var ms=Math.round((window.performance?performance.now():Date.now())-t0);
return JSON.stringify({mode:mode,only:only,n:n,removed:removed,ms:ms,before:before,after:after,same:before===after,moved:moved,
 page:location.pathname.split('/').pop(),cross:cross});}catch(e){return JSON.stringify({err:''+e});}})(""" +
            mode + "," + only + "," + MiniJson.quote(s.key) + "," + MiniJson.quote(BLOCK_SELECTOR) + "," +
            MiniJson.quote(MARK) + "," + MiniJson.quote(ASCII_MARK) + "," + MiniJson.quote(CSS) + ")"
    }

    /**
     * 划线核对（只在测试版写日志）：Readium 的 highlights 组里每一条划线在正文里对应的文字、
     * 画出来的框和这段文字的位置差多少像素、在不在屏幕上。用来判断加 / 去译文后划线有没有跑偏。
     */
    const val MARKS_DIAG_JS = """
(function(){try{$BN_TXT_FN
var R=window.readium;var g=R&&R.getDecorations?R.getDecorations('highlights'):null;if(!g||!g.items)return JSON.stringify({n:-1});
var c=document.querySelector('[data-group="highlights"]');var bx=[];
if(c){var es=c.querySelectorAll('*');for(var i=0;i<es.length;i++){var q=es[i].getBoundingClientRect();if(q.width>0&&q.height>0)bx.push(q);}}
var out=[];for(var k=0;k<g.items.length;k++){var it=g.items[k];var t=null,dmin=null,vis=null;
 if(it.range){t=bnTxt(it.range).replace(/\s+/g,' ').trim().slice(0,24);var rs=it.range.getClientRects();var q0=rs.length?rs[0]:null;
  if(q0){vis=q0.right>0&&q0.left<innerWidth&&q0.bottom>0&&q0.top<innerHeight;
   for(var b=0;b<bx.length;b++){var dd=Math.abs(bx[b].left-q0.left)+Math.abs(bx[b].top-q0.top);if(dmin===null||dd<dmin)dmin=dd;}}}
 out.push({id:it.decoration.id,t:t,d:dmin===null?null:Math.round(dmin),vis:vis});}
return JSON.stringify({n:out.length,boxes:bx.length,items:out.slice(0,10),page:location.pathname.split('/').pop(),key:window.__bnProbeKey||'off|0'});
}catch(e){return JSON.stringify({err:''+e});}})()
"""

    /** 把 [applyJs] 的结果写成一行日志（测试脚本按「双语小样：」找） */
    fun describe(result: Map<String, Any?>?): String? {
        if (result == null) return "双语小样：脚本没返回结果"
        if (result["skip"] != null) return null
        MiniJson.str(result["err"])?.let { return "双语小样：出错 $it" }
        val cross = MiniJson.obj(result["cross"])
        val crossText = if (cross == null) "无" else
            "选区含译文=${cross["sel"]} 范围含译文=${cross["range"]} 去译文后含=${cross["clean"]} 正文textContent含=${cross["body"]}"
        return "双语小样：模式=${MiniJson.str(result["mode"])} 仅译文=${result["only"]} 段落=${num(result["n"])} 清掉=${num(result["removed"])} " +
            "用时=${num(result["ms"])}ms 网页=${MiniJson.str(result["page"])} 恢复位置=${MiniJson.str(result["moved"])} " +
            "同段=${result["same"]} 前=「${MiniJson.str(result["before"]).orEmpty()}」 后=「${MiniJson.str(result["after"]).orEmpty()}」 跨段：$crossText"
    }

    /** 把 [MARKS_DIAG_JS] 的结果写成一行日志 */
    fun describeMarks(moment: String, result: Map<String, Any?>?): String {
        if (result == null) return "划线核对（$moment）：脚本没返回结果"
        MiniJson.str(result["err"])?.let { return "划线核对（$moment）：出错 $it" }
        val items = MiniJson.arr(result["items"]).orEmpty().mapNotNull { MiniJson.obj(it) }
        val parts = items.joinToString("；") { "${MiniJson.str(it["id"])}「${MiniJson.str(it["t"]) ?: "-"}」偏差=${it["d"]?.let { v -> num(v) } ?: "-"} 屏幕内=${it["vis"]}" }
        return "划线核对（$moment）：双语=${MiniJson.str(result["key"])} 条数=${num(result["n"])} 框=${num(result["boxes"])} " +
            "网页=${MiniJson.str(result["page"])} $parts"
    }

    private fun num(v: Any?): String = (v as? Number)?.toLong()?.toString() ?: v?.toString() ?: "-"
}
