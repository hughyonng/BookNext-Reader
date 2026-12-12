package com.booknext.app.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ChatAttachment(
    val name: String,
    val mimeType: String = "",
    /** 文档正文或图片 OCR 得到的文字 */
    val text: String = "",
    /** 图片的 data URL；本机模型不会使用，在线兼容接口会作为 image_url 发送 */
    val dataUrl: String? = null,
)

data class ChatMessage(
    val role: String,
    val content: String,
    val attachments: List<ChatAttachment> = emptyList(),
)

data class CompletionResponse(
    val content: String,
    val finishReason: String?,
    val promptTokens: Int?,
    val completionTokens: Int?,
)

/** 流式返回里的一块 */
sealed class AiChunk {
    data class Text(val text: String) : AiChunk()
    /** 正常结束 */
    data object Done : AiChunk()
    /** 中途出错：[partial] = 已经收到了一部分 */
    data class Failed(val message: String, val partial: Boolean) : AiChunk()
    /** A1：首块文字等了 [elapsedMs] 还没到，不是失败，只是"还在等"的信号。加了这个 case 后编译器要求
     *  所有匹配 AiChunk 的 when 都显式处理它（已在 6 处调用点补上，安静忽略）；需要显示"重试/换引擎"
     *  提示的页面可以在之后接入它。 */
    data class Stalled(val elapsedMs: Long) : AiChunk()
}

