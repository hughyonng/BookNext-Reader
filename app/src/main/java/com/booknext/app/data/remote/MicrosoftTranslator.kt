package com.booknext.app.data.remote

import com.booknext.app.ai.MiniJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 必应网页翻译（微软翻译）的纯逻辑部分（可单元测试，不联网）。
 *
 * 为什么不用 Edge 浏览器内置翻译的那套接口：它发临时令牌的地址 edge.microsoft.com/translate/auth
 * 从 2026 年 8 月起返回 404（开源插件 kiss-translator #977、Read Frog 公告都提到），已经用不了。
 * 必应网页（bing.com/translator）自己用的接口不要 Key、不要登录、也不需要 Cookie：
 * 1. GET https://<主机>/translator，从页面里取出 IG、data-iid、params_AbusePreventionHelper=[key,"token",有效期毫秒]；
 * 2. POST https://<主机>/ttranslatev3?isVertical=1&IG=..&IID=..，表单 fromLang/to/text/token/key。
 * 国内访问 www.bing.com 会被跳到 cn.bing.com，所以先连 cn.bing.com，不行再连 www.bing.com。
 */
object BingWeb {
    /** 先国内站，再国际站 */
    val HOSTS = listOf("cn.bing.com", "www.bing.com")

    /** 网页接口一次最多 1000 字，更长的切开分几次翻 */
    const val MAX_CHARS = 1000

    /** 参数最多用 50 分钟（页面给的有效期是 1 小时，留出余量） */
    const val MAX_PARAMS_AGE_MS = 50 * 60 * 1000L

    const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0"

    /** 从翻译页取出的参数（token、key 只放在内存里，不写进日志和文件） */
    data class Params(
        val host: String,
        val ig: String,
        val iid: String,
        val key: String,
        val token: String,
        val fetchedAt: Long,
        val ttlMs: Long,
    )

    private val IG_RE = Regex("""IG:"([0-9A-Za-z]+)"""")
    private val IID_RE = Regex("""data-iid="([^"]+)"""")
    private val ABUSE_RE = Regex("""params_AbusePreventionHelper\s*=\s*\[\s*(\d+)\s*,\s*"([^"]+)"\s*,\s*(\d+)\s*]""")

    /** 解析翻译页；页面格式变了（取不到 IG 或 token）返回 null */
    fun parseParams(host: String, html: String, now: Long): Params? {
        val ig = IG_RE.find(html)?.groupValues?.get(1) ?: return null
        val m = ABUSE_RE.find(html) ?: return null
        val iid = IID_RE.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: "translator.5028"
        val ttl = m.groupValues[3].toLongOrNull()?.takeIf { it > 0 } ?: MAX_PARAMS_AGE_MS
        return Params(host, ig, iid, m.groupValues[1], m.groupValues[2], now, ttl)
    }

    /** 参数还能不能用：超过页面给的有效期或 50 分钟都算过期；时间倒退（改了系统时间）也算过期 */
    fun isFresh(p: Params, now: Long): Boolean {
        val age = now - p.fetchedAt
        return age in 0 until minOf(p.ttlMs, MAX_PARAMS_AGE_MS)
    }

    /** 我们的语言代码 → 必应的语言代码 */
    fun langCode(code: String): String = when (code.trim()) {
        "", "auto" -> "auto-detect"
        "zh", "zh-CN", "zh-SG", "zh-Hans" -> "zh-Hans"
        "zh-TW", "zh-HK", "zh-MO", "zh-Hant" -> "zh-Hant"
        else -> code.trim()
    }

    /** 解析的结果：成功给译文；失败给状态码（有的话）和原因，[retry] 表示重新取参数后值得再试一次 */
    sealed interface Result {
        data class Ok(val text: String, val detected: String?) : Result
        data class Err(val code: Int?, val message: String, val retry: Boolean) : Result
    }

    /** 解析 ttranslatev3 的返回 */
    fun parseResult(body: String?): Result {
        val b = body?.trim().orEmpty()
        if (b.isEmpty()) return Result.Err(null, "微软翻译没有返回内容", retry = true)
        val v = MiniJson.parseOrNull(b) ?: return Result.Err(null, "微软翻译返回的格式看不懂", retry = true)
        MiniJson.obj(v)?.let { o ->
            // 出错时返回的是一个对象，例如 {"statusCode":205}（参数过期）、{"ShowCaptcha":true}（要验证码）
            if (o["ShowCaptcha"] == true) return Result.Err(null, "微软翻译要求验证（请求太频繁，过一会儿再试）", retry = false)
            val code = (o["statusCode"] as? Number)?.toInt()
            val msg = MiniJson.str(o["errorMessage"])?.takeIf { it.isNotBlank() }
            return when (code) {
                205, 400, 401, 403 -> Result.Err(code, msg ?: "微软翻译的临时参数过期了", retry = true)
                429 -> Result.Err(code, "微软翻译请求太频繁，过一会儿再试", retry = false)
                else -> Result.Err(code, msg ?: "微软翻译出错（${code ?: "未知"}）", retry = code == null)
            }
        }
        val first = MiniJson.obj(MiniJson.arr(v)?.firstOrNull())
            ?: return Result.Err(null, "微软翻译没有给出译文", retry = false)
        val tr = MiniJson.obj(MiniJson.arr(first["translations"])?.firstOrNull())
        val text = MiniJson.str(tr?.get("text"))
        if (text.isNullOrEmpty()) return Result.Err(null, "微软翻译没有给出译文", retry = false)
        val detected = MiniJson.str(MiniJson.obj(first["detectedLanguage"])?.get("language"))
        return Result.Ok(text, detected)
    }

    /**
     * 长文本按句子切成每段不超过 [max] 个字（尽量在句号、问号、换行处切；一句话本身超过 [max] 时硬切）。
     * 各段原样保留空白，拼回去和原文一样。
     */
    fun splitText(text: String, max: Int = MAX_CHARS): List<String> {
        require(max > 0) { "max 必须大于 0" }
        if (text.length <= max) return if (text.isEmpty()) emptyList() else listOf(text)
        val out = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            val end = minOf(start + max, text.length)
            if (end == text.length) { out += text.substring(start); break }
            // 在 [start, end) 里从后往前找最后一个句末标点
            var cut = -1
            for (i in end - 1 downTo start + max / 3) {
                if (text[i] in "。！？!?；;\n" || (text[i] == '.' && i + 1 < text.length && text[i + 1].isWhitespace())) { cut = i + 1; break }
            }
            if (cut <= start) cut = end
            out += text.substring(start, cut)
            start = cut
        }
        return out
    }
}

/**
 * 微软翻译（必应网页翻译）：不要 Key，国内一般不用代理就能连。
 * 参数缓存在内存里，过期或被拒时重新取；国内站连不上再试国际站。
 */
@Singleton
class MicrosoftTranslator @Inject constructor() {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val lock = Mutex()
    @Volatile private var cached: BingWeb.Params? = null

