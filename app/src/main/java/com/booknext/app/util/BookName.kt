package com.booknext.app.util

import android.content.ContentResolver
import android.net.Uri
import java.io.BufferedInputStream
import java.util.zip.ZipInputStream

/**
 * 上传前自动识别书名和作者（网页版规则的精简版：宁可少拆也不要拆错，拿不准就整串当书名、作者留空）。
 * 优先级：EPUB 书内信息 > 文件名解析 > 文件名原样。上传前可以在列表里手动修改。
 */
object BookName {
    private val SOURCE = Regex(
        "(z-?lib(rary)?|1lib|libgen|library\\s*genesis|anna[’'`]?s?\\s*archive|b-ok\\b|epubee|sobooks|readfree|www\\.|https?:|\\.(com|org|net|cc|sk|se|io|me|cn|top|vip|club|xyz|info|ru)\\b)",
        RegexOption.IGNORE_CASE,
    )
    private val GROUP = Regex("\\s*[(（\\[【]([^()（）\\[\\]【】]*)[)）\\]】]")
    private val SPACES = Regex("[\\s\\u3000]+")
    private val EDITION = Regex(
        "(^\\d+$|^(19|20)\\d{2}$|[版册卷]$|修订|增订|全本|足本|插图|精装|典藏|套装|双语|对照|上册|下册|上卷|下卷|全集|选集|文集|\\bvol\\.?|\\bvolume\\b|\\bedition\\b|\\bpart\\b|\\bed\\.)",
        RegexOption.IGNORE_CASE,
    )
    private val PUBLISHER = Regex("(出版社|出版|书店|书局|印书馆|文库|丛书|译丛|系列|大学|研究所|杂志|press|publish|publications|university|books\\b)", RegexOption.IGNORE_CASE)
    private val CJK = Regex("[\\u3400-\\u9fff]")
    private val LATIN = Regex("[A-Za-z]")
    private val ROLE_SUFFIX = Regex("\\s*[,，]?\\s*(等\\s*)?(编著|主编|编译|编撰|选编|校注|译注|整理|撰|著|编|译|注|等)\\s*$")
    private val ROLE_PREFIX = Regex("^(作者|著者|编者|by)\\s*[:：/／]?\\s*", RegexOption.IGNORE_CASE)

    private fun collapse(s: String) = s.replace(SPACES, " ").trim()

    private fun trimPunct(s: String) =
        s.replace(Regex("^[\\s\\-_–—.,，;；:：~·•]+"), "").replace(Regex("[\\s\\-_–—.,，;；:：~·•]+$"), "").trim()

