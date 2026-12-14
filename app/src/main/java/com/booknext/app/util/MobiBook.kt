package com.booknext.app.util

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset

class MobiException(message: String) : Exception(message)

/**
 * MOBI / AZW / AZW3（Kindle 格式）本地解析：纯 Kotlin，不联网、不依赖第三方库。
 *
 * 支持：无 DRM；不压缩、PalmDOC 或 HUFF/CDIC 压缩；MOBI 6（mbp:pagebreak 分章、recindex 图片）、
 * 以及 KF8 / AZW3（按 HTML 文件分章、kindle:embed 图片）。MOBI 6 + KF8 的合体文件读 MOBI 6 部分。
 * 不支持：DRM 加密（会抛出带中文说明的 [MobiException]）。
 *
 * 文件结构参考 MobileRead Wiki 的 MOBI / PDB 格式说明（公开资料），代码为本项目自写。
 */
class MobiBook private constructor(
    private val data: ByteArray,
    private val offsets: IntArray,
    val title: String?,
    val authors: List<String>,
    private val compression: Int,
    private val textLength: Int,
    private val textRecords: Int,
    private val encryption: Int,
    private val charset: Charset,
    /** 第一个图片记录的序号；没有图片时为 -1 */
    val firstImage: Int,
    private val coverIndex: Int,
    private val extraFlags: Int,
    val isKf8: Boolean,
    private val fdstIndex: Int,
    private val huffIndex: Int,
    private val huffCount: Int,
) {

    private fun record(i: Int): ByteArray {
        val start = offsets[i]
        val end = if (i + 1 < offsets.size) offsets[i + 1] else data.size
        return data.copyOfRange(start, end)
    }

    /** 解压后的正文字节（KF8 只取第 0 个 flow，也就是 HTML 部分） */
    fun textBytes(): ByteArray {
        if (encryption != 0) throw MobiException("这本书有 DRM 加密保护，无法打开")
        if (compression != 1 && compression != 2 && compression != 17480) {
            throw MobiException("不认识的压缩方式（$compression）")
        }
        val huffReader = if (compression == 17480) {
            if (
                huffIndex <= 0 ||
                huffCount < 2 ||
                huffIndex > offsets.size ||
                huffCount > offsets.size - huffIndex
            ) {
                throw MobiException("这本书的 HUFF/CDIC 词典记录损坏，无法解压")
            }
            MobiHuffCdicReader((huffIndex until huffIndex + huffCount).map(::record))
        } else {
            null
        }
        val out = ByteArrayOutputStream(maxOf(textLength, 4096))
        val last = minOf(textRecords, offsets.size - 1)
        for (i in 1..last) {
            val rec = record(i)
            val trail = trailingSize(rec, extraFlags)
            val body = if (trail in 1..rec.size) rec.copyOfRange(0, rec.size - trail) else rec
            out.write(
                when {
                    huffReader != null -> huffReader.unpack(body)
                    compression == 2 -> palmDocDecompress(body)
                    else -> body
                },
            )
        }
        var all = out.toByteArray()
        if (textLength in 1 until all.size) all = all.copyOf(textLength)
        if (isKf8 && fdstIndex in 1 until offsets.size) {
            val f = record(fdstIndex)
            if (f.size >= 20 && ascii(f, 0, 4) == "FDST" && u32(f, 8) >= 1) {
                val start = u32(f, 12)
                val end = u32(f, 16)
                if (start in 0 until all.size && end > start) return all.copyOfRange(start, minOf(end, all.size))
            }
        }
        return all
    }

    fun html(): String = String(textBytes(), charset)

    /** 按记录序号取图片；不是图片（或越界）返回 null */
    fun imageRecord(index: Int): ByteArray? {
        if (index <= 0 || index >= offsets.size) return null
        val r = record(index)
        return if (imageType(r) != null) r else null
    }

    /** 封面：优先 EXTH 201 指定的那张，没有就用第一张图 */
    fun coverImage(): ByteArray? =
        (if (coverIndex > 0) imageRecord(coverIndex) else null)
            ?: (if (firstImage > 0) imageRecord(firstImage) else null)

    companion object {
        private val WIN1252: Charset = try { Charset.forName("windows-1252") } catch (_: Exception) { Charsets.ISO_8859_1 }

        fun open(file: File): MobiBook = parse(file.readBytes())

        /** 只读书名和作者（导入时用），读不了返回 null */
        fun readMeta(file: File): Pair<String?, String?>? = try {
            val b = open(file)
            b.title to b.authors.joinToString("、").ifBlank { null }
        } catch (_: Exception) {
            null
        }

        fun parse(data: ByteArray): MobiBook {
            if (data.size < 86) throw MobiException("文件不完整，不是有效的 MOBI / AZW3")
            val type = ascii(data, 60, 8)
            if (type != "BOOKMOBI" && type != "TEXtREAd") throw MobiException("不是 MOBI / AZW3 文件")
            val n = u16(data, 76)
            if (n < 2 || 78 + n * 8 > data.size) throw MobiException("文件不完整（记录表损坏）")
            val offsets = IntArray(n) { u32(data, 78 + it * 8) }
            for (i in 0 until n) {
                if (offsets[i] < 0 || offsets[i] > data.size || (i > 0 && offsets[i] < offsets[i - 1])) {
                    throw MobiException("文件不完整（记录位置不对）")
                }
            }
            val pdbName = ascii(data, 0, 32).substringBefore('\u0000').replace('_', ' ').trim()
            val o0 = offsets[0]
            if (o0 + 16 > data.size) throw MobiException("文件不完整（缺少头部）")
            val compression = u16(data, o0)
            val textLength = u32(data, o0 + 4)
            val textRecords = u16(data, o0 + 8)
            val encryption = u16(data, o0 + 12)

            var charset: Charset = WIN1252
            var firstImage = -1
            var extraFlags = 0
            var fileVersion = 0
            var fdst = -1
            var huffIndex = -1
            var huffCount = 0
            var fullName: String? = null
            val exth = HashMap<Int, MutableList<ByteArray>>()

            val hasMobi = type == "BOOKMOBI" && o0 + 0x84 <= data.size && ascii(data, o0 + 16, 4) == "MOBI"
            if (hasMobi) {
                val hl = u32(data, o0 + 20)
                charset = if (u32(data, o0 + 28) == 65001) Charsets.UTF_8 else WIN1252
                fileVersion = u32(data, o0 + 36)
                val fnOff = u32(data, o0 + 0x54)
                val fnLen = u32(data, o0 + 0x58)
                firstImage = u32(data, o0 + 0x6C)
                val exthFlags = u32(data, o0 + 0x80)
                if (compression == 17480 && o0 + 0x78 <= data.size) {
                    huffIndex = u32(data, o0 + 0x70)
                    huffCount = u32(data, o0 + 0x74)
                }
                if (hl >= 0xE4 && fileVersion >= 5 && o0 + 0xF4 <= data.size) extraFlags = u16(data, o0 + 0xF2)
                if (fileVersion >= 8 && o0 + 0xC8 <= data.size && u32(data, o0 + 0xC4) > 1) fdst = u32(data, o0 + 0xC0)
                if (fnLen in 1..4096 && fnOff > 0 && o0 + fnOff + fnLen <= data.size) {
                    fullName = String(data, o0 + fnOff, fnLen, charset).trim()
                }
                if (exthFlags and 0x40 != 0 && hl > 0) {
                    val e = o0 + 16 + hl
                    if (e + 12 <= data.size && ascii(data, e, 4) == "EXTH") {
                        val count = u32(data, e + 8)
                        var p = e + 12
                        for (k in 0 until count) {
                            if (p + 8 > data.size) break
                            val t = u32(data, p)
                            val l = u32(data, p + 4)
                            if (l < 8 || p + l > data.size) break
                            exth.getOrPut(t) { mutableListOf() }.add(data.copyOfRange(p + 8, p + l))
                            p += l
                        }
                    }
                }
            }
            fun exthText(t: Int) = exth[t].orEmpty().map { String(it, charset).trim() }.filter { it.isNotEmpty() }
            val title = exthText(503).firstOrNull() ?: fullName?.takeIf { it.isNotEmpty() } ?: pdbName.ifEmpty { null }
            val authors = exthText(100).distinct()
            val coverOff = exth[201]?.firstOrNull()?.takeIf { it.size >= 4 }?.let { u32(it, 0) } ?: -1
            val coverIndex = if (firstImage > 0 && coverOff >= 0) firstImage + coverOff else -1
            return MobiBook(
                data, offsets, title, authors, compression, textLength, textRecords, encryption, charset,
                if (firstImage in 1 until n) firstImage else -1, coverIndex, extraFlags, fileVersion >= 8, fdst,
                huffIndex, huffCount,
            )
        }

        /** 每个正文记录末尾的附加数据长度（由 extra flags 决定） */
        internal fun trailingSize(rec: ByteArray, flags: Int): Int {
            var num = 0
            var f = flags shr 1
            while (f != 0) {
                if (f and 1 != 0) num += backwardVarInt(rec, rec.size - num)
                f = f shr 1
            }
            if (flags and 1 != 0) {
                val idx = rec.size - num - 1
                if (idx >= 0) num += (rec[idx].toInt() and 0x3) + 1
            }
            return num
        }

        private fun backwardVarInt(rec: ByteArray, end: Int): Int {
            var result = 0
            var shift = 0
            var pos = end
            while (pos > 0) {
                val v = rec[pos - 1].toInt() and 0xFF
                result = result or ((v and 0x7F) shl shift)
                shift += 7
                pos--
                if (v and 0x80 != 0 || shift >= 28) break
            }
            return result
        }

        /** PalmDOC（LZ77 变体）解压 */
        internal fun palmDocDecompress(src: ByteArray): ByteArray {
            var out = ByteArray(maxOf(4096, src.size * 2))
            var n = 0
            fun put(b: Int) {
                if (n == out.size) out = out.copyOf(out.size * 2)
                out[n++] = b.toByte()
            }
            var i = 0
            while (i < src.size) {
                val c = src[i++].toInt() and 0xFF
                when {
                    c == 0 || c in 0x09..0x7F -> put(c)
                    c in 0x01..0x08 -> {
                        var k = c
                        while (k-- > 0 && i < src.size) put(src[i++].toInt() and 0xFF)
                    }
                    c >= 0xC0 -> { put(0x20); put(c xor 0x80) }
                    else -> {
                        if (i >= src.size) break
                        val v = (c shl 8) or (src[i++].toInt() and 0xFF)
                        val dist = (v shr 3) and 0x7FF
                        val len = (v and 7) + 3
                        if (dist == 0 || dist > n) continue
                        repeat(len) { put(out[n - dist].toInt() and 0xFF) }
                    }
                }
            }
            return out.copyOf(n)
        }

        /** 图片类型：返回（扩展名, MIME），不是图片返回 null */
        fun imageType(b: ByteArray): Pair<String, String>? = when {
            b.size > 3 && (b[0].toInt() and 0xFF) == 0xFF && (b[1].toInt() and 0xFF) == 0xD8 -> "jpg" to "image/jpeg"
            b.size > 8 && (b[0].toInt() and 0xFF) == 0x89 && ascii(b, 1, 3) == "PNG" -> "png" to "image/png"
            b.size > 6 && ascii(b, 0, 4) == "GIF8" -> "gif" to "image/gif"
            else -> null
        }

        /** kindle:embed:XXXX 里的 32 进制编号（0-9A-V） */
        fun base32(s: String): Int? {
            if (s.isEmpty() || s.length > 6) return null
            var v = 0
            for (ch in s.uppercase()) {
                val d = when (ch) {
                    in '0'..'9' -> ch - '0'
                    in 'A'..'V' -> ch - 'A' + 10
                    else -> return null
                }
                v = v * 32 + d
            }
            return v
        }

        internal fun u16(b: ByteArray, o: Int): Int =
            if (o + 2 > b.size || o < 0) 0 else ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

        internal fun u32(b: ByteArray, o: Int): Int =
            if (o + 4 > b.size || o < 0) -1
            else ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
                ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)

        internal fun ascii(b: ByteArray, o: Int, len: Int): String =
            if (o < 0 || o + len > b.size) "" else String(b, o, len, Charsets.ISO_8859_1)
    }
}

