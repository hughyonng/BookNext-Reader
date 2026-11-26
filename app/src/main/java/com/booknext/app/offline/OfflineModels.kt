package com.booknext.app.offline

/** 一个下载源（按顺序尝试，前一个失败自动换下一个） */
data class ModelSource(val name: String, val url: String)

/**
 * 离线翻译模型（纯数据，换模型只改这个文件和 .github/llama-cpp.ref）。
 * 数据来自魔搭 / Hugging Face 的文件列表（2026-11-26 核对，见 开发进度.md「第四批」）。
 * - [llamaRef]：这个模型需要的 llama.cpp 版本（仓库 + 提交），必须等于编进安装包的 [OfflineModels.BUILT_LLAMA_REF] 才能用；
 * - [minRamBytes]：建议的可用内存。只用来在加载失败时给出友好说明，不拦着用户加载（用户手机都是 16 GB 内存）；
 * - [contextTokens]：推理上下文长度（官方上限 8192，手机上取 4096；长文会自动分段）。
 */
data class OfflineModel(
    val id: String,
    val label: String,
    val note: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val sources: List<ModelSource>,
    val llamaRef: String,
    val minRamBytes: Long,
    val contextTokens: Int,
    val available: Boolean = true,
    val unavailableReason: String = "",
) {
    /** 显示用的大小，例如「约 1.3 GB」 */
    val sizeText: String get() = gbText(sizeBytes)

    /** 下载时建议空出来的空间：文件本身再多留 200 MB（下载、校验时还有临时数据）；只用来提示，不拦截 */
    val needSpaceBytes: Long get() = sizeBytes + SPACE_MARGIN

    companion object {
        const val SPACE_MARGIN = 200L * 1024 * 1024

        fun gbText(bytes: Long): String {
            val gb = bytes / (1024.0 * 1024 * 1024)
            return if (gb >= 1) String.format(java.util.Locale.ROOT, "约 %.1f GB", gb) else "约 ${bytes / (1024 * 1024)} MB"
        }
    }
}

object OfflineModels {
    /** 编进安装包的 llama.cpp：主线正式版 v1.0.0（和 .github/llama-cpp.ref 一致，单元测试核对） */
    const val BUILT_LLAMA_REF = "https://github.com/ggml-org/llama.cpp.git@b1b770d90d94cad9e9ea5b993bdbc383a522fb28"

    private const val GB = 1024L * 1024 * 1024

    /** 标准版（可选，省空间）：腾讯混元 Hy-MT3-1.8B，Q4_K_M 量化 */
    val STANDARD = OfflineModel(
        id = "hymt3-1.8b-q4km",
        label = "标准版",
        note = "腾讯混元 Hy-MT3 1.8B · Q4_K_M，支持 102 种语言，更省空间和内存",
        fileName = "Hy-MT3-1.8B-Q4_K_M.gguf",
        sizeBytes = 1_348_432_160L,
        sha256 = "bae6e591103654ff43ef0de7d1492f6e6df1f955505f6bb2cc52e86fc399a942",
        sources = listOf(
            ModelSource("魔搭社区", "https://modelscope.cn/models/Tencent-Hunyuan/Hy-MT3-1.8B-GGUF/resolve/master/Hy-MT3-1.8B-Q4_K_M.gguf"),
            ModelSource("Hugging Face", "https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF/resolve/main/Hy-MT3-1.8B-Q4_K_M.gguf"),
        ),
        llamaRef = BUILT_LLAMA_REF,
        minRamBytes = (1.6 * GB).toLong(),
        contextTokens = 4096,
    )

    /** 更准确版（默认推荐，用户手机 16 GB 内存、512 GB 存储）：同一模型的 Q8_0 量化，更准，约需 2 GB 以上可用内存 */
    val ACCURATE = OfflineModel(
        id = "hymt3-1.8b-q8",
        label = "更准确版",
        note = "腾讯混元 Hy-MT3 1.8B · Q8_0，支持 102 种语言，翻得更准，推荐",
        fileName = "Hy-MT3-1.8B-Q8_0.gguf",
        sizeBytes = 1_908_528_448L,
        sha256 = "03e246991a57d31fe01ac203331e032eabd327ffd0098e570411b811f6119af8",
        sources = listOf(
            ModelSource("魔搭社区", "https://modelscope.cn/models/Tencent-Hunyuan/Hy-MT3-1.8B-GGUF/resolve/master/Hy-MT3-1.8B-Q8_0.gguf"),
            ModelSource("Hugging Face", "https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF/resolve/main/Hy-MT3-1.8B-Q8_0.gguf"),
        ),
        llamaRef = BUILT_LLAMA_REF,
        minRamBytes = (2.2 * GB).toLong(),
        contextTokens = 4096,
    )

    /** 第一个是默认推荐 */
    val ALL: List<OfflineModel> = listOf(ACCURATE, STANDARD)

    fun byId(id: String?): OfflineModel? = ALL.firstOrNull { it.id == id }

    /** 能不能在这个安装包里用：标了可用，且需要的 llama.cpp 版本就是编进来的版本 */
    fun usable(m: OfflineModel): Boolean = m.available && m.llamaRef == BUILT_LLAMA_REF

    /** 用户选的模型；没选过或选的不可用时用第一个能用的（更准确版） */
    fun chosen(id: String?): OfflineModel = byId(id)?.takeIf { usable(it) } ?: ALL.first { usable(it) }

    /** 可用内存够不够建议值（只用来给提示） */
    fun memoryEnough(availBytes: Long, m: OfflineModel): Boolean = availBytes >= m.minRamBytes

    /** 剩余空间够不够建议值（已经下了 [partBytes] 的部分不用再算；只用来给提示） */
    fun spaceEnough(freeBytes: Long, m: OfflineModel, partBytes: Long): Boolean =
        freeBytes >= (m.needSpaceBytes - partBytes.coerceIn(0, m.sizeBytes))
}
