package com.booknext.app.localai

import com.booknext.app.offline.ModelFormat
import com.booknext.app.offline.ModelPage
import com.booknext.app.offline.ModelSource
import com.booknext.app.offline.ModelSpec

/**
 * 本机 AI 模型（谷歌 Gemma 4，LiteRT-LM 格式 .litertlm；纯数据，换模型只改这个文件）。
 * 数据来自 Hugging Face `litert-community` 和魔搭同名镜像的文件列表（2026-11-26 核对，两边文件和 sha256 完全一样；
 * 仓库不需要登录，Apache 2.0 许可）。用通用版 `.litertlm`（处理器、显卡都能跑），不用 -gpu / -web / 芯片专用版。
 * - [minRamBytes]：运行时至少需要的可用内存；LiteRT 模型只用来解释加载失败，llama.cpp 模型会在加载前硬性检查；
 * - [contextTokens]：一次对话最多多少词元（提问 + 回答）。官方支持 32k，手机上取 8192：章节工具约 6000～7000 字，够用又不太慢。
 */
data class LocalModel(
    override val id: String,
    override val label: String,
    override val note: String,
    override val fileName: String,
    override val sizeBytes: Long,
    override val sha256: String,
    override val sources: List<ModelSource>,
    override val pages: List<ModelPage>,
    val backend: LocalBackend = LocalBackend.LITERT_LM,
    val minRamBytes: Long,
    val contextTokens: Int,
    override val recommended: Boolean = false,
    override val available: Boolean = true,
    override val unavailableReason: String = "",
) : ModelSpec {
    override val format: ModelFormat get() = if (backend == LocalBackend.LLAMA_CPP) ModelFormat.GGUF else ModelFormat.LITERTLM
}

enum class LocalBackend { LITERT_LM, LLAMA_CPP }

object LocalModels {
    private const val GB = 1024L * 1024 * 1024
    // Android 上报的 totalMem 会扣掉系统预留，不能直接拿标称 12/16 GB 卡阈值。
    // 10 GiB 以下按 8 GB 档处理；10～14 GiB 按 12 GB 档处理；14 GiB 以上按 16 GB 档处理。
    private const val RAM_8GB_CLASS_LIMIT = 10L * GB
    private const val RAM_16GB_CLASS_FLOOR = 14L * GB

    private fun repo(name: String) = "litert-community/$name"
    private fun sources(repoName: String, file: String) = listOf(
        ModelSource("魔搭社区", "https://modelscope.cn/models/${repo(repoName)}/resolve/master/$file"),
        ModelSource("Hugging Face", "https://huggingface.co/${repo(repoName)}/resolve/main/$file"),
    )
    private fun pages(repoName: String) = listOf(
        ModelPage("魔搭社区 ${repo(repoName)}", "https://modelscope.cn/models/${repo(repoName)}"),
        ModelPage("Hugging Face ${repo(repoName)}", "https://huggingface.co/${repo(repoName)}"),
    )

    /** 默认推荐（用户手机 16 GB 内存、骁龙 8 Gen 2 / 8 Gen 1）：Gemma 4 E4B，效果更好 */
    val E4B = LocalModel(
        id = "gemma4-e4b",
        label = "Gemma 4 E4B",
        note = "谷歌 Gemma 4 E4B，理解和表达更好，推荐；用显卡算时占内存约 1 GB",
        fileName = "gemma-4-E4B-it.litertlm",
        sizeBytes = 3_659_530_240L,
        sha256 = "0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0",
        sources = sources("gemma-4-E4B-it-litert-lm", "gemma-4-E4B-it.litertlm"),
        pages = pages("gemma-4-E4B-it-litert-lm"),
        minRamBytes = (3.5 * GB).toLong(),
        contextTokens = 8192,
        recommended = true,
    )

    /** 可选：Gemma 4 E2B，更小更快 */
    val E2B = LocalModel(
        id = "gemma4-e2b",
        label = "Gemma 4 E2B",
        note = "谷歌 Gemma 4 E2B，更小、更快，回答稍简单",
        fileName = "gemma-4-E2B-it.litertlm",
        sizeBytes = 2_588_147_712L,
        sha256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
        sources = sources("gemma-4-E2B-it-litert-lm", "gemma-4-E2B-it.litertlm"),
        pages = pages("gemma-4-E2B-it-litert-lm"),
        minRamBytes = (2.5 * GB).toLong(),
        contextTokens = 8192,
    )

