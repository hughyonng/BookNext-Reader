package com.booknext.app.data.local.db

import android.util.Log

/**
 * 在打开 Bundled SQLite 连接前注册 sqlite-vec 扩展。
 *
 * 扩展编进现有 libbnmt.so；没有原生库的构建返回 false，调用方继续使用 FTS。
 */
object SqliteVecNative {
    private const val TAG = "BookNext"
    private const val SQLITE_OK = 0

    @Volatile
    private var ready = false

    @Synchronized
    fun ensureRegistered(): Boolean {
        if (ready) return true
        return try {
            System.loadLibrary("bnmt")
            ready = nativeRegister() == SQLITE_OK
            if (ready) Log.i(TAG, "sqlite-vec 已注册") else Log.w(TAG, "sqlite-vec 注册失败")
            ready
        } catch (e: Throwable) {
            Log.w(TAG, "当前构建没有可用的 sqlite-vec 原生库", e)
            false
        }
    }

    private external fun nativeRegister(): Int
}
