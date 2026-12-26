package com.booknext.app.offline

import java.util.Locale

/** 一个下载源（按顺序尝试，前一个失败自动换下一个） */
data class ModelSource(val name: String, val url: String)

/** 给用户看的下载页面（说明页里列出来，可复制、可点开） */
data class ModelPage(val name: String, val url: String)

/**
 * 模型文件格式：离线翻译只认 .gguf（llama.cpp），本机 AI 只认 .litertlm（LiteRT-LM）。
 * 导入时扩展名不对的直接跳过，不会拿错文件去加载。
 */
enum class ModelFormat(val ext: String, val label: String) {
    GGUF(".gguf", "GGUF（llama.cpp）"),
    LITERTLM(".litertlm", "LiteRT-LM"),
    DICT(".db", "\u79bb\u7ebf\u8bcd\u5178\u6570\u636e\uff08SQLite\uff09"),
}

/**
 * 离线翻译模型和本机 AI 模型共用的描述（纯数据）：下载、导入、校验、说明页都只认这几项。
 * - [sizeBytes] 和 [sha256] 来自魔搭 / Hugging Face 的文件列表，下载完、导入时都要对上才启用；
 * - [recommended] 默认推荐的那个（说明页里标「推荐」）。
 */
interface ModelSpec {
    val id: String
    val label: String
    val note: String
    val fileName: String
    val sizeBytes: Long
    val sha256: String
    val sources: List<ModelSource>
    val pages: List<ModelPage>
    val format: ModelFormat
    val recommended: Boolean
    val available: Boolean
    val unavailableReason: String

    /** 显示用的大小，例如「约 1.3 GB」 */
    val sizeText: String get() = ModelSizes.gbText(sizeBytes)

    /** 下载或导入时建议空出来的空间：文件本身再多留 200 MB；只用来提示，不拦截 */
    val needSpaceBytes: Long get() = sizeBytes + ModelSizes.SPACE_MARGIN
}

object ModelSizes {
    const val SPACE_MARGIN = 200L * 1024 * 1024

    fun gbText(bytes: Long): String {
        val gb = bytes / (1024.0 * 1024 * 1024)
        return if (gb >= 1) String.format(Locale.ROOT, "约 %.1f GB", gb) else "约 ${bytes / (1024 * 1024)} MB"
    }

    /** 「3,659,530,240 字节」：说明页里给精确大小，方便和网页上的对照 */
    fun exactBytes(bytes: Long): String = String.format(Locale.ROOT, "%,d 字节", bytes)
}