    suspend fun translate(text: String, targetLang: String = "zh-CN"): TranslationResult {
        if (text.isBlank()) return TranslationResult(false, error = "没有文字可翻译")
        return withContext(Dispatchers.IO) {
            val to = BingWeb.langCode(targetLang)
            val sb = StringBuilder()
            var detected = ""
            for (part in BingWeb.splitText(text)) {
                if (part.isBlank()) { sb.append(part); continue }
                val r = translatePart(part, to)
                if (!r.success) return@withContext r
                sb.append(r.text)
                if (detected.isEmpty()) detected = r.sourceLang
            }
            TranslationResult(sb.isNotEmpty(), sb.toString(), detected, if (sb.isEmpty()) "微软翻译没有给出译文" else "")
        }
    }

    /** 翻一段（不超过 1000 字）：先用缓存的参数；被拒就重新取参数再试一次；这个主机不行换下一个 */
    private suspend fun translatePart(text: String, to: String): TranslationResult {
        var lastErr = "连不上微软翻译"
        val hosts = cached?.host?.let { h -> listOf(h) + BingWeb.HOSTS.filter { it != h } } ?: BingWeb.HOSTS
        for (host in hosts) {
            for (attempt in 0..1) {
                val p: BingWeb.Params? = try { params(host, force = attempt == 1) } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    lastErr = netError(e); null
                }
                if (p == null) break
                val body: String? = try { post(p, text, to) } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    lastErr = netError(e); null
                }
                if (body == null) break
                when (val r = BingWeb.parseResult(body)) {
                    is BingWeb.Result.Ok -> return TranslationResult(true, r.text, r.detected ?: "")
                    is BingWeb.Result.Err -> {
                        lastErr = r.message
                        android.util.Log.w("BookNext", "微软翻译（${p.host}）：${r.message}（状态 ${r.code}）")
                        if (!r.retry) return TranslationResult(false, error = r.message)
                        // 参数可能过期了：下一轮重新取
                        lock.withLock { if (cached === p) cached = null }
                    }
                }
            }
        }
        return TranslationResult(false, error = lastErr)
    }

    /** 取翻译页参数（缓存没过期就直接用） */
    private suspend fun params(host: String, force: Boolean): BingWeb.Params? {
        val now = System.currentTimeMillis()
        if (!force) {
            val current = cached
            if (current != null && current.host == host && BingWeb.isFresh(current, now)) return current
        }
        val req = Request.Builder().url("https://$host/translator")
            .header("User-Agent", BingWeb.USER_AGENT)
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .build()
        val fetched = client.newCall(req).awaitResponse().use { resp ->
            if (!resp.isSuccessful) throw java.io.IOException("打开翻译页失败（HTTP ${resp.code}）")
            // 国内访问 www 会被跳到 cn：参数要和真正打开的那个主机配套
            val finalHost = resp.request.url.host
            val html = resp.body?.string().orEmpty()
            val p = BingWeb.parseParams(finalHost, html, now)
                ?: throw java.io.IOException("微软翻译的页面格式变了，取不到参数")
            p
        }
        return lock.withLock {
            val newest = cached
            if (newest != null && newest.fetchedAt >= fetched.fetchedAt && BingWeb.isFresh(newest, System.currentTimeMillis())) {
                newest
            } else {
                cached = fetched
                fetched
            }
        }
    }

    private suspend fun post(p: BingWeb.Params, text: String, to: String): String {
        val form = FormBody.Builder()
            .add("fromLang", "auto-detect")
            .add("to", to)
            .add("text", text)
            .add("token", p.token)
            .add("key", p.key)
            .build()
        val req = Request.Builder()
            .url("https://${p.host}/ttranslatev3?isVertical=1&IG=${p.ig}&IID=${p.iid}")
            .header("User-Agent", BingWeb.USER_AGENT)
            .header("Referer", "https://${p.host}/translator")
            .header("Origin", "https://${p.host}")
            .post(form)
            .build()
        client.newCall(req).awaitResponse().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (resp.code == 429) return """{"statusCode":429}"""
            if (!resp.isSuccessful && body.isBlank()) return """{"statusCode":${resp.code}}"""
            return body
        }
    }

    private fun netError(e: Exception): String = when (e) {
        is java.net.UnknownHostException -> "连不上微软翻译（找不到服务器，检查网络）"
        is java.net.SocketTimeoutException -> "连接微软翻译超时"
        else -> e.message?.takeIf { it.isNotBlank() } ?: "连不上微软翻译"
    }
}
