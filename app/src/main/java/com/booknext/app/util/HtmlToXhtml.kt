package com.booknext.app.util

/**
 * 把 MOBI / KF8 里不规范的 HTML 整理成格式良好的 XHTML 片段（放进 <body> 里）。
 * - 只保留阅读需要的标签（段落、标题、粗斜体、列表、表格、图片……），属性只留对齐和图片地址
 * - 自动补齐没关闭的标签、丢掉多余的关闭标签，保证 XML 能解析
 * - 去掉 head / style / script 等不显示的内容；把 &nbsp; 这类实体换成真正的字符
 */
object HtmlToXhtml {

    private val KEEP = mapOf(
        "p" to "p", "div" to "div", "center" to "div", "section" to "div", "article" to "div",
        "figure" to "div", "figcaption" to "p", "span" to "span", "font" to "span", "big" to "span",
        "q" to "span", "a" to "span", "small" to "small", "b" to "b", "strong" to "strong",
        "i" to "i", "em" to "em", "cite" to "i", "u" to "u", "s" to "s", "strike" to "s", "del" to "s",
        "sup" to "sup", "sub" to "sub", "h1" to "h1", "h2" to "h2", "h3" to "h3", "h4" to "h4",
        "h5" to "h5", "h6" to "h6", "blockquote" to "blockquote", "ul" to "ul", "ol" to "ol",
        "li" to "li", "dl" to "dl", "dt" to "dt", "dd" to "dd", "pre" to "pre", "code" to "code",
        "tt" to "code", "table" to "table", "thead" to "thead", "tbody" to "tbody", "tr" to "tr",
        "td" to "td", "th" to "th",
    )
    private val SKIP = setOf("head", "style", "script", "title", "guide", "svg", "math", "object", "noscript", "template")

