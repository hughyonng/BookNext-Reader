package com.booknext.app.util.zh

import java.io.File
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 繁简转换。词库是 OpenCC 的字典数据（Apache 2.0，见 assets/opencc/NOTICE.txt），
 * 转换算法自己写：每一组词典做「正向最长匹配」，先词组后单字（同一组里词组更长自然优先）；
 * 台湾 / 香港在转成繁体之后再套一组用词表和异体字表。
 */
class ZhDict(val map: HashMap<String, String>) {
    val maxLen: Int = map.keys.maxOfOrNull { it.length } ?: 1

    companion object {
        /** OpenCC 字典格式：每行「原词\t候选1 候选2 …」，取第一个候选；# 开头是注释 */
        fun parse(input: InputStream): ZhDict {
            val m = HashMap<String, String>(1 shl 16)
            input.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (l in lines) {
                    if (l.isEmpty() || l[0] == '#') continue
                    val tab = l.indexOf('\t')
                    if (tab <= 0) continue
                    val v = l.substring(tab + 1).trim().substringBefore(' ')
                    if (v.isNotEmpty()) m[l.substring(0, tab)] = v
                }
            }
            return ZhDict(m)
        }
    }
}

class ZhConverter(private val groups: List<List<ZhDict>>) {

    fun convert(s: String): String {
        var t = s
        for (g in groups) t = applyGroup(g, t)
        return t
    }

    private fun applyGroup(g: List<ZhDict>, s: String): String {
        if (s.isEmpty()) return s
        val maxLen = g.maxOf { it.maxLen }
        val sb = StringBuilder(s.length)
        var i = 0
        val n = s.length
        while (i < n) {
            val c = s[i]
            // ASCII 不在词典里，直接跳过，转换快很多
            if (c.code < 0x80) { sb.append(c); i++; continue }
            var hit: String? = null
            var hitLen = 0
            var len = minOf(maxLen, n - i)
            while (len >= 1 && hit == null) {
                val key = s.substring(i, i + len)
                for (d in g) {
                    if (len > d.maxLen) continue
                    val v = d.map[key]
                    if (v != null) { hit = v; hitLen = len; break }
                }
                len--
            }
            if (hit != null) { sb.append(hit); i += hitLen } else { sb.append(c); i++ }
        }
        return sb.toString()
    }
}

/** 转换方向 */
enum class ZhMode(val key: String, val label: String) {
    NONE("none", "原文"),
    TO_SIMP("s", "转简体"),
    TO_TRAD("t", "转繁体（通用）"),
    TO_TW("tw", "转繁体（台湾）"),
    TO_HK("hk", "转繁体（香港）");

    companion object {
        fun of(k: String?): ZhMode = entries.firstOrNull { it.key == k } ?: NONE
    }
}

object Zh {
    /** 词库版本：换了词库就加 1，转换缓存跟着失效 */
    const val DICT_VERSION = 1

    /** [open] 按文件名（如 "STPhrases.txt"）打开词典 */
    class Loader(private val open: (String) -> InputStream) {
        private val cache = HashMap<String, ZhDict>()
        @Synchronized fun dict(name: String): ZhDict = cache.getOrPut(name) { open(name).use { ZhDict.parse(it) } }

        /** [phrases]：台湾 / 香港是否连用词一起转（软件 → 軟體） */
        fun converter(mode: ZhMode, phrases: Boolean = true): ZhConverter? = when (mode) {
            ZhMode.NONE -> null
            ZhMode.TO_SIMP -> ZhConverter(listOf(listOf(dict("TSPhrases.txt"), dict("TSCharacters.txt"))))
            ZhMode.TO_TRAD -> ZhConverter(listOf(listOf(dict("STPhrases.txt"), dict("STCharacters.txt"))))
            ZhMode.TO_TW -> ZhConverter(buildList {
                add(listOf(dict("STPhrases.txt"), dict("STCharacters.txt")))
                if (phrases) add(listOf(dict("TWPhrases.txt")))
                add(listOf(dict("TWVariants.txt")))
            })
            ZhMode.TO_HK -> ZhConverter(listOf(
                listOf(dict("STPhrases.txt"), dict("STCharacters.txt")),
                listOf(dict("HKVariants.txt")),
            ))
        }