/** MOBI / AZW3 → EPUB 3（在手机上离线完成），之后交给现有的 Readium EPUB 阅读器 */
object MobiToEpub {

    fun convert(src: File, out: File, fallbackTitle: String = "", fallbackAuthor: String = ""): File {
        val book = MobiBook.open(src)
        val html = book.html()
        val images = LinkedHashMap<Int, EpubWriter.Image>()

        fun resolve(recIndex: Int): String? {
            images[recIndex]?.let { return it.href }
            val bytes = book.imageRecord(recIndex) ?: return null
            val (ext, mt) = MobiBook.imageType(bytes) ?: return null
            val href = "images/img$recIndex.$ext"
            images[recIndex] = EpubWriter.Image(href, mt, bytes)
            return href
        }

        val imageSrc: (Map<String, String>) -> String? = { attrs ->
            val ri = attrs["recindex"]?.trim()?.toIntOrNull()
            val s = attrs["src"]?.trim()
            when {
                book.firstImage <= 0 -> null
                ri != null && ri > 0 -> resolve(book.firstImage + ri - 1)
                s != null && s.startsWith("kindle:embed:") ->
                    MobiBook.base32(s.removePrefix("kindle:embed:").substringBefore('?'))
                        ?.takeIf { it > 0 }?.let { resolve(book.firstImage + it - 1) }
                else -> null
            }
        }

        val parts = if (book.isKf8) splitKf8(html) else html.split(Regex("(?i)<mbp:pagebreak[^>]*>"))
        val chapters = mutableListOf<EpubWriter.Chapter>()
        var carry = ""
        for (p in parts) {
            val body = carry + HtmlToXhtml.convert(p, imageSrc)
            if (HtmlToXhtml.plainText(body).length < 20 && !body.contains("<img")) {
                carry = body
                continue
            }
            carry = ""
            chapters += EpubWriter.Chapter(HtmlToXhtml.guessTitle(body) ?: "第 ${chapters.size + 1} 部分", body)
        }
        if (carry.isNotBlank() && HtmlToXhtml.plainText(carry).isNotEmpty()) {
            if (chapters.isEmpty()) chapters += EpubWriter.Chapter(HtmlToXhtml.guessTitle(carry) ?: "正文", carry)
            else chapters[chapters.size - 1] = chapters.last().let { it.copy(body = it.body + carry) }
        }
        if (chapters.isEmpty()) throw MobiException("没有从这本书里读到正文")

        val cover = book.coverImage()?.let { b ->
            MobiBook.imageType(b)?.let { (ext, mt) -> EpubWriter.Image("images/cover.$ext", mt, b, isCover = true) }
        }
        val title = book.title?.takeIf { it.isNotBlank() } ?: fallbackTitle.ifBlank { src.nameWithoutExtension }
        val author = book.authors.joinToString("、").ifBlank { fallbackAuthor }
        EpubWriter.write(out, "mobi-${src.length()}-${title.hashCode()}", title, author, chapters, listOfNotNull(cover) + images.values)
        return out
    }

    /** KF8：每个 HTML 文件（骨架 + 片段）从 <html 开始 */
    private fun splitKf8(html: String): List<String> {
        val idx = Regex("(?i)<html[\\s>]").findAll(html).map { it.range.first }.toList()
        if (idx.isEmpty()) return listOf(html)
        return idx.indices.map { k -> html.substring(idx[k], if (k + 1 < idx.size) idx[k + 1] else html.length) }
    }
}
