#!/usr/bin/env python3
"""生成虚拟手机测试用的示例书（只用 Python 标准库）：
samples/ 下：sample.epub（含注释和插图）、vertical.epub（竖排）、trad.epub（繁体）、bilingual.epub（双语小样，220 段英文）、
pdfsample.pdf（文字版 6 页）、pdfscan.pdf（扫描版）、pdfenglish.pdf（英文两端对齐 + 脚注上标）、txtsample.txt、sample.mobi。"""
import os
import struct
import zipfile
import zlib

OUT = "samples"
os.makedirs(OUT, exist_ok=True)

CH1 = "第一章 开端"
CH2 = "第二章 风起"
PARA = "天下大势，分久必合，合久必分。这是 BookNext 虚拟手机测试用的示例正文。"


def png(w, h):
    """生成一张灰度渐变 + 方格的 PNG（只用标准库）"""
    raw = bytearray()
    for y in range(h):
        raw.append(0)
        for x in range(w):
            v = (x * 255 // max(w - 1, 1)) if ((x // 20 + y // 20) % 2) else 60
            raw += bytes((v, 120, 255 - v))
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(bytes(raw))) + chunk(b"IEND", b""))


def make_epub(path, title, lang, chapters, css="", rtl=False, image=False, ident=None):
    """chapters: [(章名, 正文 HTML)]；image=True 时第一章开头放一张插图（alt=示例插图）"""
    with zipfile.ZipFile(path, "w") as z:
        z.writestr(zipfile.ZipInfo("mimetype"), "application/epub+zip", compress_type=zipfile.ZIP_STORED)
        z.writestr("META-INF/container.xml",
                   '<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
                   '<rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>')
        items = "".join('<item id="c%d" href="c%d.xhtml" media-type="application/xhtml+xml"/>' % (i, i) for i in range(1, len(chapters) + 1))
        refs = "".join('<itemref idref="c%d"/>' % i for i in range(1, len(chapters) + 1))
        if image:
            items += '<item id="pic" href="pic.png" media-type="image/png"/>'
        if css:
            items += '<item id="css" href="style.css" media-type="text/css"/>'
        z.writestr("OEBPS/content.opf",
                   '<?xml version="1.0" encoding="utf-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">'
                   '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">%s</dc:identifier>'
                   '<dc:title>%s</dc:title><dc:creator>测试作者</dc:creator><dc:language>%s</dc:language>'
                   '<meta property="dcterms:modified">2026-01-01T00:00:00Z</meta></metadata>'
                   '<manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>%s</manifest>'
                   '<spine%s>%s</spine></package>'
                   % (ident or ("booknext-" + str(abs(hash(title)))), title, lang, items,
                      ' page-progression-direction="rtl"' if rtl else "", refs))
        link = '<link rel="stylesheet" type="text/css" href="style.css"/>' if css else ""
        page = ('<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="%s">'
                '<head><title>{t}</title>%s</head><body>{b}</body></html>') % (lang, link)
        toc = "".join('<li><a href="c%d.xhtml">%s</a></li>' % (i, c[0]) for i, c in enumerate(chapters, 1))
        z.writestr("OEBPS/nav.xhtml", page.format(t="目录", b='<nav epub:type="toc"><ol>%s</ol></nav>' % toc))
        for i, (name, body) in enumerate(chapters, 1):
            pic = '<p><img src="pic.png" alt="示例插图" style="width:60%"/></p>' if (image and i == 1) else ""
            z.writestr("OEBPS/c%d.xhtml" % i, page.format(t=name, b="<h2>%s</h2>%s%s" % (name, pic, body)))
        if image:
            z.writestr("OEBPS/pic.png", png(240, 160))
        if css:
            z.writestr("OEBPS/style.css", css)


