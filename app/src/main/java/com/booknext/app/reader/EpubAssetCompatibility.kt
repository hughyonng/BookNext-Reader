package com.booknext.app.reader

import java.util.Locale
import org.readium.r2.shared.util.Try
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.asset.Asset
import org.readium.r2.shared.util.asset.ContainerAsset
import org.readium.r2.shared.util.format.Specification
import org.readium.r2.shared.util.resource.TransformingContainer
import org.readium.r2.shared.util.resource.TransformingResource

/**
 * Readium 3.1.2 rejects XHTML with a self-closing `<head/>`, although that
 * form is valid XML. Normalize only that structural tag before parsing.
 */
internal object EpubXhtml {
    private val selfClosingHead = Regex("""<head(\s[^<>]*?)?\s*/>""", RegexOption.IGNORE_CASE)
    private val bodyStart = Regex("""<body(?:\s|>)""", RegexOption.IGNORE_CASE)

    fun repair(bytes: ByteArray): ByteArray {
        // Latin-1 maps every byte to one code point and back unchanged, so
        // non-ASCII chapter text and the original encoding remain untouched.
        val source = bytes.toString(Charsets.ISO_8859_1)
        val headStart = source.indexOf("<head", ignoreCase = true)
        if (headStart < 0) return bytes

        val body = bodyStart.find(source)
        if (body != null && headStart > body.range.first) return bytes

        val match = selfClosingHead.find(source, headStart)
        if (match == null || match.range.first != headStart) return bytes

        val attributes = match.groups[1]?.value.orEmpty()
        val repaired = source.replaceRange(
            match.range,
            "<head$attributes></head>",
        )
        return repaired.toByteArray(Charsets.ISO_8859_1)
    }
}

/**
 * Adds narrow EPUB compatibility transforms that must run before Readium's
 * parser reads individual spine resources.
 */
internal fun Asset.withEpubCompatibility(): Asset {
    if (this !is ContainerAsset || !format.conformsTo(Specification.Epub)) {
        return this
    }

    val compatibleContainer = TransformingContainer(container) { url, resource ->
        if (url.isHtmlResource()) {
            TransformingResource(resource) { bytes ->
                Try.success(EpubXhtml.repair(bytes))
            }
        } else {
            resource
        }
    }
    return ContainerAsset(format, compatibleContainer)
}

/**
 * 是否是章节正文资源（HTML/XHTML）。[BilingualAssetTransform] 里的锚点注入同样需要这个判断，
 * 两处共用同一份实现，避免「是否算 HTML 资源」出现两套互相不一致的口径。
 */
internal fun Url.isHtmlResource(): Boolean {
    val path = toString()
        .substringBefore('#')
        .substringBefore('?')
        .lowercase(Locale.ROOT)
    return path.endsWith(".html") ||
        path.endsWith(".htm") ||
        path.endsWith(".xhtml")
}
