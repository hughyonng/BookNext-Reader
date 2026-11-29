package com.booknext.app.localai

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

enum class LocalRuntimeOwner { LOCAL_AI, OFFLINE_TRANSLATION }

/** Gemma、Qwen 和混元翻译共用手机上的大模型内存，同一时间只保留一个。 */
@Singleton
class LocalRuntimeCoordinator @Inject constructor() {
    private val releasers = mutableMapOf<LocalRuntimeOwner, suspend () -> Unit>()
    private val gate = Mutex()

    @Synchronized
    fun register(owner: LocalRuntimeOwner, release: suspend () -> Unit) {
        releasers[owner] = release
    }

    suspend fun acquire(owner: LocalRuntimeOwner) = gate.withLock {
        val others = synchronized(this@LocalRuntimeCoordinator) {
            releasers.filterKeys { it != owner }.values.toList()
        }
        others.forEach {
            try {
                it()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // 释放失败不能阻止新模型尝试加载；旧运行时仍会在自身错误处理里清理。
            }
        }
    }
}
