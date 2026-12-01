package com.booknext.app.ui.reader.epub

/**
 * D6～D7 重新设计（阶段四，渲染层改造第一步）：把锚点写进资源字节本身。
 *
 * 这是整套新架构最关键的一步：以前段落「身份」是运行时扫描 DOM 现算的（`querySelectorAll`
 * 当次扫描的第几个），现在改成在资源进入 Readium 解析之前，先用这个函数把锚点写进
 * HTML/XHTML 的字节内容里（以 `data-bn-anchor` 属性的形式）。往后不管翻页多少次、WebView
 * 重建多少次、退出重进多少次，Readium 解析出来的都是同一份已经带锚点的字节，网页侧只需要
 * 读这个属性，不用再猜（这是设计文档第四节「渲染层改造」的落地）。
 *
 * 段锚点的编号规则和 [BilingualReader.parseChapterParagraphs] 保持同一套口径——按文档顺序
 * 给每个块级标签分配序号（遇到块级标签就计数，不只是「叶子」），只有判定为「叶子」（不含
 * 块级子节点、不在 aside 里）的那些才真正拿到 `data-bn-anchor`。两处独立实现但遵循同一套
 * 计数规则，靠 [BilingualAnchorWriterTest] 里的一致性测试守住两边不会跑偏——没有做成单一
 * 共享实现，是刻意的：`parseChapterParagraphs` 是生产环境在用的既有函数（下一章预翻功能
 * 依赖它），这一版不去动它，改为用测试守住两者的序号必须一致。
 *
 * 句锚点的注入支持段落里含有行内标签（`<em>`、`<a>`、`<img>`、`<br>` 等）和 HTML 实体
 * （`&amp;` 之类），而且当行内标签真的跨在两句之间时（标签的开始在上一句里、结束在下一句
 * 里），不再整段退回段级——而是把这个标签在跨越的每一句里拆成独立的同名标签（开头那句补
 * 闭合，结尾那句补重开，中间那句两头都补），效果上等价于「跨句标签在每句里各自是完整的
 * 一对」。拆分只在「安全」时发生：
 * - 标签原来的开/闭标记字节如果恰好落在某一句自己的原始字节范围内，直接保留，不去动它；
 * - 只有当某一句缺了这个标签该有的开始或结束时，才补一个合成的开/闭标记（开用捕获到的原始
 *   开标签文本，保留属性；闭直接拼 `</标签名>`）；
 * - 多个跨句标签同时跨同一个边界时（比如嵌套的 `<b><i>…</i></b>`），补开按原始开标签位置
 *   升序（外层先开），补闭按降序（内层先闭），和正常标签嵌套顺序完全一致，不会产出交叉闭合
 *   的非法 XHTML；
 * - 跨句标签如果在这一段结尾处没有真正找到闭合标签（EOF 强制闭合，说明源 HTML 本身就没写
 *   完整），不去猜它该在哪里补闭合——整段放弃句级注入，退回段级（段锚点依然生效）。这是
 *   唯一的放弃场景，真实 EPUB 内容里很少见。
 */
object BilingualAnchorWriter {

    /** [paragraphAnchors] 本次写入的段锚点数量；[sentenceEligibleParagraphs] 其中额外拿到句锚点的段数。 */
    data class Result(val html: String, val paragraphAnchors: Int, val sentenceEligibleParagraphs: Int)

