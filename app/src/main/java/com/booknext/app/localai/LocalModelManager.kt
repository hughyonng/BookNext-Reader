package com.booknext.app.localai

import android.content.Context
import com.booknext.app.ai.AiSettings
import com.booknext.app.offline.ModelStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 本机 AI 模型（Gemma 4 .litertlm、Qwen3.5 .gguf）的下载 / 导入 / 删除：和离线翻译共用 [ModelStore]
 * （魔搭优先、失败换 Hugging Face、默认只 Wi-Fi、断点续传、sha256 校验、自己下载后导入）。
 * 文件放在 App 私有目录 files/local_llm/，不进备份。
 * 模型就绪 / 删除时同步告诉 [AiSettings]，这样各处「AI 能不能用」的判断马上生效。
 */
@Singleton
class LocalModelManager @Inject constructor(
    @ApplicationContext context: Context,
    private val settings: AiSettings,
) : ModelStore<LocalModel>(context, "local_llm", LocalModels.ALL) {

    init {
        // 以文件为准，校正设置里记的「哪些模型已就绪」（例如用户清过数据、或者手动删了文件）
        LocalModels.ALL.forEach { settings.setLocalReady(it.id, isReady(it)) }
    }

    override fun allowMetered(): Boolean = settings.localAllowMetered

    override fun canUse(model: LocalModel): Boolean = LocalModels.usable(model)

    override fun onReadyChanged(model: LocalModel, ready: Boolean) = settings.setLocalReady(model.id, ready)
}
