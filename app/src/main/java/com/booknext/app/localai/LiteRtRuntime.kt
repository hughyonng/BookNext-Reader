package com.booknext.app.localai

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 唯一直接调用 LiteRT-LM 的地方（故意不交给 Hilt：LiteRT-LM 是 Kotlin 2.4 编译的，别让依赖注入去读它的类）。
 * 规矩（LiteRT-LM 官方要求）：
 * - 所有调用都在同一个后台线程上（由 [LocalLlm] 的单线程执行器保证）；
 * - initialize() 要几秒，不能在主线程；
 * - Engine、Conversation 只能 close 一次；initialize 失败的引擎不能 close；
 * - 回答还在生成时不能关对话 / 引擎：先 cancelProcess()，等它结束再关。
 */
class LiteRtRuntime private constructor(
    private val engine: Engine,
    val modelPath: String,
    /** 实际用的是显卡（true）还是处理器（false） */
    val onGpu: Boolean,
) {
    @Volatile private var closed = false

    companion object {
        /**
         * Gemma 的默认采样参数（官方推荐值，A7 第③项开放成可传参之前就是这组硬编码值）。
         * A0：诊断日志要打印实际用的采样参数，所以这里给个名字，不再是 answer() 签名里的匿名默认值。
         */
        const val DEFAULT_TEMPERATURE = 0.8
        const val DEFAULT_TOP_K = 64
        const val DEFAULT_TOP_P = 0.95

        /** 加载模型（阻塞几秒）；失败直接抛出，调用方负责改用处理器或给提示 */
        fun load(modelPath: String, gpu: Boolean, maxTokens: Int, cacheDir: String): LiteRtRuntime {
            val config = EngineConfig(
                modelPath = modelPath,
                backend = if (gpu) Backend.GPU() else Backend.CPU(),
                // 图片会走 Gemma 的视觉执行器。主模型可以用 GPU/CPU，视觉执行器固定用 CPU，
                // 避免部分手机 OpenCL 初始化成功但视觉后端随后失败。
                visionBackend = Backend.CPU(),
                maxNumTokens = maxTokens,
                maxNumImages = 10,
                cacheDir = cacheDir,
            )
            val engine = Engine(config)
            engine.initialize()   // 抛异常时 engine 没初始化成功，按官方要求不 close 它
            return LiteRtRuntime(engine, modelPath, gpu)
        }
    }

    /**
     * 一次回答：按 [parts] 建一个新对话（带上之前的对话），发出最后一问，流式返回文字。
     * 采样参数（A7 第③项，本轮开放成可传参）：默认值就是原来写死的 Gemma 推荐参数
     * （topK=64、topP=0.95、temperature=0.8），不传就和以前行为完全一样；真正要不要按
     * 任务调温度留给 B3。
     */
    fun answer(
        parts: LocalPrompt.Parts,
        maxOutput: Int,
        imageBytes: List<ByteArray> = emptyList(),
        temperature: Double = DEFAULT_TEMPERATURE,
        topK: Int = DEFAULT_TOP_K,
        topP: Double = DEFAULT_TOP_P,
    ): Answer {
        check(!closed) { "本机模型已经释放" }
        val history = parts.history.map { if (it.fromUser) Message.user(it.text) else Message.model(it.text) }
        val sys = parts.system?.takeIf { it.isNotBlank() }
        val cfg = ConversationConfig(
            systemInstruction = sys?.let { Contents.of(it) },
            initialMessages = history,
            samplerConfig = SamplerConfig(topK = topK, topP = topP, temperature = temperature),
            maxOutputToken = maxOutput,
        )
        val question = Contents.of(
            buildList {
                add(Content.Text(parts.last))
                imageBytes.take(10).forEach { add(Content.ImageBytes(it)) }
            },
        )
        return Answer(engine.createConversation(cfg), question)
    }

    /** 释放模型（没有在生成的回答时才调用） */
    fun close() {
        if (closed) return
        closed = true
        runCatching { engine.close() }
    }

    /** 一次回答对应一个对话：[stream] 只能收一次；结束后（含取消）调用 [close] */
    class Answer(private val conv: Conversation, private val question: Contents) {
        private val finished = AtomicBoolean(false)
        private var closed = false

        fun stream(): Flow<String> = callbackFlow {
            val out = this
            conv.sendMessageAsync(question, object : MessageCallback {
                override fun onMessage(message: Message) {
                    val s = message.toString()
                    if (s.isNotEmpty()) out.trySend(s)
                }
                override fun onDone() { finished.set(true); out.close() }
                override fun onError(throwable: Throwable) { finished.set(true); out.close(throwable) }
            })
            // 收的一方不要了（用户关掉面板、换了问题）：让原生那边停下
            awaitClose { if (!finished.get()) runCatching { conv.cancelProcess() } }
        }

        /** 关掉对话：如果还在生成，先请它停下并最多等 3 秒，再关（不能在生成时直接关） */
        fun close() {
            if (closed) return
            closed = true
            if (!finished.get()) {
                runCatching { conv.cancelProcess() }
                val until = System.currentTimeMillis() + 3000
                while (!finished.get() && System.currentTimeMillis() < until) Thread.sleep(30)
            }
            runCatching { conv.close() }
        }
    }
}
