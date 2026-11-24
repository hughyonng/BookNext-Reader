#!/usr/bin/env python3
"""生成虚拟手机测试用的示例书（只用 Python 标准库）：samples/ 下的 EPUB、PDF、TXT、MOBI 各一本。"""
import os
import struct
import zipfile

OUT = "samples"
os.makedirs(OUT, exist_ok=True)

CH1 = "第一章 开端"
CH2 = "第二章 风起"
PARA = "天下大势，分久必合，合久必分。这是 BookNext 虚拟手机测试用的示例正文。"


def epub(path):
    with zipfile.ZipFile(path, "w") as z:
        z.writestr(zipfile.ZipInfo("mimetype"), "application/epub+zip", compress_type=zipfile.ZIP_STORED)
        z.writestr("META-INF/container.xml",
                   '<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
                   '<rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>')
        z.writestr("OEBPS/content.opf",
                   '<?xml version="1.0" encoding="utf-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">'
                   '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">booknext-sample</dc:identifier>'
                   '<dc:title>测试电子书</dc:title><dc:creator>测试作者</dc:creator><dc:language>zh-CN</dc:language>'
                   '<meta property="dcterms:modified">2026-01-01T00:00:00Z</meta></metadata>'
                   '<manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
                   '<item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="c2.xhtml" media-type="application/xhtml+xml"/></manifest>'
                   '<spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>')
        page = ('<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">'
                '<head><title>{t}</title></head><body>{b}</body></html>')
        z.writestr("OEBPS/nav.xhtml", page.format(t="目录", b='<nav epub:type="toc"><ol><li><a href="c1.xhtml">%s</a></li><li><a href="c2.xhtml">%s</a></li></ol></nav>' % (CH1, CH2)))
        z.writestr("OEBPS/c1.xhtml", page.format(t=CH1, b="<h2>%s</h2>%s" % (CH1, ("<p>%s</p>" % PARA) * 40)))
        z.writestr("OEBPS/c2.xhtml", page.format(t=CH2, b="<h2>%s</h2>%s" % (CH2, ("<p>%s</p>" % PARA) * 40)))


def pdf(path):
    content = b"BT /F1 24 Tf 72 720 Td (BookNext PDF Sample) Tj ET"
    objs = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
        b"<< /Length %d >>\nstream\n" % len(content) + content + b"\nendstream",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    ]
    out = bytearray(b"%PDF-1.4\n")
    offs = []
    for i, o in enumerate(objs, 1):
        offs.append(len(out))
        out += b"%d 0 obj\n" % i + o + b"\nendobj\n"
    xref = len(out)
    out += b"xref\n0 %d\n0000000000 65535 f \n" % (len(objs) + 1)
    for o in offs:
        out += b"%010d 00000 n \n" % o
    out += b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objs) + 1, xref)
    open(path, "wb").write(out)


def txt(path):
    body = "%s\n%s\n\n%s\n%s\n" % (CH1, "\n".join([PARA] * 30), CH2, "\n".join([PARA] * 30))
    open(path, "w", encoding="utf-8").write(body)


def mobi(path):
    """最小的 MOBI 6：不压缩、UTF-8、EXTH 里写书名和作者、mbp:pagebreak 分章"""
    html = ("<html><head><title>x</title></head><body><h2>%s</h2>%s<mbp:pagebreak/><h2>%s</h2>%s</body></html>"
            % (CH1, ("<p>%s</p>" % PARA) * 40, CH2, ("<p>%s</p>" % PARA) * 40)).encode("utf-8")
    recs = [html[i:i + 4096] for i in range(0, len(html), 4096)]
    title, author = "测试MOBI".encode("utf-8"), "测试作者".encode("utf-8")

    def ex(t, p):
        return struct.pack(">II", t, len(p) + 8) + p
    exth_body = ex(503, title) + ex(100, author)
    exth = b"EXTH" + struct.pack(">II", 12 + len(exth_body), 2) + exth_body
    exth += b"\0" * (-len(exth) % 4)
    hl = 0xE8
    mob = bytearray(hl)

    def put(at, b):
        mob[at - 16:at - 16 + len(b)] = b
    put(0x10, b"MOBI"); put(0x14, struct.pack(">I", hl)); put(0x18, struct.pack(">I", 2))
    put(0x1C, struct.pack(">I", 65001)); put(0x24, struct.pack(">I", 6))
    put(0x6C, struct.pack(">I", 0xFFFFFFFF)); put(0x80, struct.pack(">I", 0x40))
    palm = struct.pack(">HHIHHHH", 1, 0, len(html), len(recs), 4096, 0, 0)
    put(0x54, struct.pack(">I", len(palm) + hl + len(exth))); put(0x58, struct.pack(">I", len(title)))
    rec0 = palm + bytes(mob) + exth + title + b"\0\0"
    records = [rec0] + recs
    head = bytearray(78)
    head[0:8] = b"testmobi"
    head[60:68] = b"BOOKMOBI"
    head[76:78] = struct.pack(">H", len(records))
    out = bytearray(head)
    off = 78 + len(records) * 8 + 2
    for i, r in enumerate(records):
        out += struct.pack(">II", off, i * 2)
        off += len(r)
    out += b"\0\0"
    for r in records:
        out += r
    open(path, "wb").write(out)


epub(os.path.join(OUT, "sample.epub"))
pdf(os.path.join(OUT, "pdfsample.pdf"))
txt(os.path.join(OUT, "txtsample.txt"))
mobi(os.path.join(OUT, "sample.mobi"))
for f in sorted(os.listdir(OUT)):
    print(f, os.path.getsize(os.path.join(OUT, f)))