    private fun qwenSources(repo: String, file: String) = listOf(
        ModelSource("魔搭社区", "https://modelscope.cn/models/$repo/resolve/master/$file"),
        ModelSource("Hugging Face", "https://huggingface.co/$repo/resolve/main/$file"),
    )
    private fun qwenPages(repo: String) = listOf(
        ModelPage("魔搭社区 $repo", "https://modelscope.cn/models/$repo"),
        ModelPage("Hugging Face $repo", "https://huggingface.co/$repo"),
    )

    /** Qwen3.5-4B：GGUF，和 Gemma 一样作为本机 AI；文本任务不下载视觉 mmproj。 */
    val QWEN4 = LocalModel(
        id = "qwen3.5-4b-q4km",
        label = "Qwen3.5-4B",
        note = "阿里 Qwen3.5-4B · Q4_K_M，通用理解与翻译更均衡；比 Gemma E2B 大，速度取决于手机",
        fileName = "Qwen3.5-4B-Q4_K_M.gguf",
        sizeBytes = 2_740_937_888L,
        sha256 = "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4",
        sources = qwenSources("unsloth/Qwen3.5-4B-GGUF", "Qwen3.5-4B-Q4_K_M.gguf"),
        pages = qwenPages("unsloth/Qwen3.5-4B-GGUF"),
        minRamBytes = (4.0 * GB).toLong(),
        contextTokens = 4096,
        backend = LocalBackend.LLAMA_CPP,
    )

    /** Qwen3.5-9B：高资源选项，不设默认；16 GB 手机仍可能受可用内存和发热限制。 */
    val QWEN9 = LocalModel(
        id = "qwen3.5-9b-q4km",
        label = "Qwen3.5-9B",
        note = "阿里 Qwen3.5-9B · Q4_K_M，本机高质量选项；约 5.3 GB，加载和推理更慢，需较多可用内存",
        fileName = "Qwen3.5-9B-Q4_K_M.gguf",
        sizeBytes = 5_680_522_464L,
        sha256 = "03b74727a860a56338e042c4420bb3f04b2fec5734175f4cb9fa853daf52b7e8",
        sources = qwenSources("unsloth/Qwen3.5-9B-GGUF", "Qwen3.5-9B-Q4_K_M.gguf"),
        pages = qwenPages("unsloth/Qwen3.5-9B-GGUF"),
        minRamBytes = (8.0 * GB).toLong(),
        contextTokens = 4096,
        backend = LocalBackend.LLAMA_CPP,
    )

    /** 第一个是默认推荐 */
    val ALL: List<LocalModel> = listOf(E4B, QWEN4, E2B, QWEN9)

    fun byId(id: String?): LocalModel? = ALL.firstOrNull { it.id == id }

    /** 用户选的模型；没选过或已经不在清单里时用默认推荐的那个 */
    fun chosen(id: String?): LocalModel = byId(id)?.takeIf { it.available } ?: ALL.first { it.available }

    /** 文件名后缀必须和运行时一致，防止把 GGUF 当 LiteRT、或反过来交给原生层。 */
    fun usable(m: LocalModel): Boolean = m.available && m.fileName.endsWith(m.format.ext, ignoreCase = true)

    /** 9B 按设备标称内存档位分级：8 GB 禁用，12 GB 强提醒，16 GB 可尝试。 */
    fun deviceBlockReason(m: LocalModel, totalRamBytes: Long): String? =
        if (m.id == QWEN9.id && totalRamBytes in 1 until RAM_8GB_CLASS_LIMIT)
            "设备物理内存属于 8 GB 或更低档位，Qwen3.5-9B 极易闪退或被杀，已禁用"
        else null

    fun deviceWarning(m: LocalModel, totalRamBytes: Long): String? =
        if (m.id == QWEN9.id && totalRamBytes in RAM_8GB_CLASS_LIMIT until RAM_16GB_CLASS_FLOOR)
            "这台手机属于 12 GB 内存档位：建议先关闭后台应用再运行，加载和首字可能较慢"
        else null

    /** llama.cpp 原生 AI 的线程数：不把小核也算满，最高 4。 */
    fun llamaThreads(cpuCount: Int): Int =
        if (cpuCount >= 8) 4 else cpuCount.coerceIn(2, 4)

    /** 可用内存够不够建议值（只用来给提示） */
    fun memoryEnough(availBytes: Long, m: LocalModel): Boolean = availBytes >= m.minRamBytes

    /**
     * 这次实际要用的上下文词元数：Qwen（llama.cpp）按设置里选的 [QwenContextMode] 覆盖；
     * Gemma（LiteRT-LM）固定用模型自带的 [LocalModel.contextTokens]（8192），不受这个设置影响。
     */
    fun effectiveContextTokens(m: LocalModel, qwenMode: QwenContextMode): Int =
        if (m.backend == LocalBackend.LLAMA_CPP) qwenMode.tokens else m.contextTokens
}
