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
    val sizeText: String,
    val language: String,
    val note: String,
    val modelUrl: String,
    val tokenizerUrl: String,
    val pageUrl: String,
)

object VectorModels {
    val BGE_SMALL_ZH = VectorModelOption(
        id = "bge-small-zh-v1.5",
        label = "BGE Small ZH v1.5",
        dimensions = 512,
        sizeText = "约 24 MB",
        language = "中文",
        note = "中文书籍和日常问答优先，体积小、手机运行更快。",
        modelUrl = "https://huggingface.co/Xenova/bge-small-zh-v1.5/resolve/main/onnx/model_quantized.onnx",
        tokenizerUrl = "https://huggingface.co/Xenova/bge-small-zh-v1.5/resolve/main/tokenizer.json",
        pageUrl = "https://huggingface.co/Xenova/bge-small-zh-v1.5",
    )

    val MINI_LM = VectorModelOption(
        id = "all-MiniLM-L6-v2",
        label = "all-MiniLM-L6-v2",
        dimensions = 384,
        sizeText = "约 23 MB",
        language = "英文",
        note = "英文内容和英文书名优先，跨语言中文效果弱于 BGE。",
        modelUrl = "https://huggingface.co/Xenova/all-MiniLM-L6-v2/resolve/main/onnx/model_quantized.onnx",
        tokenizerUrl = "https://huggingface.co/Xenova/all-MiniLM-L6-v2/resolve/main/tokenizer.json",
        pageUrl = "https://huggingface.co/Xenova/all-MiniLM-L6-v2",
    )

    val BGE_M3 = VectorModelOption(
        id = "bge-m3",
        label = "BGE-M3",
        dimensions = 1024,
        sizeText = "约 543 MB（量化 ONNX）",
        language = "多语言",
        note = "语义效果更强但体积和内存占用明显更高，建议 Wi-Fi 下载，手机内存不足时改用 BGE Small。",
        modelUrl = "https://huggingface.co/Xenova/bge-m3/resolve/main/onnx/model_quantized.onnx",
        tokenizerUrl = "https://huggingface.co/Xenova/bge-m3/resolve/main/tokenizer.json",
        pageUrl = "https://huggingface.co/Xenova/bge-m3",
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
}
