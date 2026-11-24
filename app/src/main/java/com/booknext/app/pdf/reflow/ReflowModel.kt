package com.booknext.app.pdf.reflow

/*
 * PDF 重排（把 PDF 变成可调字号的电子书）用到的数据结构。
 *
 * 思路借鉴开源阅读器 LightRead（github.com/yzfly/LightRead，AGPL-3.0）的 pdf-reflow 设计文档：
 * 只借鉴「怎么判断」的规则和阈值，代码是按我们自己的数据结构用 Kotlin 重新写的，没有复制它的源码。
 *
 * 坐标一律用 PDF 的点（1/72 英寸），原点在页面左上角，y 向下增大。
 */

/** 一行里样式相同的一段文字 */
data class RSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val mono: Boolean = false,
)

/** 一行文字（同一条基线、中间没有大空隙的字） */
data class RLine(
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
    /** 这一行最常见的字号 */
    val size: Float,
    val spans: List<RSpan>,
) {
    val text: String get() = spans.joinToString("") { it.text }
    val width: Float get() = x1 - x0
    /** 去掉空白后整行都是粗体 */
    val allBold: Boolean get() = spans.filter { it.text.isNotBlank() }.let { s -> s.isNotEmpty() && s.all { it.bold } }
    val allMono: Boolean get() = spans.filter { it.text.isNotBlank() }.let { s -> s.isNotEmpty() && s.all { it.mono } }
}

/** 页面上的一块区域（图片、表格等，按图片原样裁出来） */
data class RRect(val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
    val width: Float get() = x1 - x0
    val height: Float get() = y1 - y0
    val area: Float get() = (width.coerceAtLeast(0f)) * (height.coerceAtLeast(0f))
    fun contains(l: RLine, slack: Float = 2f): Boolean =
        l.x0 >= x0 - slack && l.x1 <= x1 + slack && l.y0 >= y0 - slack && l.y1 <= y1 + slack
    fun union(o: RRect) = RRect(minOf(x0, o.x0), minOf(y0, o.y0), maxOf(x1, o.x1), maxOf(y1, o.y1))
}

/** 从 PDF 里取出来的一页 */
data class RawPage(
    val index: Int,
    val width: Float,
    val height: Float,
    val lines: List<RLine>,
    val images: List<RRect> = emptyList(),
    /** 竖排字符数（用来判断竖排书） */
    val verticalChars: Int = 0,
)

enum class BlockKind { H, P, LI, PRE, CAPTION, FIGURE }

/** 重排后的一块内容：标题、段落、列表项、代码、图注、图 */
data class Block(
    val kind: BlockKind,
    val page: Int,
    /** 在页面上的纵向位置（0～1），用来在原版和电子书之间对齐 */
    val y: Float,
    val spans: List<RSpan> = emptyList(),
    val level: Int = 0,
    /** FIGURE：要从原页面上裁出来的区域 */
    val rect: RRect? = null,
) {
    val text: String get() = spans.joinToString("") { it.text }
}

/** 整本书的排版统计：正文字号、行距、标题字号 */
data class BookMetrics(
    val bodySize: Float,
    val pitch: Float,
    /** 从大到小，下标 0 是一级标题 */
    val headingSizes: List<Float>,
)

/** PDF 书签（目录）里的一项 */
data class OutlineItem(val title: String, val page: Int, val level: Int)

/** 判定结果：只有 TEXT 默认用电子书形态打开 */
enum class PdfKind(val label: String, val canReflow: Boolean) {
    TEXT("文字版", true),
    SPARSE("文字很少", true),
    VERTICAL("竖排", true),
    IMAGE("图片为主", true),
    GARBLED("文字层是乱码", false),
    SCAN("扫描版", false),
}

/** 一章：标题 + 若干块；电子书里一章可能再按页切成几个文件 */
data class RChapter(val title: String, val blocks: List<Block>)

/** 电子书里的一个文件（spine 里的一项） */
data class RSection(
    val title: String,
    val inToc: Boolean,
    val startPage: Int,
    val blocks: List<Block>,
)
