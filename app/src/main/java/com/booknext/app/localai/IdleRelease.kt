package com.booknext.app.localai

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 预热之后，模型如果一直没人用就该释放，不能常驻占内存（A7 第①项）。
 * 用法：每次开始一次新的生成/翻译前调 [touch]（取消掉之前排的倒计时）；
 * 这次生成结束后（无论成功、失败还是被取消）调 [idle]（重新开始倒计时）；
 * 倒计时到了就调用构造时传入的 [release]。
 *
 * 不追求精确计时测试：这是「几分钟没人用就释放」的粗粒度后台清理，和代码里已有的
 * 「显卡失败等 3 秒再关」（见 LiteRtRuntime.Answer.close）同一类简单做法，重点是
 * 正确处理「取消旧的、排新的」这件事（纯逻辑部分见 [shouldRelease]，可单元测试）。
 */
class IdleRelease(
    private val scope: CoroutineScope,
    private val idleMillis: Long = DEFAULT_IDLE_MILLIS,
    private val release: () -> Unit,
) {
    @Volatile private var job: Job? = null

    /** 开始新的一次请求：取消掉之前排的释放倒计时 */
    fun touch() {
        job?.cancel()
        job = null
    }

    /** 这次请求结束：重新排一个释放倒计时（覆盖掉之前可能还没触发的） */
    fun idle() {
        job?.cancel()
        job = scope.launch {
            delay(idleMillis)
            release()
        }
    }

    /** 模型被手动释放（删除模型、用户关掉开关等）时调用，避免倒计时之后再触发一次多余的释放 */
    fun cancelPending() {
        job?.cancel()
        job = null
    }

    companion object {
        /** 默认 5 分钟无新请求就释放 */
        const val DEFAULT_IDLE_MILLIS = 5 * 60 * 1000L

        /**
         * 纯逻辑（可单元测试）：距离上次活动过了 [elapsedMillis]，是否应该释放。
         * 实际运行时用协程 delay 实现同样的判断，这个函数只是把判断条件抽出来方便测试。
         */
        fun shouldRelease(elapsedMillis: Long, idleMillis: Long = DEFAULT_IDLE_MILLIS): Boolean = elapsedMillis >= idleMillis
    }
}
