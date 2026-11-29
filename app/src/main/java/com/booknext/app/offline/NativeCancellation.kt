package com.booknext.app.offline

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/**
 * 包住阻塞的原生生成调用。
 * 外层协程进入取消状态时，立即在另一线程触发 [onCancel]；不能等阻塞调用返回后才取消。
 */
internal suspend fun <T> runNativeCancellable(onCancel: () -> Unit, block: () -> T): T = coroutineScope {
    val done = AtomicBoolean(false)
    val watcher = launch(Dispatchers.Default) {
        try {
            awaitCancellation()
        } finally {
            if (!done.get()) onCancel()
        }
    }
    try {
        block()
    } catch (e: Throwable) {
        coroutineContext.ensureActive()
        throw e
    } finally {
        done.set(true)
        watcher.cancel()
    }
}
