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
 * 句锚点目前只在「这一段的原始字节里，没有任何行内标签、也没有任何 HTML 实体」时才注入——
 * 这种情况下分句结果在原始文本里的字符位置可以直接按子串查找定位，安全地插入
 * `<span data-bn-anchor="…">`。如果一段里有 `<em>`、`<a>` 之类的行内标签，或者有 `&amp;`
 * 之类的实体，这一版暂时不注入句锚点——那一段在句模式下会退回只显示段级结果。这是刻意的、
 * 有记录的范围限制（不是 bug），后续可以扩展成支持行内标签的版本，不会改变现在已经写入的
 * 段锚点格式。
 */
object BilingualAnchorWriter {

    /** [paragraphAnchors] 本次写入的段锚点数量；[sentenceEligibleParagraphs] 其中额外拿到句锚点的段数。 */
    data class Result(val html: String, val paragraphAnchors: Int, val sentenceEligibleParagraphs: Int)

    private val BLOCK_TAGS = setOf("p", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote", "dd", "dt", "figcaption")
    private val TAG = Regex("""(?s)<!--.*?-->|<![^>]*>|</?\s*([A-Za-z][A-Za-z0-9:_-]*)(?:\s[^>]*)?/?>""")
    private val ENTITY = Regex("""&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos|nbsp);""")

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

    /**
     * 只在这段原始内容完全没有标签、没有实体时才注入句级 span；否则返回 null，调用方原样保留
     * 内容（段锚点仍然生效，只是句模式对这一段暂不可用——详见本文件顶部的范围说明）。
     */
    private fun tryInjectSentenceSpans(resourcePath: String, blockIndex: Int, rawInner: String): String? {
        if (TAG.containsMatchIn(rawInner)) return null
        if (ENTITY.containsMatchIn(rawInner)) return null
        val sentences = BilingualSentence.split(rawInner)
        if (sentences.size <= 1) return null
        val sb = StringBuilder()
        var pos = 0
        for ((i, sentence) in sentences.withIndex()) {
            val idx = rawInner.indexOf(sentence, pos)
            if (idx < 0) return null // 保底：找不到就整体放弃句注入，不留半成品
            sb.append(rawInner, pos, idx)
            val anchor = BilingualAnchor.sentence(resourcePath, blockIndex, i)
            sb.append("<span data-bn-anchor=\"").append(escapeAttr(anchor)).append("\">")
            sb.append(sentence)
            sb.append("</span>")
            pos = idx + sentence.length
        }
        sb.append(rawInner, pos, rawInner.length)
        return sb.toString()
    }
}
