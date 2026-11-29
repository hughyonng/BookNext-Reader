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

    /** 按完整提示词生成，返回 UTF-8 字节；失败抛 RuntimeException（too_long / decode_failed / cancelled） */
    external fun nativeGenerate(handle: Long, prompt: String, maxTokens: Int): ByteArray?

    fun interface TokenSink {
        fun onText(bytes: ByteArray)
    }

    /** 流式生成：每累计少量词元，通过 [sink] 返回新增的完整 UTF-8 文本 */
    external fun nativeGenerateStream(handle: Long, prompt: String, maxTokens: Int, sink: TokenSink)

    /** 让正在进行的生成尽快停下 */
    external fun nativeCancel(handle: Long)

    /** 释放模型和上下文 */
    external fun nativeFree(handle: Long)
}