def epub(path):
    """主测试书：两章，第一章开头有注释链接和插图（测注释弹窗、看大图）"""
    note = ('<p>开篇第一句话<a epub:type="noteref" href="#fn1" id="r1">〔注一〕</a>，后面是正文。</p>'
            '<aside epub:type="footnote" id="fn1"><p>这是注释内容：注释弹窗测试。</p></aside>')
    make_epub(path, "测试电子书", "zh-CN",
              [(CH1, note + ("<p>%s</p>" % PARA) * 40), (CH2, ("<p>%s</p>" % PARA) * 40)],
              image=True, ident="booknext-sample")


BPARA = ("The old lighthouse keeper climbed the stairs every evening, counting each step as if it were a promise. "
         "Below him the harbour lights came on one by one, and the sea kept its own slow time.")


def epub_bilingual(path):
    """第 4 轮 C0 双语小样：第 1 章约 220 段英文（含小标题、列表、引用），测给一整章加译文的耗时和划线、位置；
    第 2 章短一些，测翻页到新一章时也会加译文。每段开头带编号（P001…），日志里好认是哪一段"""
    body = []
    for i in range(1, 221):
        if i % 40 == 1:
            body.append("<h3>Part %d</h3>" % (i // 40 + 1))
        if i == 60:
            body.append("<ul><li>First list item about the harbour.</li><li>Second list item about the tide.</li></ul>")
        if i == 90:
            body.append("<blockquote>A quoted line: the sea remembers everything.</blockquote>")
        body.append("<p>P%03d. %s</p>" % (i, BPARA))
    ch2 = "".join("<p>Q%03d. %s</p>" % (i, BPARA) for i in range(1, 31))
    make_epub(path, "Bilingual Probe", "en",
              [("Chapter One", "".join(body)), ("Chapter Two", ch2)], ident="booknext-bilingual")


VPARA = "公元2026年11月24日，“竖排”测试开始。BookNext 支持从右往左翻页，标点、数字12和英文都要正确显示。"


def epub_vertical(path):
    """竖排书：OPF 从右往左 + CSS vertical-rl，首次打开应自动竖排"""
    css = "html{writing-mode:vertical-rl;-epub-writing-mode:vertical-rl;}"
    make_epub(path, "竖排测试书", "zh-CN",
              [("第一回 竖排", ("<p>%s</p>" % VPARA) * 30), ("第二回 翻页", ("<p>%s</p>" % VPARA) * 30)],
              css=css, rtl=True, ident="booknext-vertical")


TPARA = "圖書館裡有很多書。他的頭髮很長，這個國家的經濟發展很快。以後皇后會來參觀，軟體和記憶體都準備好了。"


def epub_trad(path):
    """繁体书（横排）：首次打开应提示「这本书是繁体，要转成简体吗？」"""
    make_epub(path, "繁體測試書", "zh-TW",
              [("第一章 圖書館", ("<p>%s</p>" % TPARA) * 40), ("第二章 發展", ("<p>%s</p>" % TPARA) * 40)],
              ident="booknext-trad")


def pdf_doc(path, pages, xobjects=None):
    """通用 PDF：pages = [内容流 bytes]；xobjects = {名字: (宽, 高, 灰度像素 bytes)} 所有页共用"""
    objs = {}
    n = [0]

    def add(body):
        n[0] += 1
        objs[n[0]] = body
        return n[0]
    cat = add(None)
    pages_id = add(None)
    font = add(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
    bold = add(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>")
    xo = {}
    for name, (w, h, pix) in (xobjects or {}).items():
        data = zlib.compress(pix)
        xo[name] = add(b"<< /Type /XObject /Subtype /Image /Width %d /Height %d /ColorSpace /DeviceGray /BitsPerComponent 8 /Filter /FlateDecode /Length %d >>\nstream\n" % (w, h, len(data)) + data + b"\nendstream")
    xres = b"".join(b"/%s %d 0 R " % (k.encode(), v) for k, v in xo.items())
    kids = []
    for c in pages:
        cid = add(b"<< /Length %d >>\nstream\n" % len(c) + c + b"\nendstream")
        res = b"<< /Font << /F1 %d 0 R /F2 %d 0 R >> %s>>" % (font, bold, (b"/XObject << " + xres + b">> ") if xres else b"")
        kids.append(add(b"<< /Type /Page /Parent %d 0 R /MediaBox [0 0 612 792] /Contents %d 0 R /Resources %s >>" % (pages_id, cid, res)))
    objs[cat] = b"<< /Type /Catalog /Pages %d 0 R >>" % pages_id
    objs[pages_id] = b"<< /Type /Pages /Kids [%s] /Count %d >>" % (b" ".join(b"%d 0 R" % k for k in kids), len(kids))
    out = bytearray(b"%PDF-1.4\n")
    offs = {}
    for i in range(1, n[0] + 1):
        offs[i] = len(out)
        out += b"%d 0 obj\n" % i + objs[i] + b"\nendobj\n"
    xref = len(out)
    out += b"xref\n0 %d\n0000000000 65535 f \n" % (n[0] + 1)
    for i in range(1, n[0] + 1):
        out += b"%010d 00000 n \n" % offs[i]
    out += b"trailer\n<< /Size %d /Root %d 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (n[0] + 1, cat, xref)
    open(path, "wb").write(out)


WORDS = ("reading is a quiet conversation between the writer and the reader where every line carries a small piece "
         "of meaning that slowly builds into a larger picture of the world and our place in it").split()


def pdf(path):
    """文字版 PDF：6 页，每页有页眉、页码，第 1、4 页有大字号标题，段落跨行，应默认进电子书形态"""
    pages = []
    wi = 0
    for p in range(1, 7):
        ops = [b"BT /F1 9 Tf 72 760 Td (BookNext Sample Report) Tj ET",
               b"BT /F1 9 Tf 300 30 Td (- %d -) Tj ET" % p]
        y = 720
        if p in (1, 4):
            ops.append(b"BT /F2 20 Tf 72 %d Td (Chapter %s) Tj ET" % (y, b"One" if p == 1 else b"Two"))
            y -= 40
        line_no = 0
        while y > 70:
            words = []
            while len(" ".join(words)) < 86:
                words.append(WORDS[wi % len(WORDS)])
                wi += 1
            line_no += 1
            last = line_no % 6 == 0
            text = " ".join(words) + ("." if last else "")
            ops.append(b"BT /F1 11 Tf 72 %d Td (%s) Tj ET" % (y, text.encode()))
            y -= 16 if not last else 26
        pages.append(b"\n".join(ops))
    pdf_doc(path, pages)


# Helvetica 字宽（每 1000 单位，和 PDF 标准 14 字体一致），用来逐词定位
HELV = {c: w for c, w in zip(
    "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.,;:-'?!()",
    [556, 556, 500, 556, 556, 278, 556, 556, 222, 222, 500, 222, 833, 556, 556, 556, 556, 333, 500, 278, 556, 500, 722, 500, 500, 500,
     667, 667, 722, 722, 667, 611, 778, 722, 278, 500, 667, 556, 833, 722, 778, 667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611,
     556, 556, 556, 556, 556, 556, 556, 556, 556, 556, 278, 278, 278, 278, 333, 191, 556, 278, 333, 333])}


def helv_width(s, size):
    return sum(HELV.get(c, 556) for c in s) * size / 1000.0


EN_PARAS = [
    "Over the following decade the franchise model grew four-fold, with new stores opening almost everywhere.{6} "
    "Franchised outlets were cheaper to run than company stores, and owners worked harder because the profits were their own.",
    "Much of the early advantage was lost. However, the company kept its brand, its suppliers and its training system, "
    "and those proved harder to copy than anyone expected in 2000.{7} Competitors bought the buildings but not the habits.",
    "Critics argued for a sweeping reform. The fact is, Japan had already tried a version of it; the results were mixed: "
    "costs fell, quality slipped, and customers noticed within a year. Why did nobody learn from that? Nobody asked.",
]


def pdf_english(path):
    """英文 PDF（第 3 轮英文排版修复的复测样本）：两页，两端对齐。
    - 每个词单独定位、没有空格字符，词距只有 0.17 倍字号（两端对齐被压窄的样子），标点后面也一样窄：
      修复前会粘成 four-fold,with、lost.However、reform.The、is,Japan；
    - 脚注编号 {6}{7} 用 7 号字、基线抬高 4 点紧跟在词后面：修复后应变成上标 ⁶ ⁷，而不是混进正文；
    - 期望的电子书：lang=en，CSS 有 text-align: justify 和 hyphens: auto。"""
    size, left, right = 11.0, 72.0, 540.0
    gap = 0.17 * size
    pages, ops = [], []
    y = 720

    def new_page():
        nonlocal ops, y
        if ops:
            pages.append(b"\n".join(ops))
        n = len(pages) + 1
        ops = [b"BT /F1 9 Tf 72 760 Td (English Layout Sample) Tj ET", b"BT /F1 9 Tf 300 30 Td (- %d -) Tj ET" % n]
        y = 720

    new_page()
    ops.append(b"BT /F2 20 Tf 72 %d Td (Chapter One) Tj ET" % y)
    y -= 40
    for rep in range(4):
        if rep == 2:
            # 第二章另起一页
            new_page()
            ops.append(b"BT /F2 20 Tf 72 %d Td (Chapter Two) Tj ET" % y)
            y -= 40
        for para in EN_PARAS:
            tokens = para.split(" ")
            line = []
            width = 0.0

            def flush(last):
                nonlocal y
                x = left
                # 两端对齐：除段末行外把剩余宽度平均分到词距里（但不超过 0.2 倍字号，保持「很窄」）
                words = [w for w, _ in line]
                natural = sum(helv_width(w.split("{")[0], size) for w in words)
                g = gap if last or len(words) < 2 else min(0.2 * size, max(gap, (right - left - natural) / (len(words) - 1)))
                for w, _ in line:
                    base, _, note = w.partition("{")
                    ops.append(b"BT /F1 %d Tf %.2f %d Td (%s) Tj ET" % (int(size), x, y, base.encode()))
                    x += helv_width(base, size)
                    if note:
                        num = note.rstrip("}")
                        ops.append(b"BT /F1 7 Tf %.2f %d Td (%s) Tj ET" % (x + 0.4, y + 4, num.encode()))
                        x += helv_width(num, 7) + 0.4
                    x += g
                y -= 16 if not last else 26

            for tok in tokens:
                w = helv_width(tok.split("{")[0], size)
                if line and width + gap + w > right - left:
                    flush(False)
                    line, width = [], 0.0
                    if y < 70:
                        new_page()
                line.append((tok, w))
                width += (gap if len(line) > 1 else 0) + w
            if line:
                flush(True)
                if y < 70:
                    new_page()
    pages.append(b"\n".join(ops))
    pdf_doc(path, pages)


def pdf_scan(path):
    """扫描版 PDF：3 页只有图片、没有文字层，切换「电子书」按钮应置灰"""
    w, h = 300, 390
    pix = bytes(((x // 15 + y // 15) % 2) * 150 + 90 for y in range(h) for x in range(w))
    pages = [b"q 540 0 0 700 36 46 cm /Im1 Do Q" for _ in range(3)]
    pdf_doc(path, pages, {"Im1": (w, h, pix)})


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
epub_vertical(os.path.join(OUT, "vertical.epub"))
epub_trad(os.path.join(OUT, "trad.epub"))
epub_bilingual(os.path.join(OUT, "bilingual.epub"))
pdf(os.path.join(OUT, "pdfsample.pdf"))
pdf_scan(os.path.join(OUT, "pdfscan.pdf"))
pdf_english(os.path.join(OUT, "pdfenglish.pdf"))
txt(os.path.join(OUT, "txtsample.txt"))
mobi(os.path.join(OUT, "sample.mobi"))
for f in sorted(os.listdir(OUT)):
    print(f, os.path.getsize(os.path.join(OUT, f)))