/** 中文错误信息：Key 不对、额度用完、地址打不开、模型名不对、超时、被限流 */
class AiException(
    message: String,
    val httpCode: Int? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

object AiErrors {
    fun fromHttp(code: Int, body: String): String {
        val b = body.lowercase()
        val detail = extractMessage(body)
        val quota = listOf("insufficient", "balance", "quota", "余额", "欠费", "arrears", "额度", "billing", "payment").any { b.contains(it) }
        val modelErr = listOf("model", "模型", "endpoint", "接入点").any { b.contains(it) } &&
            listOf("not exist", "not found", "does not exist", "invalid", "不存在", "无效", "unknown", "not support").any { b.contains(it) }
        val msg = when {
            code == 401 || (code == 403 && !quota) -> "API Key 不对或已失效，请检查后重新粘贴"
            code == 402 || quota -> "余额或免费额度用完了，请到服务商网站充值或换一个服务"
            code == 429 -> "请求太频繁，被服务商限流了，请稍后再试"
            modelErr || code == 404 && b.contains("model") -> "模型名不对：请在「模型」一栏重新选择或填写"
            code == 404 -> "接口地址不对（找不到 /chat/completions），请检查地址是否到 /v1 为止"
            code == 400 -> "请求被拒绝（400）" + (if (detail.isNotBlank()) "：$detail" else "")
            code in 500..599 -> "服务商那边出错了（$code），请稍后再试"
            else -> "请求失败（$code）" + (if (detail.isNotBlank()) "：$detail" else "")
        }
        return msg
    }

    fun fromException(e: Throwable): String = when (e) {
        is AiException -> e.message ?: "AI 请求失败"
        is UnknownHostException -> "地址打不开：找不到这个服务器，请检查网络或接口地址"
        is SocketTimeoutException -> "超时了：服务器太久没有回应，请稍后再试或换个模型"
        is ConnectException -> "地址打不开：连接被拒绝，请检查地址和端口（Ollama 要在电脑上开着）"
        is SSLException -> "安全连接失败：请检查地址是否以 https:// 开头、手机时间是否正确"
        is IllegalArgumentException -> "接口地址格式不对：${e.message ?: ""}".trimEnd('：')
        is IOException -> "网络出错：${e.message ?: "连接中断"}"
        else -> "AI 请求失败：${e.message ?: e.javaClass.simpleName}"
    }

    /** 从错误返回体里取出 message 字段（OpenAI 风格 {"error":{"message":…}}） */
    fun extractMessage(body: String): String {
        val j = MiniJson.parseOrNull(body) ?: return body.take(120).trim()
        val m = MiniJson.str(MiniJson.path(j, "error", "message")) ?: MiniJson.str(MiniJson.path(j, "message"))
            ?: MiniJson.str(MiniJson.path(j, "error"))
        return (m ?: "").take(160)
    }
}

/**
 * SSE（Server-Sent Events）流解析：一行一行喂进来。
 * 识别 `data: {...}`、`data: [DONE]`，忽略注释行（以冒号开头）和空行；
 * 流里夹带的 `{"error":…}` 会变成失败。
 */
class SseParser {
    var gotText = false
        private set
    var finished = false
        private set
    var finishReason: String? = null
        private set
    var promptTokens: Int? = null
        private set
    var completionTokens: Int? = null
        private set

    fun feed(rawLine: String): AiChunk? {
        val line = rawLine.trimEnd('\r')
        if (line.isEmpty() || line.startsWith(":")) return null
        if (!line.startsWith("data:")) return null
        val data = line.removePrefix("data:").trim()
        if (data == "[DONE]") { finished = true; return AiChunk.Done }
        val j = MiniJson.parseOrNull(data) ?: return null
        MiniJson.path(j, "usage", "prompt_tokens")?.let { promptTokens = (it as? Number)?.toInt() }
        MiniJson.path(j, "usage", "completion_tokens")?.let { completionTokens = (it as? Number)?.toInt() }
        MiniJson.path(j, "error")?.let { err ->
            val msg = MiniJson.str(MiniJson.path(err, "message")) ?: MiniJson.str(err) ?: "服务返回了错误"
            finished = true
            return AiChunk.Failed(AiErrors.fromHttp(400, MiniJson.write(j)).let { if (it.startsWith("请求被拒绝")) "服务返回错误：$msg" else it }, gotText)
        }
        val piece = MiniJson.str(MiniJson.path(j, "choices", 0, "delta", "content"))
            ?: MiniJson.str(MiniJson.path(j, "choices", 0, "message", "content"))
        val reason = MiniJson.str(MiniJson.path(j, "choices", 0, "finish_reason"))
        if (reason != null) finishReason = reason
        if (!piece.isNullOrEmpty()) { gotText = true; return AiChunk.Text(piece) }
        if (reason != null) finished = true
        return null
    }

    /** 流结束（连接关了）时调用：没收到 [DONE] 也没有结束标记 = 中途断开 */
    fun close(): AiChunk =
        if (finished) AiChunk.Done
        else if (gotText) AiChunk.Failed("连接中途断开了，上面是已经收到的部分", partial = true)
        else AiChunk.Failed("服务没有返回内容，请检查模型名或稍后再试", partial = false)
}

object AiNet {
    /** 只允许明文 http 访问本机和局域网地址（Ollama）；其余一律 https */
    fun isPrivateHost(host: String): Boolean {
        val h = host.trim().trim('[', ']').lowercase()
        if (h == "localhost" || h.endsWith(".local")) return true
        val parts = h.split('.')
        if (parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }) {
            val a = parts[0].toInt(); val b = parts[1].toInt()
            return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) || (a == 169 && b == 254)
        }
        if (h.contains(':')) return h == "::1" || h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")
        return false
    }

    /** 检查并规范接口地址：去掉末尾的 / 和误贴的 /chat/completions */
    fun normalizeBase(raw: String): String {
        var u = raw.trim().trimEnd('/')
        if (u.endsWith("/chat/completions")) u = u.removeSuffix("/chat/completions")
        if (u.endsWith("/models")) u = u.removeSuffix("/models")
        if (u.isEmpty()) throw AiException("还没有填接口地址")
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
        val host = runCatching { URI(u).host }.getOrNull() ?: throw AiException("接口地址格式不对")
        if (u.startsWith("http://") && !isPrivateHost(host))
            throw AiException("为了安全，只有电脑上的模型（局域网地址）可以用 http://，其他服务请用 https://")
        return u
    }

    fun isPrivateAddress(addr: InetAddress): Boolean = addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress
}

/** OkHttp 调 OpenAI 兼容接口：流式对话、模型列表、连接测试 */
@Singleton
class AiClient @Inject constructor(base: OkHttpClient) {
    private val client = base.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()
    private val longClient = client.newBuilder()
        .readTimeout(240, TimeUnit.SECONDS)
        .build()
    private val json = "application/json; charset=utf-8".toMediaType()

    data class Target(
        val baseUrl: String,
        val key: String,
        val model: String,
        /** 当前服务、当前模式下要合并进请求体的 JSON 参数。 */
        val thinkingBody: String = "",
    )

