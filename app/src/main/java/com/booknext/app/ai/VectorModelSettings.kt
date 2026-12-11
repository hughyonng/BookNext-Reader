package com.booknext.app.ai

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class VectorModelOption(
    val id: String,
    val label: String,
    val dimensions: Int,
    val contextTokens: Int,
    val maxContextTokens: Int,
    val sizeText: String,
    val sizeBytes: Long,
    val language: String,
    val note: String,
    val fileName: String,
    val modelUrl: String,
    val pageUrl: String,
    val clsPooling: Boolean,
)

object VectorModels {
    val BGE_SMALL_ZH = VectorModelOption(
        id = "bge-small-zh-v1.5",
        label = "BGE Small ZH v1.5",
        dimensions = 512,
        contextTokens = 512,
        maxContextTokens = 512,
        sizeText = "约 26 MB",
        sizeBytes = 26_472_640L,
        language = "中文",
        note = "中文书籍和日常问答优先，体积小、手机运行更快。",
        fileName = "bge-small-zh-v1.5-q8_0.gguf",
        modelUrl = "https://huggingface.co/CompendiumLabs/bge-small-zh-v1.5-gguf/resolve/main/bge-small-zh-v1.5-q8_0.gguf",
        pageUrl = "https://huggingface.co/CompendiumLabs/bge-small-zh-v1.5-gguf",
        clsPooling = true,
    )

    val MINI_LM = VectorModelOption(
        id = "all-MiniLM-L6-v2",
        label = "all-MiniLM-L6-v2",
        dimensions = 384,
        contextTokens = 256,
        maxContextTokens = 256,
        sizeText = "约 25 MB",
        sizeBytes = 25_008_064L,
        language = "英文",
        note = "英文内容和英文书名优先，跨语言中文效果弱于 BGE。",
        fileName = "all-MiniLM-L6-v2-Q8_0.gguf",
        modelUrl = "https://huggingface.co/second-state/All-MiniLM-L6-v2-Embedding-GGUF/resolve/main/all-MiniLM-L6-v2-Q8_0.gguf",
        pageUrl = "https://huggingface.co/second-state/All-MiniLM-L6-v2-Embedding-GGUF",
        clsPooling = false,
    )

    val BGE_M3 = VectorModelOption(
        id = "bge-m3",
        label = "BGE-M3",
        dimensions = 1024,
        contextTokens = 1_024,
        maxContextTokens = 8_192,
        sizeText = "约 438 MB（Q4_K_M GGUF）",
        sizeBytes = 437_778_496L,
        language = "多语言",
        note = "语义效果更强但体积和内存占用明显更高，建议 Wi-Fi 下载，手机内存不足时改用 BGE Small。",
        fileName = "bge-m3-Q4_K_M.gguf",
        modelUrl = "https://huggingface.co/gpustack/bge-m3-GGUF/resolve/main/bge-m3-Q4_K_M.gguf",
        pageUrl = "https://huggingface.co/gpustack/bge-m3-GGUF",
        clsPooling = true,
    )

    val ALL = listOf(BGE_SMALL_ZH, MINI_LM, BGE_M3)

    fun byId(id: String?): VectorModelOption? = ALL.firstOrNull { it.id == id }
}

@Singleton
class VectorSettings @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences("vector_search", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean("enabled", false))
    val enabled: StateFlow<Boolean> = _enabled
    private val _autoIndex = MutableStateFlow(prefs.getBoolean("auto_index", false))
    val autoIndex: StateFlow<Boolean> = _autoIndex
    private val _modelId = MutableStateFlow(prefs.getString("model_id", VectorModels.BGE_SMALL_ZH.id) ?: VectorModels.BGE_SMALL_ZH.id)
    val modelId: StateFlow<String> = _modelId
    private val _contextTokens = MutableStateFlow(
        VectorModels.ALL.associate { model -> model.id to storedContextTokens(model) },
    )
    val contextTokens: StateFlow<Map<String, Int>> = _contextTokens

    fun setEnabled(value: Boolean) {
        prefs.edit().putBoolean("enabled", value).apply()
        _enabled.value = value
    }

    fun setAutoIndex(value: Boolean) {
        prefs.edit().putBoolean("auto_index", value).apply()
        _autoIndex.value = value
    }

    fun selectModel(model: VectorModelOption) {
        prefs.edit().putString("model_id", model.id).apply()
        _modelId.value = model.id
    }

    fun contextTokensFor(model: VectorModelOption): Int =
        _contextTokens.value[model.id] ?: storedContextTokens(model)

    fun setContextTokens(model: VectorModelOption, value: Int) {
        val clamped = value.coerceIn(MIN_CONTEXT_TOKENS, model.maxContextTokens)
        prefs.edit().putInt(contextKey(model), clamped).apply()
        _contextTokens.value = _contextTokens.value + (model.id to clamped)
    }

    /** 向量索引身份必须包含上下文和分块算法；任一改变后旧向量自动失效。 */
    fun fingerprint(model: VectorModelOption): String =
        "${model.id}@ctx${contextTokensFor(model)}@embedv${KnowledgeEmbeddingChunker.VERSION}"

    private fun storedContextTokens(model: VectorModelOption): Int =
        prefs.getInt(contextKey(model), model.contextTokens)
            .coerceIn(MIN_CONTEXT_TOKENS, model.maxContextTokens)

    private fun contextKey(model: VectorModelOption): String = "context_tokens_${model.id}"

    private companion object {
        const val MIN_CONTEXT_TOKENS = 128
    }
}
