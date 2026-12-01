package com.booknext.app.reader

import com.booknext.app.ui.reader.epub.BilingualAnchorWriter
import org.readium.r2.shared.util.Try
import org.readium.r2.shared.util.asset.Asset
import org.readium.r2.shared.util.asset.ContainerAsset
import org.readium.r2.shared.util.format.Specification
import org.readium.r2.shared.util.resource.TransformingContainer
import org.readium.r2.shared.util.resource.TransformingResource

/**
 * D6～D7 重新设计（阶段四）：在 Readium 解析章节资源之前，把稳定锚点写进每个 HTML/XHTML
 * 资源的字节里（注入逻辑见 [BilingualAnchorWriter]）。这是整套新架构的关键一步——锚点从
 * 「运行时现算」变成「资源本身自带」，往后不管翻页多少次、WebView 重建多少次、退出重进多少
 * 次，Readium 解析出来的都是同一份已经带锚点的字节，不需要再猜「这是第几段/第几句」。
 *
 * 实现方式照抄 [withEpubCompatibility] 用的官方改写点（`TransformingContainer` +
 * `TransformingResource`，Readium 3.1.2 官方注释写明用于「注入 CSS/JS、修正内容」）。调用顺序
 * 上必须排在 `withEpubCompatibility()` 之后——先把自闭合 `<head/>` 这类不规范写法修好，锚点
 * 注入器基于的标签扫描才不会被这类畸形标签带偏。
 *
 * 这一步对所有书籍、所有阅读会话一律生效（不按「是否开启双语」开关挂钩），原因：
 * 1. 设计原则要求锚点「只算一次、写进资源本身」——如果只在双语模式开启时才注入，用户阅读
 *    过程中临时切换双语模式会导致本次会话已经打开的 Publication 没有锚点，需要重新打开书籍
 *    才能生效，徒增复杂度，也违背「身份稳定」的初衷；
 * 2. 成本很低：对没有命中任何块级标签的资源，[BilingualAnchorWriter.inject] 会立即返回原始
 *    内容（`edits.isEmpty()` 时的早退路径），对命中的资源也只是一次性的正则扫描，量级和同一
 *    管线里已经在跑的 [EpubXhtml.repair] 类似，不会造成可感知的翻页/打开延迟；
 * 3. 注入只新增属性和（纯文本场景下的）包裹 `<span>`，不改变可见文字、不影响现有基于标签
 *    剥离的文本提取逻辑——搜索索引和 TTS 文本提取用的 `<[^>]+>` 正则是整个标签一起替换成
 *    空格、再折叠连续空白，新增的包裹标签不会产生额外的可见字符或残留空白。
 */
internal fun Asset.withBilingualAnchors(): Asset {
    if (this !is ContainerAsset || !format.conformsTo(Specification.Epub)) {
        return this
    }

    val anchoredContainer = TransformingContainer(container) { url, resource ->
        if (url.isHtmlResource()) {
            val resourcePath = resourcePathOf(url.toString())
            TransformingResource(resource) { bytes ->
                Try.success(transformBilingualResourceBytes(resourcePath, bytes))
            }
        } else {
            resource
        }
    }
    return ContainerAsset(format, anchoredContainer)
}

/**
 * 去掉 fragment（`#...`）和 query（`?...`）之后的资源路径字符串，作为锚点里的 resourcePath。
 * 拆成纯字符串函数方便单测，不需要构造真实的 Readium `Url`对象。
 */
internal fun resourcePathOf(urlString: String): String =
    urlString.substringBefore('#').substringBefore('?')

/**
 * 对单个章节资源的字节做锚点注入：UTF-8 解码 → [BilingualAnchorWriter.inject] → UTF-8 编码回
 * 字节。拆成独立的纯函数（输入输出都是 ByteArray/String，不触碰 Readium 的 Asset/Container/
 * Resource 类型）方便单测直接覆盖「字节层面的编解码」这一步——[BilingualAnchorWriterTest] 只
 * 测过操作 Kotlin `String`，没有覆盖「真实资源字节」这一层。
 *
 * 任何异常（`inject` 内部异常，例如 resourcePath 校验失败）都会被吞掉、原样返回输入字节——
 * 不让单个异常资源拖垮整本书的打开；锚点缺失的后果只是该资源在句模式下退回段级显示，不是
 * 致命错误。`bytes.toString(Charsets.UTF_8)` 本身对非法字节序列是宽容的（替换字符，不抛异
 * 常），这里的 `runCatching` 主要防的是 `inject` 自身的校验异常。
 */
internal fun transformBilingualResourceBytes(resourcePath: String, bytes: ByteArray): ByteArray =
    runCatching {
        val html = bytes.toString(Charsets.UTF_8)
        BilingualAnchorWriter.inject(resourcePath, html).html.toByteArray(Charsets.UTF_8)
    }.getOrDefault(bytes)
