package com.booknext.app.voice

internal fun modelUrlCandidates(url: String): List<String> = when {
    url.startsWith("https://huggingface.co/") -> listOf(
        url.replaceFirst("https://huggingface.co/", "https://hf-mirror.com/"),
        url,
    )
    url.startsWith("https://github.com/") -> listOf(
        "https://gh-proxy.com/$url",
        "https://ghproxy.net/$url",
        url,
    )
    else -> listOf(url)
}