    fun requestBody(
        model: String, messages: List<ChatMessage>, stream: Boolean, maxTokens: Int? = null, temperature: Double = 0.4,
        thinkingBody: String = "", tools: List<AiToolSpec>? = null,
    ): String {
        val m = LinkedHashMap<String, Any?>()
        m["model"] = model
        m["messages"] = messages.map { message ->
            val images = message.attachments.mapNotNull { it.dataUrl }
            mapOf(
                "role" to message.role,
                "content" to if (images.isEmpty()) {
                    message.content
                } else {
                    buildList<Any> {
                        add(mapOf("type" to "text", "text" to message.content))
                        images.forEach { url ->
                            add(
                                mapOf(
                                    "type" to "image_url",
                                    "image_url" to mapOf("url" to url),
                                ),
                            )
                        }
                    }
                },
            )
        }
        m["stream"] = stream
        m["temperature"] = temperature
        if (maxTokens != null) m["max_tokens"] = maxTokens
        if (!tools.isNullOrEmpty()) {
            m["tools"] = tools.map { tool ->
                mapOf(
                    "type" to "function",
                    "function" to mapOf(
                        "name" to tool.name,
                        "description" to tool.description,
                        "parameters" to tool.parameters,
                    ),
                )
            }
            m["tool_choice"] = "auto"
            m["parallel_tool_calls"] = false
        }
        AiThinkingBody.parse(thinkingBody).forEach { (key, value) -> m[key] = value }
        return MiniJson.write(m)
    }

    private fun request(t: Target, path: String, body: String?): Request {
        val base = AiNet.normalizeBase(t.baseUrl)
        val b = Request.Builder().url(base + path)
        if (t.key.isNotBlank()) b.header("Authorization", "Bearer ${t.key.trim()}")
        b.header("Accept", if (body != null) "text/event-stream, application/json" else "application/json")
        if (body != null) b.post(body.toRequestBody(json)) else b.get()
        return b.build()
    }