        /** 简繁两种写法（搜索时同时匹配） */
        fun variants(q: String): List<String> {
            if (q.isBlank()) return listOf(q)
            val s = converter(ZhMode.TO_SIMP)!!.convert(q)
            val t = converter(ZhMode.TO_TRAD)!!.convert(q)
            return listOf(q, s, t).distinct()
        }

        /** 抽样统计繁体专用字占比：转简体后变了的汉字 / 汉字总数 */
        fun traditionalRatio(sample: String): Float {
            val han = sample.filter { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
            if (han.length < 50) return 0f
            val chars = dict("TSCharacters.txt")
            val changed = han.count { c -> chars.map[c.toString()]?.let { it != c.toString() } ?: false }
            return changed.toFloat() / han.length
        }
    }

    /** 只转换 XML / XHTML 的文字节点：标签、属性、注释、script/style 原样保留 */
    fun convertMarkup(xml: String, conv: ZhConverter): String {
        val sb = StringBuilder(xml.length)
        var i = 0
        val n = xml.length
        var skipUntil: String? = null
        while (i < n) {
            val lt = xml.indexOf('<', i)
            val textEnd = if (lt < 0) n else lt
            if (textEnd > i) {
                val text = xml.substring(i, textEnd)
                sb.append(if (skipUntil == null) conv.convert(text) else text)
            }
            if (lt < 0) break
            val end = when {
                xml.startsWith("<!--", lt) -> xml.indexOf("-->", lt).let { if (it < 0) n else it + 3 }
                xml.startsWith("<![CDATA[", lt) -> xml.indexOf("]]>", lt).let { if (it < 0) n else it + 3 }
                else -> xml.indexOf('>', lt).let { if (it < 0) n else it + 1 }
            }
            val tag = xml.substring(lt, end)
            sb.append(tag)
            val lower = tag.lowercase()
            if (skipUntil != null) {
                if (lower.startsWith(skipUntil)) skipUntil = null
            } else if (lower.startsWith("<script") && !lower.endsWith("/>")) {
                skipUntil = "</script"
            } else if (lower.startsWith("<style") && !lower.endsWith("/>")) {
                skipUntil = "</style"
            }
            i = end
        }
        return sb.toString()
    }

    private val MARKUP = Regex(".*\\.(x?html?|xml|ncx|opf)$", RegexOption.IGNORE_CASE)

    /** 生成转换后的 EPUB（[onProgress] 0～1） */
    fun convertEpub(src: File, out: File, conv: ZhConverter, onProgress: (Float) -> Unit = {}) {
        out.parentFile?.mkdirs()
        val tmp = File(out.path + ".tmp")
        ZipFile(src).use { zf ->
            val entries = zf.entries().toList()
            ZipOutputStream(tmp.outputStream().buffered()).use { z ->
                // mimetype 必须第一个、不压缩
                entries.firstOrNull { it.name == "mimetype" }?.let { e ->
                    val b = zf.getInputStream(e).use { it.readBytes() }
                    z.putNextEntry(ZipEntry("mimetype").apply {
                        method = ZipEntry.STORED; size = b.size.toLong(); compressedSize = b.size.toLong()
                        crc = CRC32().apply { update(b) }.value
                    })
                    z.write(b); z.closeEntry()
                }
                entries.forEachIndexed { k, e ->
                    if (e.name == "mimetype" || e.isDirectory) return@forEachIndexed
                    val bytes = zf.getInputStream(e).use { it.readBytes() }
                    val outBytes = if (MARKUP.matches(e.name) && !e.name.startsWith("META-INF/")) {
                        convertMarkup(String(bytes, Charsets.UTF_8), conv).toByteArray(Charsets.UTF_8)
                    } else bytes
                    z.putNextEntry(ZipEntry(e.name))
                    z.write(outBytes)
                    z.closeEntry()
                    onProgress((k + 1f) / entries.size)
                }
            }
        }
        if (out.exists()) out.delete()
        if (!tmp.renameTo(out)) { tmp.copyTo(out, true); tmp.delete() }
    }
}
