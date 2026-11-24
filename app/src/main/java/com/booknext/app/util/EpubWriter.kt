package com.booknext.app.util

import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 写一个最小但规范的 EPUB 3（带 EPUB 2 的 toc.ncx，兼容老阅读器） */
object EpubWriter {

    /** [inToc] = false：只放进阅读顺序、不进目录（PDF 重排把一章按页切成几个文件时用） */
    data class Chapter(val title: String, val body: String, val inToc: Boolean = true)

    class Image(val href: String, val mediaType: String, val bytes: ByteArray, val isCover: Boolean = false)

    private const val CSS = """body { line-height: 1.7; margin: 0 0.4em; }
p { text-indent: 2em; margin: 0.35em 0; }
h1, h2, h3, h4 { text-align: center; text-indent: 0; margin: 1em 0 0.6em; }
img { max-width: 100%; height: auto; }
blockquote { margin: 0.6em 1.5em; }
"""

    fun write(
        out: File,
        uid: String,
        title: String,
        author: String,
        chapters: List<Chapter>,
        images: List<Image>,
        lang: String = "zh-CN",
        extraCss: String = "",
        /** 竖排书：spine 写 page-progression-direction="rtl" */
        rtl: Boolean = false,
    ): File {
        out.parentFile?.mkdirs()
        val tmp = File(out.path + ".tmp")
        val t = HtmlToXhtml.esc(title)
        val a = HtmlToXhtml.esc(author)
        ZipOutputStream(FileOutputStream(tmp)).use { z ->
            val mt = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            val e = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mt.size.toLong()
                compressedSize = mt.size.toLong()
                crc = CRC32().apply { update(mt) }.value
            }
            z.putNextEntry(e); z.write(mt); z.closeEntry()

            put(z, "META-INF/container.xml", """<?xml version="1.0" encoding="utf-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>
""")
            val modified = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
            val cover = images.firstOrNull { it.isCover }
            val opf = StringBuilder()
            opf.append("""<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid" xml:lang="$lang">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="uid">urn:booknext:${HtmlToXhtml.esc(uid)}</dc:identifier>
    <dc:title>$t</dc:title>
""")
            if (a.isNotBlank()) opf.append("    <dc:creator>$a</dc:creator>\n")
            opf.append("    <dc:language>$lang</dc:language>\n")
            opf.append("    <meta property=\"dcterms:modified\">$modified</meta>\n")
            if (cover != null) opf.append("    <meta name=\"cover\" content=\"cover-image\"/>\n")
            opf.append("  </metadata>\n  <manifest>\n")
            opf.append("    <item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n")
            opf.append("    <item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n")
            opf.append("    <item id=\"css\" href=\"style.css\" media-type=\"text/css\"/>\n")
            chapters.indices.forEach { i ->
                opf.append("    <item id=\"ch${i + 1}\" href=\"ch${i + 1}.xhtml\" media-type=\"application/xhtml+xml\"/>\n")
            }
            images.forEachIndexed { i, img ->
                if (img.isCover) {
                    opf.append("    <item id=\"cover-image\" href=\"${img.href}\" media-type=\"${img.mediaType}\" properties=\"cover-image\"/>\n")
                } else {
                    opf.append("    <item id=\"img${i + 1}\" href=\"${img.href}\" media-type=\"${img.mediaType}\"/>\n")
                }
            }
            opf.append("  </manifest>\n  <spine toc=\"ncx\"" + (if (rtl) " page-progression-direction=\"rtl\"" else "") + ">\n")
            chapters.indices.forEach { i -> opf.append("    <itemref idref=\"ch${i + 1}\"/>\n") }
            opf.append("  </spine>\n</package>\n")
            put(z, "OEBPS/content.opf", opf.toString())

            val nav = StringBuilder()
            nav.append(head("目录", lang, css = false))
            nav.append("<nav epub:type=\"toc\" id=\"toc\"><h1>目录</h1><ol>\n")
            chapters.forEachIndexed { i, c ->
                if (c.inToc) nav.append("<li><a href=\"ch${i + 1}.xhtml\">${HtmlToXhtml.esc(c.title)}</a></li>\n")
            }
            nav.append("</ol></nav>\n</body>\n</html>\n")
            put(z, "OEBPS/nav.xhtml", nav.toString())

            val ncx = StringBuilder()
            ncx.append("""<?xml version="1.0" encoding="utf-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
<head><meta name="dtb:uid" content="urn:booknext:${HtmlToXhtml.esc(uid)}"/></head>
<docTitle><text>$t</text></docTitle>
<navMap>
""")
            var order = 0
            chapters.forEachIndexed { i, c ->
                if (c.inToc) ncx.append("<navPoint id=\"np${i + 1}\" playOrder=\"${++order}\"><navLabel><text>${HtmlToXhtml.esc(c.title)}</text></navLabel><content src=\"ch${i + 1}.xhtml\"/></navPoint>\n")
            }
            ncx.append("</navMap>\n</ncx>\n")
            put(z, "OEBPS/toc.ncx", ncx.toString())
            put(z, "OEBPS/style.css", CSS + extraCss)

            chapters.forEachIndexed { i, c ->
                put(z, "OEBPS/ch${i + 1}.xhtml", head(c.title, lang, css = true) + c.body + "\n</body>\n</html>\n")
            }
            for (img in images) {
                z.putNextEntry(ZipEntry("OEBPS/" + img.href))
                z.write(img.bytes)
                z.closeEntry()
            }
        }
        if (out.exists()) out.delete()
        if (!tmp.renameTo(out)) {
            tmp.copyTo(out, overwrite = true)
            tmp.delete()
        }
        return out
    }

    private fun head(title: String, lang: String, css: Boolean): String =
        """<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="$lang" lang="$lang">
<head><meta charset="utf-8"/><title>${HtmlToXhtml.esc(title)}</title>${if (css) "<link rel=\"stylesheet\" type=\"text/css\" href=\"style.css\"/>" else ""}</head>
<body>
"""

    private fun put(z: ZipOutputStream, name: String, text: String) {
        z.putNextEntry(ZipEntry(name))
        z.write(text.toByteArray(Charsets.UTF_8))
        z.closeEntry()
    }
}