    private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) continuation.resume(response) else response.close()
            }
        })
    }

    /** 流式对话：边生成边返回；最后一定以 Done 或 Failed 结束 */
    fun stream(t: Target, messages: List<ChatMessage>, maxTokens: Int? = null, temperature: Double? = null): Flow<AiChunk> = callbackFlow {
        val trace = currentCoroutineContext()[KnowledgeCallTrace]
        val call: Call? = try {
            if (t.model.isBlank()) throw AiException("还没有填模型名")
            client.newCall(request(t, "/chat/completions", requestBody(
                t.model,
                messages,
                true,
                maxTokens,
                temperature = temperature ?: 0.4,
                thinkingBody = t.thinkingBody,
            )))
        } catch (e: Throwable) {
            trySend(AiChunk.Failed(AiErrors.fromException(e), false))
            null
        }
        if (call == null) {
            close()
            awaitClose { }
            return@callbackFlow
        }
        // 读取放在子协程里；面板关掉（收集方取消）时 awaitClose 里取消请求，阻塞的读取会立刻结束
        launch(Dispatchers.IO) {
          try {
            val resp = call.execute()
            resp.use { r ->
                if (!r.isSuccessful) {
                    val body = r.body?.string() ?: ""
                    trace?.let { KnowledgeCallLogger.transport(it, r.code, null, null, null) }
                    trySend(AiChunk.Failed(AiErrors.fromHttp(r.code, body), false))
                    return@use
                }
                val src = r.body?.source() ?: throw AiException("服务没有返回内容")
                val ctype = r.header("Content-Type") ?: ""
                if (ctype.contains("application/json")) {
                    // 有的服务不支持流式，直接整段返回
                    val all = src.readUtf8()
                    val root = MiniJson.parseOrNull(all)
                    val finishReason = MiniJson.str(MiniJson.path(root, "choices", 0, "finish_reason"))
                    val promptTokens = (MiniJson.path(root, "usage", "prompt_tokens") as? Number)?.toInt()
                    val completionTokens = (MiniJson.path(root, "usage", "completion_tokens") as? Number)?.toInt()
                    trace?.let { KnowledgeCallLogger.transport(it, r.code, promptTokens, completionTokens, finishReason) }
                    val text = MiniJson.str(MiniJson.path(root, "choices", 0, "message", "content"))
                    if (text.isNullOrEmpty()) trySend(AiChunk.Failed("服务没有返回内容：" + AiErrors.extractMessage(all), false))
                    else { trySend(AiChunk.Text(text)); trySend(AiChunk.Done) }
                    return@use
                }
                trace?.let { KnowledgeCallLogger.transport(it, r.code, null, null, null) }
                val parser = SseParser()
                var ended = false
                while (!ended) {
                    val line = try { src.readUtf8Line() } catch (e: IOException) {
                        if (call.isCanceled()) null else { trySend(parser.close()); ended = true; null }
                    } ?: break
                    val c = parser.feed(line) ?: continue
                    trySend(c)
                    if (c !is AiChunk.Text) ended = true
                }
                if (!ended) trySend(parser.close())
                trace?.let {
                    KnowledgeCallLogger.transport(
                        it,
                        r.code,
                        parser.promptTokens,
                        parser.completionTokens,
                        parser.finishReason,
                    )
                }
            }
          } catch (e: Throwable) {
            if (!call.isCanceled()) trySend(AiChunk.Failed(AiErrors.fromException(e), false))
          }
          close()
        }
        awaitClose { call.cancel() }
    }.flowOn(Dispatchers.IO)

    /**
     * Native OpenAI-compatible function calling.
     *
     * Tool-call deltas are assembled until a complete response or finish reason arrives.
     * The caller must not execute a tool before receiving [AiToolStreamChunk.Completed].
     */
    fun streamWithTools(
        t: Target,
        messages: List<ChatMessage>,
        tools: List<AiToolSpec>,
        maxTokens: Int? = null,
        temperature: Double? = null,
    ): Flow<AiToolStreamChunk> = callbackFlow {
        val trace = currentCoroutineContext()[KnowledgeCallTrace]
        val call: Call? = try {
            if (t.model.isBlank()) throw AiException("还没有填模型名")
            if (tools.isEmpty()) throw AiException("没有可用的工具")
            client.newCall(
                request(
                    t,
                    "/chat/completions",
                    requestBody(
                        t.model,
                        messages,
                        true,
                        maxTokens,
                        temperature = temperature ?: 0.4,
                        thinkingBody = t.thinkingBody,
                        tools = tools,
                    ),
                ),
            )
        } catch (e: Throwable) {
            trySend(AiToolStreamChunk.Failed(AiErrors.fromException(e)))
            null
        }
        if (call == null) {
            close()
            awaitClose { }
            return@callbackFlow
        }

        launch(Dispatchers.IO) {
            try {
                val response = call.execute()
                response.use { r ->
                    if (!r.isSuccessful) {
                        val body = r.body?.string() ?: ""
                        trace?.let { KnowledgeCallLogger.transport(it, r.code, null, null, null) }
                        trySend(
                            AiToolStreamChunk.Failed(
                                message = AiErrors.fromHttp(r.code, body),
                                unsupported = ToolCallSupport.isUnsupportedResponse(r.code, body),
                            ),
                        )
                        return@use
                    }

                    val src = r.body?.source() ?: throw AiException("服务没有返回内容")
                    val contentType = r.header("Content-Type") ?: ""
                    if (contentType.contains("application/json")) {
                        val all = src.readUtf8()
                        val root = MiniJson.parseOrNull(all)
                        val finishReason = MiniJson.str(MiniJson.path(root, "choices", 0, "finish_reason"))
                        val promptTokens = (MiniJson.path(root, "usage", "prompt_tokens") as? Number)?.toInt()
                        val completionTokens = (MiniJson.path(root, "usage", "completion_tokens") as? Number)?.toInt()
                        trace?.let {
                            KnowledgeCallLogger.transport(
                                it,
                                r.code,
                                promptTokens,
                                completionTokens,
                                finishReason,
                            )
                        }
                        if (root == null) {
                            trySend(AiToolStreamChunk.Failed("服务返回的 JSON 不完整"))
                        } else if (MiniJson.path(root, "error") != null) {
                            trySend(
                                AiToolStreamChunk.Failed(
                                    "服务返回错误：" + AiErrors.extractMessage(all),
                                    unsupported = ToolCallSupport.isUnsupportedResponse(r.code, all),
                                ),
                            )
                        } else {
                            trySend(AiToolStreamChunk.Completed(OpenAiToolCallParser.response(root)))
                        }
                        return@use
                    }

                    trace?.let { KnowledgeCallLogger.transport(it, r.code, null, null, null) }
                    val parser = ToolCallingSseParser()
                    var ended = false
                    while (!ended) {
                        val line = try {
                            src.readUtf8Line()
                        } catch (e: IOException) {
                            if (call.isCanceled()) null else {
                                trySend(parser.close())
                                ended = true
                                null
                            }
                        } ?: break
                        val chunks = parser.feed(line)
                        chunks.forEach { chunk ->
                            trySend(chunk)
                            if (chunk is AiToolStreamChunk.Completed || chunk is AiToolStreamChunk.Failed) {
                                ended = true
                            }
                        }
                    }
                    if (!ended) trySend(parser.close())
                    trace?.let {
                        KnowledgeCallLogger.transport(
                            it,
                            r.code,
                            parser.promptTokens,
                            parser.completionTokens,
                            parser.finishReason,
                        )
                    }
                }
            } catch (e: Throwable) {
                if (!call.isCanceled()) {
                    trySend(AiToolStreamChunk.Failed(AiErrors.fromException(e)))
                }
            }
            close()
        }
        awaitClose { call.cancel() }
    }.flowOn(Dispatchers.IO)

    /** 一次性对话；知识库调用还会记录 finish_reason 和 usage */
    suspend fun completeDetailed(
        t: Target,
        messages: List<ChatMessage>,
        maxTokens: Int = 16,
        temperature: Double = 0.4,
    ): CompletionResponse = withContext(Dispatchers.IO) {
        if (t.model.isBlank()) throw AiException("还没有填模型名")
        val call = longClient.newCall(request(t, "/chat/completions", requestBody(
            t.model,
            messages,
            false,
            maxTokens,
            temperature = temperature,
            thinkingBody = t.thinkingBody,
        )))
        call.awaitResponse().use { r ->
            val body = r.body?.string() ?: ""
            val root = MiniJson.parseOrNull(body)
            val finishReason = MiniJson.str(MiniJson.path(root, "choices", 0, "finish_reason"))
            val promptTokens = (MiniJson.path(root, "usage", "prompt_tokens") as? Number)?.toInt()
            val completionTokens = (MiniJson.path(root, "usage", "completion_tokens") as? Number)?.toInt()
            currentCoroutineContext()[KnowledgeCallTrace]?.let {
                KnowledgeCallLogger.transport(it, r.code, promptTokens, completionTokens, finishReason)
            }
            if (!r.isSuccessful) throw AiException(AiErrors.fromHttp(r.code, body), r.code)
            val content = MiniJson.str(MiniJson.path(root, "choices", 0, "message", "content"))
                ?: throw AiException("服务返回的格式看不懂：" + AiErrors.extractMessage(body))
            CompletionResponse(content, finishReason, promptTokens, completionTokens)
        }
    }

    suspend fun complete(
        t: Target,
        messages: List<ChatMessage>,
        maxTokens: Int = 16,
        temperature: Double = 0.4,
    ): String = completeDetailed(t, messages, maxTokens, temperature).content

    /** GET /models：列出可用模型；接口不支持时返回空列表（改用手动输入） */
    suspend fun models(t: Target): List<String> = withContext(Dispatchers.IO) {
        client.newCall(request(t, "/models", null)).execute().use { r ->
            val body = r.body?.string() ?: ""
            if (r.code == 401 || r.code == 403) throw AiException(AiErrors.fromHttp(r.code, body))
            if (!r.isSuccessful) return@use emptyList()
            parseModels(body)
        }
    }

    data class TestResult(val ok: Boolean, val message: String, val millis: Long = 0, val models: List<String> = emptyList())

    /** 连接并测试：发一句很短的请求；成功后顺便取模型列表 */
    suspend fun test(t: Target): TestResult {
        val start = System.currentTimeMillis()
        return try {
            complete(t, listOf(ChatMessage("user", "请只回复：好")), maxTokens = 8)
            val ms = System.currentTimeMillis() - start
            val list = runCatching { models(t) }.getOrDefault(emptyList())
            TestResult(true, "已连接 · 响应 %.1f 秒".format(ms / 1000f), ms, list)
        } catch (e: Throwable) {
            TestResult(false, AiErrors.fromException(e))
        }
    }

    companion object {
        fun parseModels(body: String): List<String> {
            val j = MiniJson.parseOrNull(body)
            val data = MiniJson.arr(MiniJson.path(j, "data")) ?: MiniJson.arr(MiniJson.path(j, "models")) ?: MiniJson.arr(j) ?: return emptyList()
            return data.mapNotNull { MiniJson.str(MiniJson.path(it, "id")) ?: MiniJson.str(MiniJson.path(it, "name")) ?: MiniJson.str(it) }
                .filter { it.isNotBlank() }.distinct().sorted()
        }
    }
}