    private val BLOCK_TAGS = setOf("p", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote", "dd", "dt", "figcaption")
    private val TAG = Regex("""(?s)<!--.*?-->|<![^>]*>|</?\s*([A-Za-z][A-Za-z0-9:_-]*)(?:\s[^>]*)?/?>""")

    private class Frame(
        val tag: String,
        val index: Int,
        val aside: Boolean,
        val openTagRange: IntRange,
        val contentStart: Int,
        var hasBlockChild: Boolean = false,
    )

    private class Edit(val openTagRange: IntRange, val contentRange: IntRange, val blockIndex: Int)

    /** 给 [html] 的每个叶子块级段落写入 `data-bn-anchor`；[resourcePath] 不能包含 '#'。 */
    fun inject(resourcePath: String, html: String): Result {
        require('#' !in resourcePath) { "resourcePath 不能包含 '#'：$resourcePath" }

        val stack = ArrayDeque<Frame>()
        val edits = mutableListOf<Edit>()
        var allIndex = 0
        var asideDepth = 0

        for (m in TAG.findAll(html)) {
            val raw = m.value
            if (raw.startsWith("<!--") || raw.startsWith("<!")) continue
            val name = (m.groups[1]?.value ?: "").substringAfterLast(':').lowercase()
            val closing = raw.startsWith("</")
            val selfClosing = raw.endsWith("/>")
            if (name == "br") continue
            if (name == "aside") {
                if (closing) asideDepth = (asideDepth - 1).coerceAtLeast(0) else if (!selfClosing) asideDepth++
                continue
            }
            if (name !in BLOCK_TAGS) continue
            if (closing) {
                val at = stack.indexOfLast { it.tag == name }
                if (at >= 0) {
                    while (stack.size > at) {
                        val frame = stack.removeLast()
                        if (!frame.aside && !frame.hasBlockChild) {
                            edits += Edit(frame.openTagRange, frame.contentStart until m.range.first, frame.index)
                        }
                    }
                }
            } else {
                stack.lastOrNull()?.hasBlockChild = true
                val frame = Frame(name, allIndex++, asideDepth > 0, m.range, m.range.last + 1)
                stack.addLast(frame)
                if (selfClosing) {
                    // 自闭合块级标签没有正文，和 parseChapterParagraphs 一样不生成锚点
                    stack.removeLast()
                }
            }
        }
        // EOF 时仍有未闭合的标签：按文档末尾强制闭合，和 parseChapterParagraphs 的容错行为一致，
        // 保证两边对「这份 HTML 一共有几段」的计数永远相同。
        while (stack.isNotEmpty()) {
            val frame = stack.removeLast()
            if (!frame.aside && !frame.hasBlockChild) {
                edits += Edit(frame.openTagRange, frame.contentStart until html.length, frame.index)
            }
        }

        if (edits.isEmpty()) return Result(html, 0, 0)
        edits.sortBy { it.openTagRange.first }

        val sb = StringBuilder()
        var cursor = 0
        var sentenceEligible = 0
        for (edit in edits) {
            sb.append(html, cursor, edit.openTagRange.first)
            val openTag = html.substring(edit.openTagRange.first, edit.openTagRange.last + 1)
            sb.append(injectAttribute(openTag, BilingualAnchor.paragraph(resourcePath, edit.blockIndex)))
            cursor = edit.openTagRange.last + 1
            if (edit.contentRange.first > cursor) {
                sb.append(html, cursor, edit.contentRange.first)
                cursor = edit.contentRange.first
            }
            val rawInner = html.substring(edit.contentRange.first, edit.contentRange.last + 1)
            val wrapped = tryInjectSentenceSpans(resourcePath, edit.blockIndex, rawInner)
            if (wrapped != null) {
                sentenceEligible++
                sb.append(wrapped)
            } else {
                sb.append(rawInner)
            }
            cursor = edit.contentRange.last + 1
        }
        sb.append(html, cursor, html.length)
        return Result(sb.toString(), edits.size, sentenceEligible)
    }

    /** 往一个开始标签里插入属性；插在 `>` 或 `/>` 之前。 */
    private fun injectAttribute(openTag: String, anchor: String): String {
        val attr = " data-bn-anchor=\"" + escapeAttr(anchor) + "\""
        return if (openTag.endsWith("/>")) {
            openTag.dropLast(2) + attr + "/>"
        } else {
            openTag.dropLast(1) + attr + ">"
        }
    }

    private fun escapeAttr(s: String): String = s.replace("&", "&amp;").replace("\"", "&quot;")

    // ── 以下是句级注入的核心：一句一句算出原始字节范围，跨句标签按句拆分 ──────────

    /** 一句在「剥标签后的纯文本」和「原始字节」两套坐标系里各自的范围（闭区间）。 */
    private class SentenceSpan(val strippedRange: IntRange, val rawRange: IntRange)

    /** 一对配对好的行内标签：开标签文本（保留属性，补开时原样复用）+ 开/闭标签各自的原始字节范围。
     * [closeIsReal] 为 false 表示闭合是本函数在 EOF 强制补上的，源 HTML 里并没有真正的闭合标签——
     * 这种标签如果恰好跨句，不去猜它该在哪里真正闭合，直接整段放弃句注入（见 [tryInjectSentenceSpans]）。
     */
    private class PairedTag(
        val name: String,
        val openText: String,
        val openRange: IntRange,
        val closeRange: IntRange,
        val closeIsReal: Boolean,
    )

    /**
     * 把一段「叶子块级标签」的原始字节注入句级 `<span data-bn-anchor="…">`；如果判定不安全
     * （见下方对跨句标签的处理与 EOF 兜底说明），整段放弃，返回 null——调用方原样保留内容
     * （段锚点仍然生效，只是这一段在句模式下退回只显示段级结果）。
     *
     * 切不出多句（标题、引文落款等没有句末标点的整段）时，不再放弃——把整段原文当作唯一
     * 一句，照样生成一个句锚点。这样句模式下这类段落也能收到翻译、正常显示，不会像之前那样
     * 因为"分不出句"就连锚点都没有、对句级逻辑完全不可见。
     */
    private fun tryInjectSentenceSpans(resourcePath: String, blockIndex: Int, rawInner: String): String? {
        val map = stripTagsKeepingOffsets(rawInner)
        val sentences = BilingualSentence.split(map.text)
        if (sentences.isEmpty()) return null

        val spans = ArrayList<SentenceSpan>(sentences.size)
        var pos = 0
        for (sentence in sentences) {
            val idx = map.text.indexOf(sentence, pos)
            if (idx < 0) return null // 保底：剥标签后的文本里找不到就整体放弃，不留半成品
            spans += SentenceSpan(idx..(idx + sentence.length - 1), map.rawRangeFor(idx, idx + sentence.length))
            pos = idx + sentence.length
        }

        val pairedTags = pairedTagsWithText(rawInner)

        fun isSafeAgainstAllSentences(tag: PairedTag): Boolean {
            val tagRange = tag.openRange.first..tag.closeRange.last
            for (span in spans) {
                val r = span.rawRange
                val noOverlap = tagRange.last < r.first || r.last < tagRange.first
                val tagContainsSentence = tagRange.first <= r.first && r.last <= tagRange.last
                val sentenceContainsTag = r.first <= tagRange.first && tagRange.last <= r.last
                if (!noOverlap && !tagContainsSentence && !sentenceContainsTag) return false
            }
            return true
        }

        val crossingTags = pairedTags.filter { !isSafeAgainstAllSentences(it) }
        // 跨句标签如果闭合是 EOF 强制补的（源 HTML 本身没写完整闭合标签），不去猜测该在哪一句
        // 真正闭合——整段放弃句注入，这是唯一的保守放弃场景，真实 EPUB 内容里很少见。
        if (crossingTags.any { !it.closeIsReal }) return null

        // 每个跨句标签对应它跨越的句子下标列表（按句子顺序，必然连续，因为标签内容在原文里连续）。
        data class Resolved(val tag: PairedTag, val overlapSentenceIndices: List<Int>)
        val resolvedList = ArrayList<Resolved>(crossingTags.size)
        for (tag in crossingTags) {
            val contentRawStart = tag.openRange.last + 1
            val contentRawEnd = tag.closeRange.first - 1
            if (contentRawStart > contentRawEnd) return null // 标签没有正文（如 <em></em>）却仍判定跨句，保底放弃
            val strippedStart = map.strippedIndexAtOrAfter(contentRawStart) ?: return null
            val strippedEnd = map.strippedIndexBefore(contentRawEnd + 1) ?: return null
            if (strippedStart > strippedEnd) return null
            val overlapIdx = spans.indices.filter { i ->
                val s = spans[i].strippedRange
                maxOf(s.first, strippedStart) <= minOf(s.last, strippedEnd)
            }
            if (overlapIdx.isEmpty()) return null
            resolvedList += Resolved(tag, overlapIdx)
        }

        // leadingReopen[i]：句 i 开头要补开的标签列表（升序＝外层先开，和原始嵌套顺序一致）。
        // trailingClose[i]：句 i 结尾要补闭的标签列表（降序＝内层先闭，和正常标签收尾顺序一致）。
        // gapExcisions：句子之间的间隔区里，属于跨句标签原始开/闭标记、现已被合成版本取代的字节范围，
        //   拷贝间隔区时要把这些字节挖掉（不然会和合成的开/闭标记重复）。
        val leadingReopen = HashMap<Int, MutableList<PairedTag>>()
        val trailingClose = HashMap<Int, MutableList<PairedTag>>()
        val gapExcisions = ArrayList<IntRange>()

        for (resolved in resolvedList) {
            val tag = resolved.tag
            val first = resolved.overlapSentenceIndices.first()
            val last = resolved.overlapSentenceIndices.last()
            for (i in resolved.overlapSentenceIndices) {
                val r = spans[i].rawRange
                val openNaturallyHere = tag.openRange.first >= r.first && tag.openRange.last <= r.last
                val closeNaturallyHere = tag.closeRange.first >= r.first && tag.closeRange.last <= r.last
                if (!(i == first && openNaturallyHere)) {
                    leadingReopen.getOrPut(i) { mutableListOf() } += tag
                }
                if (!(i == last && closeNaturallyHere)) {
                    trailingClose.getOrPut(i) { mutableListOf() } += tag
                }
            }
            val openInAnySpan = spans.any { tag.openRange.first >= it.rawRange.first && tag.openRange.last <= it.rawRange.last }
            if (!openInAnySpan) gapExcisions += tag.openRange
            val closeInAnySpan = spans.any { tag.closeRange.first >= it.rawRange.first && tag.closeRange.last <= it.rawRange.last }
            if (!closeInAnySpan) gapExcisions += tag.closeRange
        }
        leadingReopen.values.forEach { it.sortBy { tag -> tag.openRange.first } }
        trailingClose.values.forEach { it.sortByDescending { tag -> tag.openRange.first } }

        fun copyWithExcisions(start: Int, endExclusive: Int): String {
            if (start >= endExclusive) return ""
            val relevant = gapExcisions.filter { it.first >= start && it.last < endExclusive }.sortedBy { it.first }
            val sb = StringBuilder()
            var cur = start
            for (ex in relevant) {
                sb.append(rawInner, cur, ex.first)
                cur = ex.last + 1
            }
            sb.append(rawInner, cur, endExclusive)
            return sb.toString()
        }

        val sb = StringBuilder()
        var cursor = 0
        for ((i, span) in spans.withIndex()) {
            val r = span.rawRange
            if (r.first > cursor) sb.append(copyWithExcisions(cursor, r.first))
            cursor = r.first
            val anchor = BilingualAnchor.sentence(resourcePath, blockIndex, i)
            sb.append("<span data-bn-anchor=\"").append(escapeAttr(anchor)).append("\">")
            leadingReopen[i]?.forEach { sb.append(it.openText) }
            sb.append(rawInner, r.first, r.last + 1)
            trailingClose[i]?.forEach { sb.append("</").append(it.name).append(">") }
            sb.append("</span>")
            cursor = r.last + 1
        }
        sb.append(copyWithExcisions(cursor, rawInner.length))
        return sb.toString()
    }

    /**
     * 把 [rawInner] 里的行内标签按名字配对（同名堆栈，允许嵌套），返回每一对的开标签原始文本
     * （保留属性，补开时原样复用）和开/闭各自的原始字节范围。EOF 时仍未闭合的标签，闭合范围
     * 用一个不占字节的占位区间表示，并标记 [PairedTag.closeIsReal] 为 false——调用方据此在这种
     * 标签恰好跨句时整段放弃，不去猜测真正的闭合位置。
     */
    private fun pairedTagsWithText(rawInner: String): List<PairedTag> {
        data class Open(val name: String, val text: String, val range: IntRange)
        val stack = ArrayDeque<Open>()
        val result = mutableListOf<PairedTag>()
        for (m in TAG.findAll(rawInner)) {
            val raw = m.value
            if (raw.startsWith("<!--") || raw.startsWith("<!")) continue
            val name = (m.groups[1]?.value ?: "").substringAfterLast(':').lowercase()
            val closing = raw.startsWith("</")
            val selfClosing = raw.endsWith("/>")
            if (closing) {
                val at = stack.indexOfLast { it.name == name }
                if (at >= 0) {
                    while (stack.size > at) {
                        val open = stack.removeLast()
                        result += PairedTag(name, open.text, open.range, m.range, true)
                    }
                }
                // 找不到匹配的开标签：孤立的闭标签，忽略——不计入任何安全检查的范围
            } else if (selfClosing) {
                result += PairedTag(name, raw, m.range, m.range, true)
            } else {
                stack.addLast(Open(name, raw, m.range))
            }
        }
        // EOF 时仍有未闭合的开标签：闭合范围用占位区间（长度为 0，位于字符串末尾之后），
        // 标记 closeIsReal=false，提醒调用方这不是真正的闭合位置。
        while (stack.isNotEmpty()) {
            val open = stack.removeLast()
            result += PairedTag(open.name, open.text, open.range, rawInner.length..(rawInner.length - 1), false)
        }
        return result
    }

    /** [text] 是剥掉标签后的纯文本；[rawStart]/[rawEndExclusive] 分别是 [text] 每个字符在
     * 原始 rawInner 里对应的起止字节位置（一般宽度为1；给 `<br>` 补的合成空格宽度为0，
     * 因为它在原文里不占字节）。 */
    private class StrippedTextMap(val text: String, private val rawStart: IntArray, private val rawEndExclusive: IntArray) {
        /** 把 [text] 的 [start,end) 范围换算成 rawInner 里的闭区间 first..last。 */
        fun rawRangeFor(start: Int, end: Int): IntRange = rawStart[start]..(rawEndExclusive[end - 1] - 1)

        /** 第一个原始字节位置 >= [rawPos] 的剥标签文本下标；找不到返回 null。 */
        fun strippedIndexAtOrAfter(rawPos: Int): Int? {
            for (j in rawStart.indices) if (rawStart[j] >= rawPos) return j
            return null
        }

        /** 最后一个「结束字节位置 <= [rawPosExclusive]」的剥标签文本下标；找不到返回 null。 */
        fun strippedIndexBefore(rawPosExclusive: Int): Int? {
            var best: Int? = null
            for (j in rawEndExclusive.indices) {
                if (rawEndExclusive[j] <= rawPosExclusive) best = j else break
            }
            return best
        }
    }

    /**
     * 把 [rawInner] 里的标签都剥掉，只留下纯文本字符（HTML 实体按原始写法保留，不解码——
     * 分句逻辑只关心标点字符，实体内容不影响分句，也不需要为了分句而解码再编码回去）用于
     * 分句；`<br>` 额外补一个合成空格，防止换行前后的词被连成一个词（比如诗歌每行结尾没有
     * 标点时，"Line one<br>continues" 不该被读成一个词 "Line onecontinues"）。
     * 剥出来的每个字符都记着自己在 rawInner 里的原始位置，分完句之后要把句子边界换算回去。
     */
    private fun stripTagsKeepingOffsets(rawInner: String): StrippedTextMap {
        val sb = StringBuilder()
        val starts = ArrayList<Int>()
        val ends = ArrayList<Int>()
        fun appendLiteral(from: Int, toExclusive: Int) {
            for (i in from until toExclusive) {
                sb.append(rawInner[i])
                starts.add(i)
                ends.add(i + 1)
            }
        }
        var cursor = 0
        for (m in TAG.findAll(rawInner)) {
            if (m.range.first > cursor) appendLiteral(cursor, m.range.first)
            if (m.value.startsWith("<!--") || m.value.startsWith("<!")) {
                cursor = m.range.last + 1
                continue
            }
            val name = (m.groups[1]?.value ?: "").substringAfterLast(':').lowercase()
            if (name == "br") {
                sb.append(' ')
                starts.add(m.range.last + 1)
                ends.add(m.range.last + 1)
            }
            cursor = m.range.last + 1
        }
        if (cursor < rawInner.length) appendLiteral(cursor, rawInner.length)
        return StrippedTextMap(sb.toString(), starts.toIntArray(), ends.toIntArray())
    }
}