    /** 去掉 (Z-Library)、(z-lib.org)、_2、(1)、- 副本 之类的下载站后缀 */
    fun clean(input: String): String {
        var s = collapse(input)
        s = s.replace(Regex("([)）\\]】])\\s*(\\(\\d{1,2}\\)|_\\d{1,2})$"), "\$1")
        s = GROUP.replace(s) { m -> if (SOURCE.containsMatchIn(m.groupValues[1])) "" else m.value }
        s = s.replace(Regex("[\\s\\-_–—.]*(z-?library|z-?lib(\\.\\w+)?|1lib(\\.\\w+)?|anna[’'`]?s\\s*archive|libgen(\\.\\w+)?)\\s*$", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("\\s*[-_]?\\s*副本(\\s*[(（]\\d+[)）])?$"), "")
        s = s.replace(Regex("\\s+-\\s+copy(\\s*\\(\\d+\\))?$", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("\\s*\\(\\d{1,2}\\)$"), "")
        s = s.replace(Regex("_\\d{1,2}$"), "")
        return trimPunct(collapse(s))
    }

    private fun looksLikeAuthor(raw: String): Boolean {
        val a = collapse(raw)
        if (a.isEmpty() || a.length > 40) return false
        if (!LATIN.containsMatchIn(a) && !CJK.containsMatchIn(a)) return false
        if (EDITION.containsMatchIn(a) || PUBLISHER.containsMatchIn(a) || SOURCE.containsMatchIn(a)) return false
        if (Regex("[:：?？!！《》“”\"=+|<>@#$%^*]").containsMatchIn(a)) return false
        if (Regex("\\d{3,}").containsMatchIn(a)) return false
        if (LATIN.containsMatchIn(a) && a.split(' ').size > 6) return false
        return true
    }

    /** 「书名 - 作者」容易拆错，要求作者部分非常像人名 */
    private fun strictName(raw: String): Boolean {
        val a = normAuthor(raw)
        if (!looksLikeAuthor(a)) return false
        return a.split('、').all { p ->
            Regex("^[\\u3400-\\u9fff]{2,3}$").matches(p) ||
                Regex("^[\\u3400-\\u9fff]+([·•・][\\u3400-\\u9fff]+)+$").matches(p) ||
                Regex("^[A-Z][a-zA-Z'’.\\-]*( [A-Z][a-zA-Z'’.\\-]*){0,3}$").matches(p)
        }
    }

    private fun normAuthor(raw: String): String {
        var a = collapse(raw).replace(ROLE_PREFIX, "").replace(ROLE_SUFFIX, "")
        Regex("^([A-Za-z][A-Za-z'’\\-]+),\\s*([A-Za-z][A-Za-z'’.\\- ]+)$").find(a)?.let { a = it.groupValues[2].trim() + " " + it.groupValues[1] }
        a = a.replace(Regex("\\s*[;；/／&]\\s*"), "、")
        return trimPunct(a)
    }

    /** 返回 (书名, 作者)；作者识别不出来时为空 */
    fun parse(fileName: String): Pair<String, String> {
        val raw = collapse(FileSource.stem(fileName))
        val s = clean(raw).ifBlank { raw }
        if (s.contains(" -- ")) {
            val p = s.split(" -- ").map { it.trim() }.filter { it.isNotEmpty() }
            if (p.size >= 2 && looksLikeAuthor(p[1])) return p[0] to normAuthor(p[1])
            if (p.isNotEmpty()) return p[0] to ""
        }
        Regex("^《([^》]+)》\\s*(.+)$").find(s)?.let { m ->
            val a = m.groupValues[2]
            return m.groupValues[1].trim() to (if (looksLikeAuthor(a)) normAuthor(a) else "")
        }
        Regex("^(.+?)\\s*《([^》]+)》$").find(s)?.let { m ->
            if (looksLikeAuthor(m.groupValues[1])) return m.groupValues[2].trim() to normAuthor(m.groupValues[1])
        }
        Regex("^[\\[【]([^\\]】]+)[\\]】]\\s*(.+)$").find(s)?.let { m ->
            val a = m.groupValues[1]
            if (a.length > 2 && looksLikeAuthor(a)) return clean(m.groupValues[2]) to normAuthor(a)
        }
        Regex("^(.+?)\\s*[(（]([^()（）]+)[)）]$").find(s)?.let { m ->
            if (looksLikeAuthor(m.groupValues[2])) return m.groupValues[1].trim() to normAuthor(m.groupValues[2])
        }
        Regex("^(.+?)\\s+[-–—]\\s+([^-–—]+)$").find(s)?.let { m ->
            if (strictName(m.groupValues[2])) return m.groupValues[1].trim() to normAuthor(m.groupValues[2])
        }
        return s to ""
    }

    // ---------------------------------------------------------------- 书内信息过滤（与网页版 cleanMetaTitle / cleanMetaAuthor 一致）

    private val BAD_TITLE = Regex(
        "^(untitled|untitled document|无标题|无标题文档|未命名|未知|unknown|title|document|文档\\d*|doc\\d*|新建.*|book\\d*|ebook|电子书|default|none|null|undefined|temp|test|unnamed|无题|封面|cover|目录|contents|scan|scanned|scanned document|camscanner|扫描全能王.*|pdf|word|layout \\d+|slide \\d+|ssreader.*|超星.*)$",
        RegexOption.IGNORE_CASE,
    )
    private val FILE_EXT_TAIL = Regex("\\.(docx?|pdf|txt|rtf|wpd|indd|qxd|qxp|tex|dvi|ps|epub|mobi|azw3?|html?|xml|odt|pages|pptx?|xlsx?|jpe?g|png|tiff?|bmp|cdr|ai|psd|wps|caj|nh|kdh|pdg)$", RegexOption.IGNORE_CASE)
    private val MOJIBAKE = Regex("\\ufffd|锟斤拷|烫烫|屯屯|â€|Ã[\\u0080-\\u00bf]|Â[\\u0080-\\u00bf]|ï¿½")
    private val BAD_AUTHOR = Regex(
        "^(administrator|admin|user\\d*|owner|unknown|unknown author|未知|未知作者|作者|author|anonymous|microsoft|microsoft office user|微软用户|微软中国|windows\\s*(用户|user)|lenovo|dell|hp|acer|asus|sony|apple|mac|macbook|pc|x+|abc|test|calibre|adobe|acrobat|pdfcreator|none|null|undefined|default|china|中国|www|sky|雨林木风|番茄花园|深度|系统之家|微软|dell user|hp inc\\.?|lenovo user|佚名)$",
        RegexOption.IGNORE_CASE,
    )
    private val CONTROL = Regex("[\\u0000-\\u001f\\u007f\\ufeff\\u200b]")

    private fun letterRatio(s: String): Double {
        val chars = s.filterNot { it.isWhitespace() }
        if (chars.isEmpty()) return 0.0
        return chars.count { it.isLetterOrDigit() }.toDouble() / chars.length
    }

    /** 书内书名可用时返回清理后的书名，否则 null（如「Microsoft Word - xxx.doc」「untitled」、乱码） */
    fun cleanMetaTitle(raw: String?, fileName: String = ""): String? {
        if (raw == null) return null
        val t = collapse(raw.replace(CONTROL, " "))
        if (t.isEmpty() || MOJIBAKE.containsMatchIn(t)) return null
        if (Regex("^microsoft\\s+(word|powerpoint|excel|office)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t)) return null
        if (Regex("^(wps|adobe|acrobat|pdf\\s*creator)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t)) return null
        if (BAD_TITLE.matches(t) || FILE_EXT_TAIL.containsMatchIn(t)) return null
        if (Regex("^[a-zA-Z]:[\\\\/]|\\\\|^/\\w|^https?://", RegexOption.IGNORE_CASE).containsMatchIn(t)) return null
        val ext = FileSource.ext(fileName)
        if (ext.isNotEmpty() && t.lowercase() == ext) return null
        if (Regex("^[\\d\\s._\\-#]+$").matches(t) || Regex("^[0-9a-fA-F]{16,}$").matches(t) || Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-").containsMatchIn(t)) return null
        if (letterRatio(t) < 0.5) return null
        val cleaned = clean(t)
        return cleaned.takeIf { it.isNotEmpty() && letterRatio(it) >= 0.5 }
    }

    /** 书内作者可用时返回规整后的作者，否则 null */
    fun cleanMetaAuthor(raw: String?): String? {
        if (raw == null) return null
        val a0 = collapse(raw.replace(CONTROL, " "))
        if (a0.isEmpty() || MOJIBAKE.containsMatchIn(a0) || BAD_AUTHOR.matches(a0) || letterRatio(a0) < 0.5) return null
        if (SOURCE.containsMatchIn(a0)) return null
        val a = normAuthor(a0).split('、').filter { it.isNotBlank() && !BAD_AUTHOR.matches(it) }.joinToString("、")
        if (a.isEmpty() || a.length > 120) return null
        return a
    }

    /** 识别结果；titleFrom / authorFrom：book = 书内信息，filename = 文件名，keep = 保持原样 */
    data class Guess(val title: String, val author: String, val titleFrom: String, val authorFrom: String)

    /** 合并书内信息与文件名：书内信息优先，其次文件名解析；都没有就保持原样 */
    fun resolve(fileName: String, currentTitle: String, currentAuthor: String, meta: RawMeta?): Guess {
        val raw = collapse(FileSource.stem(fileName))
        val (ft, fa) = parse(fileName)
        val nameChanged = ft.isNotBlank() && ft != raw
        val bt = cleanMetaTitle(meta?.title, fileName)
        val ba = cleanMetaAuthor(meta?.author)
        val title: String
        val titleFrom: String
        when {
            bt != null -> { title = bt; titleFrom = "book" }
            nameChanged -> { title = ft; titleFrom = "filename" }
            else -> { title = currentTitle; titleFrom = "keep" }
        }
        val author: String
        val authorFrom: String
        when {
            ba != null -> { author = ba; authorFrom = "book" }
            fa.isNotBlank() -> { author = fa; authorFrom = "filename" }
            else -> { author = currentAuthor; authorFrom = "keep" }
        }
        return Guess(title, author, titleFrom, authorFrom)
    }

    fun fromText(from: String): String = when (from) {
        "book" -> "书内信息"
        "filename" -> "文件名"
        else -> "保持原样"
    }
}

/** 读取 EPUB 书内的书名和作者（OPF 里的 dc:title / dc:creator），读不到返回 null */
object BookMeta {
    private val TITLE = Regex("<dc:title[^>]*>(.*?)</dc:title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val CREATOR = Regex("<dc:creator[^>]*>(.*?)</dc:creator>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    fun readEpub(cr: ContentResolver, uri: Uri): Pair<String, String>? {
        try {
            val ins = cr.openInputStream(uri) ?: return null
            ZipInputStream(BufferedInputStream(ins)).use { z ->
                var e = z.nextEntry
                var scanned = 0
                while (e != null && scanned < 500) {
                    if (e.name.endsWith(".opf", ignoreCase = true)) {
                        val xml = String(z.readBytes(), Charsets.UTF_8)
                        return parseOpf(xml)
                    }
                    e = z.nextEntry
                    scanned++
                }
            }
        } catch (e: Exception) {
            return null
        }
        return null
    }

    private fun text(s: String): String = s.replace(Regex("<[^>]+>"), "")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'")
        .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value }
        .replace("&amp;", "&")
        .replace(Regex("\\s+"), " ").trim()

    private fun parseOpf(xml: String): Pair<String, String>? {
        val title = TITLE.find(xml)?.groupValues?.get(1)?.let { text(it) }.orEmpty()
        val authors = CREATOR.findAll(xml).map { text(it.groupValues[1]) }.filter { it.isNotBlank() }.distinct().take(4).toList()
        if (title.isBlank() && authors.isEmpty()) return null
        if (Regex("^(untitled|unknown|未知)$", RegexOption.IGNORE_CASE).matches(title)) return "" to authors.joinToString("、")
        return title to authors.filterNot { Regex("^(unknown|未知|佚名)$", RegexOption.IGNORE_CASE).matches(it) }.joinToString("、")
    }
}

/** 书里自带的书名 / 作者（从 BookNext Cloud 的 BookTools.kt 搬过来） */
data class RawMeta(val title: String?, val author: String?)

/** 文件名工具（从 BookNext Cloud 的 Files.kt 搬过来，只要这两个函数） */
internal object FileSource {
    fun ext(name: String): String = name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)

    fun stem(name: String): String {
        val i = name.lastIndexOf('.')
        return if (i > 0 && name.length - i <= 6) name.substring(0, i) else name
    }
}
