package com.booknext.app.offline

import android.content.Context
import com.booknext.app.ai.AiSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 离线词典数据的下载/续传/校验/删除管理（和离线翻译模型共用 [ModelStore]）。
 * 文件放在 App 私有目录 files/dictionary/，不进备份。
 * 用和离线翻译同一个"允许用移动数据下载"开关（[AiSettings.offlineAllowMetered]），
 * 不新增一个单独的设置项——两类下载任务统一归这一个开关管理。
 */
@Singleton
class DictionaryAssetManager @Inject constructor(
    @ApplicationContext context: Context,
    private val settings: AiSettings,
) : ModelStore<DictionaryAsset>(context, "dictionary", DictionaryAssets.ALL) {
    override fun allowMetered(): Boolean = settings.offlineAllowMetered
}
