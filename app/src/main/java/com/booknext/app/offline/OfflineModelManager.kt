package com.booknext.app.offline

import android.content.Context
import com.booknext.app.ai.AiSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 离线翻译模型的下载 / 导入管理（下载、续传、换源、校验、导入、删除都在 [ModelStore] 里，和本机 AI 共用）。
 * 文件放在 App 私有目录 files/offline_mt/，不进备份。
 */
@Singleton
class OfflineModelManager @Inject constructor(
    @ApplicationContext context: Context,
    private val settings: AiSettings,
) : ModelStore<OfflineModel>(context, "offline_mt", OfflineModels.ALL) {
    override fun allowMetered(): Boolean = settings.offlineAllowMetered

    /** 这个安装包里编进去的 llama.cpp 版本要对得上 */
    override fun canUse(model: OfflineModel): Boolean = OfflineModels.usable(model)
}
