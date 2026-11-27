package com.booknext.app.localai

import com.booknext.app.offline.ModelFormat
import com.booknext.app.offline.ModelPage
import com.booknext.app.offline.ModelSource
import com.booknext.app.offline.ModelSpec

/**
 * 本机 AI 模型（谷歌 Gemma 4，LiteRT-LM 格式 .litertlm；纯数据，换模型只改这个文件）。
 * 数据来自 Hugging Face `litert-community` 和魔搭同名镜像的文件列表（2026-11-26 核对，两边文件和 sha256 完全一样；
 * 仓库不需要登录，Apache 2.0 许可）。用通用版 `.litertlm`（处理器、显卡都能跑），不用 -gpu / -web / 芯片专用版。
 * - [minRamBytes]：建议的可用内存（只在加载失败时用来解释原因，不拦着用户用；用户手机都是 16 GB）；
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
    val minRamBytes: Long,
    val contextTokens: Int,
    override val recommended: Boolean = false,
    override val available: Boolean = true,
    override val unavailableReason: String = "",
) : ModelSpec {
    override val format: ModelFormat get() = ModelFormat.LITERTLM
}

object LocalModels {
    private const val GB = 1024L * 1024 * 1024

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

    /** 第一个是默认推荐 */
    val ALL: List<LocalModel> = listOf(E4B, E2B)

    fun byId(id: String?): LocalModel? = ALL.firstOrNull { it.id == id }

    /** 用户选的模型；没选过或已经不在清单里时用默认推荐的那个 */
    fun chosen(id: String?): LocalModel = byId(id)?.takeIf { it.available } ?: ALL.first { it.available }

    /** 可用内存够不够建议值（只用来给提示） */
    fun memoryEnough(availBytes: Long, m: LocalModel): Boolean = availBytes >= m.minRamBytes
}
