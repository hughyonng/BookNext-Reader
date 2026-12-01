package com.booknext.app.ui.reader.epub

/**
 * D6～D7 重新设计（阶段二）：翻译单元的「锚点 id」格式。
 *
 * 和旧实现的根本区别：锚点只由「资源路径 + 在资源原始字节里解析出的顺序号」组成，
 * **不含文本哈希、不含任何运行时 DOM 扫描信息**。资源字节在锚点生成之后才交给 Readium
 * 渲染，因此只要同一份资源字节不变，同一段永远算出同一个锚点——翻页、WebView 重建、
 * 退出重进都不会让它变化。
 *
 * 段锚点：`<资源路径>#<段序号>`，例如 `chapter3.xhtml#12`。
 * 句锚点：`<资源路径>#<段序号>.<句序号>`，例如 `chapter3.xhtml#12.3`。
 *
 * 这里只负责生成和解析锚点字符串本身；「怎么从资源字节解析出段序号」属于渲染层改造
 * （阶段四），「怎么从文本切出句子」属于翻译流程改造（阶段三），两者都必须把这里的格式
 * 当成唯一真相源，不能各自发明一套。
 */
object BilingualAnchor {

    data class ParagraphAnchor(val resourcePath: String, val blockIndex: Int) {
        override fun toString(): String = paragraph(resourcePath, blockIndex)
    }

    data class SentenceAnchor(val resourcePath: String, val blockIndex: Int, val sentenceIndex: Int) {
        override fun toString(): String = sentence(resourcePath, blockIndex, sentenceIndex)
        fun paragraph(): ParagraphAnchor = ParagraphAnchor(resourcePath, blockIndex)
    }

    private val PARAGRAPH_RE = Regex("""^(.+)#(\d+)$""")
    private val SENTENCE_RE = Regex("""^(.+)#(\d+)\.(\d+)$""")

    /** 生成段锚点字符串。resourcePath 不能为空，blockIndex 不能为负。 */
    fun paragraph(resourcePath: String, blockIndex: Int): String {
        require(resourcePath.isNotBlank()) { "resourcePath 不能为空" }
        require(blockIndex >= 0) { "blockIndex 不能为负：$blockIndex" }
        require('#' !in resourcePath) { "resourcePath 不能包含 '#'：$resourcePath" }
        return "$resourcePath#$blockIndex"
    }

    /** 生成句锚点字符串。 */
    fun sentence(resourcePath: String, blockIndex: Int, sentenceIndex: Int): String {
        require(sentenceIndex >= 0) { "sentenceIndex 不能为负：$sentenceIndex" }
        return "${paragraph(resourcePath, blockIndex)}.$sentenceIndex"
    }

    /** 从段锚点生成同一段里第 sentenceIndex 句的句锚点，避免重复拼 resourcePath/blockIndex。 */
    fun sentenceOf(paragraphAnchor: String, sentenceIndex: Int): String {
        val p = parseParagraph(paragraphAnchor) ?: throw IllegalArgumentException("不是合法的段锚点：$paragraphAnchor")
        return sentence(p.resourcePath, p.blockIndex, sentenceIndex)
    }

    /** 解析段锚点；格式不对返回 null（不抛异常，方便调用方对不信任来源的字符串做校验）。 */
    fun parseParagraph(anchor: String): ParagraphAnchor? {
        val m = PARAGRAPH_RE.matchEntire(anchor) ?: return null
        val index = m.groupValues[2].toIntOrNull() ?: return null
        return ParagraphAnchor(m.groupValues[1], index)
    }

    /** 解析句锚点；格式不对返回 null。 */
    fun parseSentence(anchor: String): SentenceAnchor? {
        val m = SENTENCE_RE.matchEntire(anchor) ?: return null
        val block = m.groupValues[2].toIntOrNull() ?: return null
        val sentence = m.groupValues[3].toIntOrNull() ?: return null
        return SentenceAnchor(m.groupValues[1], block, sentence)
    }

    /** 是否是合法的段锚点字符串。 */
    fun isValidParagraph(anchor: String): Boolean = parseParagraph(anchor) != null

    /** 是否是合法的句锚点字符串。 */
    fun isValidSentence(anchor: String): Boolean = parseSentence(anchor) != null
}
