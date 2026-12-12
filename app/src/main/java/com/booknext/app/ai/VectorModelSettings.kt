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
    val queryPrefix: String,
    val documentPrefix: String,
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
        queryPrefix = "为这个句子生成表示以用于检索相关文章：",
        documentPrefix = "",
        sizeText = "约 26 MB",
        sizeBytes = 26_472_640L,
        language = "中文",
        note = "推荐默认模型：查询会自动加入中文检索指令，体积和手机索引速度也最适合。",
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
        queryPrefix = "",
        documentPrefix = "",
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
        queryPrefix = "",
        documentPrefix = "",
        sizeText = "约 438 MB（Q4_K_M GGUF）",
        sizeBytes = 437_778_496L,
        language = "多语言",
        note = "实验模型：六书测试未超过 BGE Small，且体积和索引耗时明显更高；不建议作为默认。",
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
    fun fingerprint(model: VectorModelOption): String {
        val base = "${model.id}@ctx${contextTokensFor(model)}" +
            "@embedv${KnowledgeEmbeddingChunker.VERSION}"
        return if (model.documentPrefix.isBlank()) {
            base
        } else {
            "$base@dp${KnowledgePassageChunker.sha256(model.documentPrefix).take(8)}"
        }
    }

    private fun storedContextTokens(model: VectorModelOption): Int =
        prefs.getInt(contextKey(model), model.contextTokens)
            .coerceIn(MIN_CONTEXT_TOKENS, model.maxContextTokens)

    private fun contextKey(model: VectorModelOption): String = "context_tokens_${model.id}"

    private companion object {
        const val MIN_CONTEXT_TOKENS = 128
    }
}
