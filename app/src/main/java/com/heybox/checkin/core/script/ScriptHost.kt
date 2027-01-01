package com.heybox.checkin.core.script

import android.content.Context
import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.ResponseTooLargeException
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.recipe.NetworkGuard
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.FailureKind
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 脚本宿主实现：同步 crypto/KV/log + 异步 HTTP/sleep。
 *
 * 网络请求全部走传入的 [Transport]（生产环境是 BudgetTransport + LoggingTransport + RetryingTransport），
 * 并复用 [NetworkGuard] 的 https / 私网 / 回环 / 云元数据校验；脚本声明的域名白名单逐跳校验。
 * 宿主线程上也套一层 `AppLog.withRuntimeSecrets`，避免 LoggingTransport 把凭据写进日志。
 *
 * 已知限制（DNS rebinding）：发起请求前按 [resolve] 解析域名并拒绝私网 / 回环 / 云元数据地址，
 * 但 `HttpURLConnection` 建立连接时会重新解析 DNS。校验通过后、真正连接前 DNS 结果若被换成内网地址，
 * 这一层拦不住（TOCTOU 窗口）；白名单域名由用户导入时确认，https 证书仍校验目标主机名。
 */
internal class ScriptHost(
    private val context: Context,
    private val script: Script,
    credentials: Map<String, String>,
    private val transport: Transport,
    private val deadlineEpochMs: Long,
    private val onStage: (String) -> Unit,
    private val complete: (Long, Boolean, String) -> Unit,
    private val resolve: (String) -> List<InetAddress> = NetworkGuard::defaultResolve,
) : QuickJsHost, AutoCloseable {

    private val secretValues: List<String> = credentials.values.toList()
    private val kv = ScriptKv(context, script.id)
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "heybox-script-http").apply { isDaemon = true }
    }
    private val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "heybox-script-timer").apply { isDaemon = true }
    }
    private val futures = ConcurrentLinkedQueue<Future<*>>()
    private val requestCount = AtomicInteger(0)
    private val sleepCount = AtomicInteger(0)
    private val credentialUpdates = LinkedHashMap<String, String>()

    private val stateLock = Any()

    @Volatile
    private var closed = false

    @Volatile
    private var sawSessionStatus = false

    @Volatile
    private var sawRateLimitStatus = false

    @Volatile
    private var sawServerStatus = false

    @Volatile
    private var sawNetworkError = false

    /** 本次脚本运行观测到的最相关的失败分类：401/403 优先，其次 429、网络异常、5xx。 */
    fun failureKind(): FailureKind = when {
        sawSessionStatus -> FailureKind.SESSION
        sawRateLimitStatus -> FailureKind.RATE_LIMIT
        sawNetworkError -> FailureKind.NETWORK
        sawServerStatus -> FailureKind.SERVER
        else -> FailureKind.OTHER
    }

    private fun recordStatus(status: Int) {
        when {
            status == 401 || status == 403 -> sawSessionStatus = true
            status == 429 -> sawRateLimitStatus = true
            status in 500..599 -> sawServerStatus = true
        }
    }

    /** 阶段回调只在脚本还没结束的时候触发；超时/取消后不再回调上层。 */
    private fun notifyStage(stage: String) {
        synchronized(stateLock) {
            if (closed) throw ScriptHttpException("脚本已结束")
            onStage(stage)
        }
    }

    override fun sync(method: String, argsJson: String): String {
        return try {
            val args = if (argsJson.isBlank()) JSONArray() else JSONArray(argsJson)
            val value: Any? = when (method) {
                "log" -> {
                    log(args)
                    null
                }
                "crypto.md5" -> ScriptCrypto.md5(strArg(args, 0))
                "crypto.sha1" -> ScriptCrypto.sha1(strArg(args, 0))
                "crypto.sha256" -> ScriptCrypto.sha256(strArg(args, 0))
                "crypto.hmacMd5" -> ScriptCrypto.hmacMd5(strArg(args, 0), strArg(args, 1))
                "crypto.hmacSha256" -> ScriptCrypto.hmacSha256(strArg(args, 0), strArg(args, 1))
                "crypto.base64Encode" -> ScriptCrypto.base64Encode(strArg(args, 0))
                "crypto.base64Decode" -> ScriptCrypto.base64Decode(strArg(args, 0))
                "crypto.base64UrlEncode" -> ScriptCrypto.base64UrlEncode(strArg(args, 0))
                "crypto.urlEncode" -> ScriptCrypto.urlEncode(strArg(args, 0))
                "crypto.aesCbcEncrypt" -> ScriptCrypto.aesCbcEncrypt(strArg(args, 0), strArg(args, 1), strArg(args, 2))
                "crypto.aesCbcDecrypt" -> ScriptCrypto.aesCbcDecrypt(strArg(args, 0), strArg(args, 1), strArg(args, 2))
                "crypto.aesEcbEncrypt" -> ScriptCrypto.aesEcbEncrypt(strArg(args, 0), strArg(args, 1))
                "crypto.aesEcbDecrypt" -> ScriptCrypto.aesEcbDecrypt(strArg(args, 0), strArg(args, 1))
                "crypto.randomHex" -> ScriptCrypto.randomHex(intArg(args, 0))
                "kv.get" -> kv.get(strArg(args, 0))
                "kv.set" -> {
                    kv.set(strArg(args, 0), strArg(args, 1))
                    null
                }
                "kv.remove" -> {
                    kv.remove(strArg(args, 0))
                    null
                }
                "credential.set" -> {
                    val key = strArg(args, 0)
                    val value = strArg(args, 1)
                    if (!script.builtIn || !script.writableCredentials) {
                        throw IllegalArgumentException("脚本不能写回凭据")
                    }
                    if (key !in script.credential.allKeys) {
                        throw IllegalArgumentException("只能更新脚本声明的凭据键")
                    }
                    if (value.length > MAX_CREDENTIAL_VALUE_CHARS) {
                        throw IllegalArgumentException("凭据值过长")
                    }
                    synchronized(credentialUpdates) { credentialUpdates[key] = value }
                    null
                }
                else -> return errorJson("未知宿主方法：$method")
            }
            okJson(value)
        } catch (e: Exception) {
            errorJson(e.message?.take(200)?.takeIf { it.isNotBlank() } ?: "宿主调用失败")
        }
    }

    override fun startHttp(id: Long, requestJson: String) {
        if (closed) {
            complete(id, false, "脚本已结束")
            return
        }
        if (requestCount.incrementAndGet() > MAX_REQUESTS) {
            complete(id, false, "超过单次脚本请求上限（$MAX_REQUESTS 次）")
            return
        }
        try {
            val future = executor.submit {
                if (closed) {
                    complete(id, false, "脚本已结束")
                    return@submit
                }
                try {
                    val payload = AppLog.withRuntimeSecrets(secretValues) { executeHttp(requestJson) }
                    if (!closed) complete(id, true, payload)
                } catch (e: Exception) {
                    if (e is IOException) sawNetworkError = true
                    if (!closed) {
                        complete(id, false, e.message?.take(200)?.takeIf { it.isNotBlank() } ?: "HTTP 请求失败")
                    }
                }
            }
            futures.add(future)
        } catch (e: RejectedExecutionException) {
            complete(id, false, "脚本已结束")
        }
    }

    override fun startTimer(id: Long, delayMs: Long) {
        if (closed) {
            complete(id, false, "脚本已结束")
            return
        }
        if (delayMs < 0 || delayMs > MAX_SLEEP_MS) {
            complete(id, false, "sleep 只能在 0~$MAX_SLEEP_MS ms 之间")
            return
        }
        if (sleepCount.incrementAndGet() > MAX_SLEEPS) {
            complete(id, false, "sleep 次数超过上限")
            return
        }
        try {
            val future = scheduler.schedule(
                { if (!closed) complete(id, true, "null") },
                delayMs,
                TimeUnit.MILLISECONDS,
            )
            futures.add(future)
        } catch (e: RejectedExecutionException) {
            complete(id, false, "脚本已结束")
        }
    }

    /** 内置脚本在声明范围内更新过的凭据（脚本成功结束后由 ScriptRunner 带回）。 */
    fun credentialUpdates(): Map<String, String> = synchronized(credentialUpdates) {
        credentialUpdates.toMap()
    }

    override fun cancelAll() {
        val alreadyClosed = synchronized(stateLock) {
            val wasClosed = closed
            closed = true
            wasClosed
        }
        if (alreadyClosed) return
        futures.forEach { it.cancel(true) }
        futures.clear()
        executor.shutdownNow()
        scheduler.shutdownNow()
    }

    override fun close() = cancelAll()

    private fun executeHttp(requestJson: String): String {
        val request = JSONObject(requestJson)
        var method = request.optString("method", "GET").trim().uppercase(Locale.ROOT).ifEmpty { "GET" }
        if (method !in ALLOWED_METHODS) throw ScriptHttpException("不支持的 HTTP 方法：$method")
        var url = request.optString("url", "").trim()
        if (url.isEmpty()) throw ScriptHttpException("请求缺少 url")
        val headers = parseHeaders(request.optJSONObject("headers"))
        var body: String? = if (!request.has("body") || request.isNull("body")) {
            null
        } else {
            val raw = request.opt("body")
            if (raw is String) raw else raw.toString()
        }
        if (method == "GET" && body != null) throw ScriptHttpException("GET 请求不能带请求体")
        if (body != null && body.toByteArray(Charsets.UTF_8).size > MAX_REQUEST_BODY_BYTES) {
            throw ScriptHttpException("请求体超过 ${MAX_REQUEST_BODY_BYTES / 1024} KB")
        }

        var previousHost: String? = null
        for (hop in 0..MAX_REDIRECTS) {
            if (closed) throw ScriptHttpException("脚本已结束")
            val parsed = validateUrl(url)
            if (previousHost != null && previousHost != parsed.host) {
                // 跨域重定向不转发 Cookie / Authorization
                headers.remove("cookie")
                headers.remove("authorization")
            }
            previousHost = parsed.host
            val remaining = (deadlineEpochMs - System.currentTimeMillis()).coerceAtLeast(500L)
            val prepared = PreparedRequest(
                url = parsed.raw,
                headers = headers.toMap(),
                body = if (method == "GET") null else body,
                method = method,
                connectTimeoutMs = minOf(10_000L, remaining).toInt().coerceAtLeast(500),
                readTimeoutMs = minOf(20_000L, remaining).toInt().coerceAtLeast(500),
                maxResponseBytes = MAX_RESPONSE_BYTES,
            )
            notifyStage("脚本请求 $method ${parsed.host}")
            try {
                val response = transport.executeWithHeaders(prepared)
                recordStatus(response.status)
                if (response.body.toByteArray(Charsets.UTF_8).size > MAX_RESPONSE_BYTES) {
                    throw ScriptHttpException("响应体超过 ${MAX_RESPONSE_BYTES / 1024 / 1024} MB")
                }
                return responseToJson(response.status, response.headers, response.body)
            } catch (e: ResponseTooLargeException) {
                throw ScriptHttpException("响应体超过 ${MAX_RESPONSE_BYTES / 1024 / 1024} MB")
            } catch (e: HeyboxHttpException) {
                if (e.status in REDIRECT_STATUSES) {
                    val location = e.responseHeaders["location"]?.firstOrNull()?.takeIf { it.isNotBlank() }
                        ?: throw ScriptHttpException("重定向缺少 Location")
                    if (hop >= MAX_REDIRECTS) throw ScriptHttpException("重定向超过 $MAX_REDIRECTS 次")
                    val nextUrl = try {
                        URI(parsed.raw).resolve(location.trim()).toString()
                    } catch (ex: Exception) {
                        throw ScriptHttpException("重定向地址不合法")
                    }
                    if (e.status == 303 || ((e.status == 301 || e.status == 302) && method == "POST")) {
                        method = "GET"
                        body = null
                    }
                    url = nextUrl
                    continue
                }
                recordStatus(e.status)
                if (e.rawBody.toByteArray(Charsets.UTF_8).size > MAX_RESPONSE_BYTES) {
                    throw ScriptHttpException("响应体超过 ${MAX_RESPONSE_BYTES / 1024 / 1024} MB")
                }
                return responseToJson(e.status, e.responseHeaders, e.rawBody)
            }
        }
        throw ScriptHttpException("重定向超过 $MAX_REDIRECTS 次")
    }

    private fun validateUrl(raw: String): NetworkGuard.Url {
        val parsed = try {
            NetworkGuard.parse(raw)
        } catch (e: NetworkGuard.BlockedException) {
            throw ScriptHttpException(e.message ?: "URL 不合法")
        }
        if (parsed.scheme != "https") throw ScriptHttpException("只允许 https 请求")
        if (parsed.port != 443) throw ScriptHttpException("只允许 https 默认端口（443）")
        if (parsed.host !in script.domains) throw ScriptHttpException("域名不在脚本白名单：${parsed.host}")
        try {
            NetworkGuard.checkUrl(parsed.raw, allowHttpDomains = emptySet(), resolve = resolve)
        } catch (e: NetworkGuard.BlockedException) {
            throw ScriptHttpException(e.message ?: "地址不允许访问")
        }
        return parsed
    }

    private fun parseHeaders(raw: JSONObject?): MutableMap<String, String> {
        val out = LinkedHashMap<String, String>()
        if (raw == null) return out
        if (raw.length() > MAX_HEADERS) throw ScriptHttpException("请求头最多 $MAX_HEADERS 个")
        val keys = raw.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            if (name.isEmpty() || name.length > 128) throw ScriptHttpException("请求头名称不合法")
            if (name.any { it.isWhitespace() || it == ':' || it.code < 0x20 || it.code == 0x7f }) {
                throw ScriptHttpException("请求头名称不合法：$name")
            }
            val lower = name.lowercase(Locale.ROOT)
            if (lower in BANNED_HEADERS) throw ScriptHttpException("不允许设置请求头：$name")
            val value = raw.opt(name)
            if (value !is String) throw ScriptHttpException("请求头 $name 的值必须是字符串")
            if (value.length > 4096 || value.any { it == '\r' || it == '\n' || it.code == 0 }) {
                throw ScriptHttpException("请求头 $name 的值不合法")
            }
            out[name] = value
        }
        return out
    }

    private fun responseToJson(status: Int, headers: Map<String, List<String>>, body: String): String {
        val headerJson = JSONObject()
        headers.forEach { (name, values) ->
            val key = name.lowercase(Locale.ROOT)
            headerJson.put(key, if (key == "set-cookie") values.joinToString("\n") else values.joinToString(", "))
        }
        return JSONObject().apply {
            put("status", status)
            put("headers", headerJson)
            put("body", body)
        }.toString()
    }

    private fun log(args: JSONArray) {
        val parts = ArrayList<String>()
        var total = 0
        for (i in 0 until args.length()) {
            val text = (args.opt(i)?.toString() ?: "").take(200)
            if (total + text.length > MAX_LOG_CHARS) break
            parts.add(text)
            total += text.length
        }
        if (parts.isNotEmpty()) AppLog.info(context, "script", "脚本日志：${parts.joinToString(" ")}")
    }

    private fun strArg(args: JSONArray, index: Int): String {
        require(index < args.length()) { "缺少第 ${index + 1} 个参数" }
        val value = args.opt(index)
        require(value is String) { "第 ${index + 1} 个参数必须是字符串" }
        return value
    }

    private fun intArg(args: JSONArray, index: Int): Int {
        require(index < args.length()) { "缺少第 ${index + 1} 个参数" }
        val value = args.opt(index) as? Number ?: throw IllegalArgumentException("第 ${index + 1} 个参数必须是数字")
        return value.toInt()
    }

    private fun okJson(value: Any?): String = JSONObject().apply {
        put("ok", true)
        put("value", value ?: JSONObject.NULL)
    }.toString()

    private fun errorJson(message: String): String = JSONObject().apply {
        put("ok", false)
        put("error", message)
    }.toString()

    private class ScriptHttpException(message: String) : Exception(message)

    private companion object {
        const val MAX_REQUESTS = 30
        const val MAX_HEADERS = 30
        const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
        const val MAX_REQUEST_BODY_BYTES = 1024 * 1024
        const val MAX_REDIRECTS = 3
        const val MAX_SLEEP_MS = 5_000L
        const val MAX_SLEEPS = 20
        const val MAX_LOG_CHARS = 1_000
        const val MAX_CREDENTIAL_VALUE_CHARS = 8_192
        val ALLOWED_METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE")
        val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
        val BANNED_HEADERS = setOf(
            "host", "content-length", "connection", "transfer-encoding",
            "proxy-connection", "proxy-authorization", "proxy-authenticate",
            "te", "trailer", "upgrade",
        )
    }
}
