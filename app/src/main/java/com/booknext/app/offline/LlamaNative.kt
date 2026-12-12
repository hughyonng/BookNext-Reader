package com.booknext.app.offline

import android.os.Build
import android.util.Log
import java.io.File

/** 离线翻译引擎在这台手机上能不能用 */
sealed class NativeStatus {
    object Ready : NativeStatus()
    /** 这个安装包里没有原生库（本机打包、没带 llama.cpp 源码时） */
    object MissingLibrary : NativeStatus()
    /** 处理器太旧（缺点积 / 8 位矩阵乘 / 半精度指令），跑不了这里编译的原生库 */
    object UnsupportedCpu : NativeStatus()
}

/**
 * 原来写死在 bn_mt.cpp 里的一组采样参数（混元翻译官方推荐值）。A7 第③项把它们开放成可传参，
 * 这里是显式默认值：混元翻译（[com.booknext.app.offline.OfflineTranslator]）一直传这组值，
 * 行为位级不变；Qwen 聊天 / 解读 / AI 读书（[com.booknext.app.localai.LocalLlm]）本轮也先传
 * 同样的值（历史上就是这组值，只是以前没法改），真正要不要按任务调温度留给后面的 B3。
 */
object SamplerDefaults {
    const val TEMPERATURE = 0.7f
    const val TOP_K = 20
    const val TOP_P = 0.6f
    const val REPEAT_PENALTY = 1.05f
}

/**
 * libbnmt.so 的 JNI 声明（实现在 app/src/main/cpp/bn_mt.cpp）。
 * 只在真正要翻译时才加载原生库；加载前先查 CPU，老手机直接返回「不支持」，不会因为非法指令闪退。
 */
object LlamaNative {
    private const val TAG = "BookNext"

    /**
     * 判断 CPU 支不支持（纯函数，方便单元测试）：arm64 原生库按 armv8.2-a + dotprod + i8mm + fp16 编译
     * （Q4_K / Q8_0 的矩阵运算用点积和 8 位整数矩阵乘指令快很多；骁龙 8 Gen 1 / 8 Gen 2 都有），
     * 所以要求 /proc/cpuinfo 里同时有 asimddp、i8mm、asimdhp；缺任何一个直接提示不支持，不会因为非法指令闪退。
     * x86_64（模拟器）都行。
     */
    fun cpuSupported(abi: String, cpuInfo: String): Boolean = when {
        abi.startsWith("arm64") -> {
            val feats = Regex("(?m)^Features\\s*:(.*)$").find(cpuInfo)?.groupValues?.get(1)?.trim()?.split(Regex("\\s+"))?.toSet().orEmpty()
            REQUIRED_ARM.all { it in feats }
        }
        abi == "x86_64" -> true
        else -> false
    }

    /** arm64 原生库需要的 CPU 特性（和 CMakeLists.txt 里的 GGML_CPU_ARM_ARCH 对应） */
    val REQUIRED_ARM = listOf("asimddp", "i8mm", "asimdhp")

    val status: NativeStatus by lazy { detect() }

    private fun detect(): NativeStatus {
        val abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        val cpu = runCatching { File("/proc/cpuinfo").readText() }.getOrDefault("")
        if (!cpuSupported(abi, cpu)) {
            Log.w(TAG, "离线翻译：处理器不支持（$abi）")
            return NativeStatus.UnsupportedCpu
        }
        return try {
            System.loadLibrary("bnmt")
            NativeStatus.Ready
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "离线翻译：安装包里没有原生库 libbnmt.so", e)
            NativeStatus.MissingLibrary
        }
    }

    /** 加载模型，返回句柄；失败抛 RuntimeException（消息是 load_failed / ctx_failed） */
    external fun nativeLoad(path: String, nThreads: Int, nCtx: Int): Long

    /** 加载 embedding GGUF；[clsPooling] 为 true 用 CLS，否则用 mean pooling。 */
    external fun nativeLoadEmbedding(path: String, nThreads: Int, nCtx: Int, clsPooling: Boolean): Long

    /** 对一段文本生成 L2 归一化后的 embedding。 */
    external fun nativeEmbed(handle: Long, text: String): FloatArray?

    /** 使用当前 embedding 模型自己的 tokenizer 计数，包含 CLS/SEP 等特殊 token。 */
    external fun nativeCountTokens(handle: Long, text: String): Int

    /** 按完整提示词生成，返回 UTF-8 字节；失败抛 RuntimeException（too_long / decode_failed / cancelled）。现在未使用（保留给以后需要非流式结果的场景），采样参数走编译时默认值。 */
    external fun nativeGenerate(handle: Long, prompt: String, maxTokens: Int): ByteArray?

    fun interface TokenSink {
        fun onText(bytes: ByteArray)
    }

    /**
     * 流式生成（混元翻译用）：每次独立，开头强制清空上下文；每累计少量词元，通过 [sink] 返回新增的
     * 完整 UTF-8 文本。采样参数由调用方显式传入——翻译要传 [SamplerDefaults] 这组值，保证行为不变。
     */
    external fun nativeGenerateStream(
        handle: Long,
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topK: Int,
        topP: Float,
        repeatPenalty: Float,
        sink: TokenSink,
    )

    /**
     * 流式生成（Qwen 聊天 / AI 读书 / 解读用，A7 第②项）：和上面的区别是**不无条件清空上下文**——
     * 2026-12-03 起已改为和上面的 nativeGenerateStream 一样，每次都无条件清空上下文、整段重新
     * prefill。原本这里尝试判断能否复用上一轮 KV 缓存，但本通道唯一的多轮场景「问这本书」每轮
     * 都会重新检索不同的原文摘录塞进提示词，前缀几乎从未对上，判断条件形同虚设，故去掉。
     */
    external fun nativeGenerateChatStream(
        handle: Long,
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topK: Int,
        topP: Float,
        repeatPenalty: Float,
        sink: TokenSink,
    )

    /** 让正在进行的生成尽快停下 */
    external fun nativeCancel(handle: Long)

    /** 释放模型和上下文 */
    external fun nativeFree(handle: Long)
}