    private val ENTITIES = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00A0",
        "ensp" to "\u2002", "emsp" to "\u2003", "thinsp" to "\u2009", "mdash" to "\u2014", "ndash" to "\u2013",
        "hellip" to "\u2026", "lsquo" to "\u2018", "rsquo" to "\u2019", "ldquo" to "\u201C", "rdquo" to "\u201D",
        "laquo" to "\u00AB", "raquo" to "\u00BB", "middot" to "\u00B7", "bull" to "\u2022", "copy" to "\u00A9",
        "reg" to "\u00AE", "trade" to "\u2122", "times" to "\u00D7", "divide" to "\u00F7", "deg" to "\u00B0",
        "shy" to "\u00AD", "zwnj" to "\u200C", "zwj" to "\u200D", "yen" to "\u00A5", "euro" to "\u20AC",
        "pound" to "\u00A3", "sect" to "\u00A7", "para" to "\u00B6", "iexcl" to "\u00A1", "iquest" to "\u00BF",
    )
    private val ENTITY_RE = Regex("&(#[xX][0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-zA-Z][a-zA-Z0-9]{1,10});")
    private val ATTR_RE = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*("([^"]*)"|'([^']*)'|([^\s"'>]+))""")
    private val HEADING_RE = Regex("<(h[1-3])[^>]*>(.*?)</\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val PARA_RE = Regex("<p[^>]*>(.*?)</p>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val TAG_RE = Regex("<[^>]+>")
    private val WS_RE = Regex("\\s+")

    fun convert(html: String, imageSrc: (Map<String, String>) -> String? = { null }): String {
        val sb = StringBuilder(html.length)
        val stack = ArrayList<String>()
        var skipTag: String? = null
        var skipDepth = 0
        var i = 0
        val n = html.length
        while (i < n) {
            val lt = html.indexOf('<', i)
            val textEnd = if (lt < 0) n else lt
            if (textEnd > i) {
                if (skipTag == null) appendText(sb, html.substring(i, textEnd))
                i = textEnd
            }
            if (lt < 0) break
            if (html.startsWith("<!--", i)) {
                val e = html.indexOf("-->", i + 4)
                i = if (e < 0) n else e + 3
                continue
            }
            val gt = html.indexOf('>', i + 1)
            if (gt < 0) {
                if (skipTag == null) appendText(sb, html.substring(i))
                break
            }
            val raw = html.substring(i + 1, gt).trim()
            i = gt + 1
            if (raw.isEmpty() || raw[0] == '!' || raw[0] == '?') continue
            val closing = raw[0] == '/'
            val body = if (closing) raw.substring(1).trim() else raw
            var nameEnd = body.indexOfFirst { it.isWhitespace() || it == '/' }
            if (nameEnd < 0) nameEnd = body.length
            val name = body.substring(0, nameEnd).lowercase()
            if (name.isEmpty()) continue
            val selfClosing = !closing && raw.endsWith("/")
            val attrText = body.substring(nameEnd)

            if (skipTag != null) {
                if (name == skipTag) {
                    if (closing) {
                        skipDepth--
                        if (skipDepth <= 0) skipTag = null
                    } else if (!selfClosing) {
                        skipDepth++
                    }
                }
                continue
            }
            if (name in SKIP) {
                if (!closing && !selfClosing) {
                    skipTag = name
                    skipDepth = 1
                }
                continue
            }
            when {
                name == "br" -> if (!closing) sb.append("<br/>")
                name == "hr" -> if (!closing) sb.append("<hr/>")
                name == "img" -> if (!closing) {
                    val src = imageSrc(parseAttrs(attrText))
                    if (src != null) sb.append("<img src=\"").append(escAttr(src)).append("\" alt=\"\"/>")
                }
                name in KEEP -> {
                    val tag = KEEP.getValue(name)
                    if (closing) {
                        val at = stack.lastIndexOf(tag)
                        if (at >= 0) {
                            while (stack.size > at) sb.append("</").append(stack.removeAt(stack.size - 1)).append('>')
                        }
                    } else if (!selfClosing) {
                        sb.append('<').append(tag).append(styleFor(name, attrText)).append('>')
                        stack.add(tag)
                    }
                }
                else -> Unit // html / body / mbp:* 等：去掉标签、保留里面的文字
            }
        }
        while (stack.isNotEmpty()) sb.append("</").append(stack.removeAt(stack.size - 1)).append('>')
        return sb.toString()
    }

    /** XHTML 片段里的纯文字（判断章节是不是空的、猜标题用） */
    fun plainText(xhtml: String): String =
        unescape(xhtml.replace(TAG_RE, " ")).replace('\u00A0', ' ').replace(WS_RE, " ").trim()

    /** 章节标题：第一个 h1～h3；没有就用第一段（够短的话） */
    fun guessTitle(xhtml: String): String? {
        HEADING_RE.find(xhtml)?.let { m ->
            val t = plainText(m.groupValues[2])
            if (t.isNotEmpty()) return t.take(40)
        }
        PARA_RE.find(xhtml)?.let { m ->
            val t = plainText(m.groupValues[1])
            if (t.isNotEmpty() && t.length <= 24) return t
        }
        return null
    }

    fun parseAttrs(s: String): Map<String, String> {
        val map = HashMap<String, String>()
        for (m in ATTR_RE.findAll(s)) {
            val v = m.groups[3]?.value ?: m.groups[4]?.value ?: m.groups[5]?.value ?: ""
            map[m.groupValues[1].lowercase()] = decodeEntities(v)
        }
        return map
    }

    private fun styleFor(name: String, attrText: String): String {
        if (name == "center") return " style=\"text-align:center\""
        if (attrText.isBlank()) return ""
        val align = parseAttrs(attrText)["align"]?.lowercase()?.trim()
        return if (align in setOf("center", "right", "left", "justify")) " style=\"text-align:$align\"" else ""
    }

    fun decodeEntities(s: String): String {
        if (s.indexOf('&') < 0) return s
        return ENTITY_RE.replace(s) { m ->
            val e = m.groupValues[1]
            when {
                e.startsWith("#x") || e.startsWith("#X") -> codePoint(e.substring(2).toIntOrNull(16))
                e.startsWith("#") -> codePoint(e.substring(1).toIntOrNull())
                else -> ENTITIES[e] ?: m.value
            }
        }
    }

    private fun codePoint(cp: Int?): String {
        if (cp == null || cp <= 0 || cp > 0x10FFFF || cp in 0xD800..0xDFFF) return ""
        return String(Character.toChars(cp))
    }

    private fun appendText(sb: StringBuilder, raw: String) {
        val s = decodeEntities(raw)
        for (c in s) {
            when {
                c == '&' -> sb.append("&amp;")
                c == '<' -> sb.append("&lt;")
                c == '>' -> sb.append("&gt;")
                c == '\t' || c == '\n' || c == '\r' -> sb.append(c)
                c < ' ' || c == '\uFFFE' || c == '\uFFFF' -> Unit // XML 不允许的控制字符
                else -> sb.append(c)
            }
        }
    }

    fun esc(s: String): String {
        val sb = StringBuilder(s.length)
        appendText(sb, s.replace("&", "&amp;"))
        return sb.toString()
    }

    private fun escAttr(s: String) = s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")

    private fun unescape(s: String) =
        s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")
}
