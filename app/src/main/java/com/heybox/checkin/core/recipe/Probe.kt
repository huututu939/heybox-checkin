package com.heybox.checkin.core.recipe

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.util.Locale

internal const val PROBE_MAX_REQUEST_BYTES = 64 * 1024
internal const val PROBE_MAX_RESPONSE_BYTES = 64 * 1024
internal const val PROBE_TIMEOUT_MS = 15_000
internal const val PROBE_MAX_REDIRECTS = 2
internal const val PROBE_MAX_DOMAINS = 20

internal class ProbeException(val code: String, message: String) : Exception(message)

internal data class ProbeRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
)

internal data class ProbeResult(
    val url: String,
    val status: Int,
    val headers: Map<String, String>,
    val body: String,
    val truncated: Boolean,
)

internal data class ProbeHttpResponse(
    val status: Int,
    val headers: Map<String, List<String>>,
    val body: String,
    val truncated: Boolean,
)

internal interface ProbeHttp {
    fun send(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): ProbeHttpResponse
}

internal object UrlProbeHttp : ProbeHttp {
    override fun send(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): ProbeHttpResponse {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.instanceFollowRedirects = false
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }
        if (body != null) {
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val status = conn.responseCode
        val stream = if (status in 200..299) conn.inputStream else conn.errorStream
        val out = ByteArrayOutputStream()
        var truncated = false
        if (stream != null) {
            stream.use { input ->
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    val remaining = PROBE_MAX_RESPONSE_BYTES - out.size()
                    if (remaining <= 0) {
                        truncated = true
                        break
                    }
                    if (read > remaining) {
                        out.write(buffer, 0, remaining)
                        truncated = true
                        break
                    }
                    out.write(buffer, 0, read)
                }
            }
        }
        val responseHeaders = conn.headerFields
            .filterKeys { it != null }
            .map { (name, values) -> name.lowercase(Locale.ROOT) to values.orEmpty() }
            .toMap()
        conn.disconnect()
        return ProbeHttpResponse(
            status = status,
            headers = responseHeaders,
            body = out.toByteArray().toString(Charsets.UTF_8),
            truncated = truncated,
        )
    }
}

/**
 * 协议探针：Agent 用来查看一个接口的 HTTP 状态 / 响应头 / 响应体。
 *
 * 硬限制（用户 2026-12-31 确认）：只 GET/POST；不携带任何盒签凭据；
 * 禁 Host / Content-Length / Cookie 头；请求体与响应体各 64KB；超时 15 秒；
 * 最多重定向 2 次且每一跳重新过 [NetworkGuard]；单窗口最多探 20 个不同域名。
 */
internal class Probe(
    private val allowHttpDomains: Set<String> = emptySet(),
    private val http: ProbeHttp = UrlProbeHttp,
    private val resolve: (String) -> List<InetAddress> = NetworkGuard::defaultResolve,
) {
    fun execute(request: ProbeRequest, domains: MutableSet<String>? = null): ProbeResult {
        val method = request.method.trim().uppercase(Locale.ROOT)
        if (method != "GET" && method != "POST") {
            throw ProbeException("BAD_REQUEST", "PROBE 只支持 GET / POST")
        }
        val headers = validateHeaders(request.headers)
        val body = request.body
        if (method == "GET" && body != null) {
            throw ProbeException("BAD_REQUEST", "GET 请求不能带请求体")
        }
        if (body != null && body.toByteArray(Charsets.UTF_8).size > PROBE_MAX_REQUEST_BYTES) {
            throw ProbeException("BAD_REQUEST", "PROBE 请求体不能超过 64KB")
        }
        val bodyBytes = body?.toByteArray(Charsets.UTF_8)?.size ?: 0
        if (headers.entries.sumOf { (name, value) -> name.length + value.length } + bodyBytes > 16 * 1024) {
            throw ProbeException("BAD_REQUEST", "请求头与请求体过大")
        }
        val started = System.currentTimeMillis()

        var currentUrl = request.url.trim()
        var currentMethod = method
        var currentBody = body
        var redirects = 0
        while (true) {
            val parsed = try {
                NetworkGuard.checkUrl(currentUrl, allowHttpDomains, resolve)
            } catch (e: NetworkGuard.BlockedException) {
                throw ProbeException("NETWORK_BLOCKED", e.message ?: "地址被拒绝")
            }
            if (domains != null && parsed.host !in domains) {
                if (domains.size >= PROBE_MAX_DOMAINS) {
                    throw ProbeException("QUOTA_EXCEEDED", "单次窗口最多探测 $PROBE_MAX_DOMAINS 个不同域名")
                }
                domains.add(parsed.host)
            }
            val remaining = PROBE_TIMEOUT_MS - (System.currentTimeMillis() - started).toInt()
            if (remaining <= 0) throw ProbeException("TIMEOUT", "探测超时（15 秒）")
            val response = try {
                http.send(
                    method = currentMethod,
                    url = currentUrl,
                    headers = headers,
                    body = currentBody,
                    connectTimeoutMs = minOf(5_000, remaining),
                    readTimeoutMs = remaining,
                )
            } catch (e: SocketTimeoutException) {
                throw ProbeException("TIMEOUT", "探测超时（15 秒）")
            } catch (e: IOException) {
                throw ProbeException("NETWORK_ERROR", "请求失败：${e.javaClass.simpleName}")
            } catch (e: ProbeException) {
                throw e
            } catch (e: Exception) {
                throw ProbeException("NETWORK_ERROR", "请求失败：${e.javaClass.simpleName}")
            }
            if (System.currentTimeMillis() - started > PROBE_TIMEOUT_MS) {
                throw ProbeException("TIMEOUT", "探测超时（15 秒）")
            }

            val location = response.headers.entries
                .firstOrNull { it.key.equals("location", ignoreCase = true) }
                ?.value?.firstOrNull()?.trim()
            if (response.status in REDIRECT_CODES && !location.isNullOrBlank()) {
                redirects++
                if (redirects > PROBE_MAX_REDIRECTS) {
                    throw ProbeException("NETWORK_BLOCKED", "重定向超过 $PROBE_MAX_REDIRECTS 次")
                }
                currentUrl = try {
                    URI(currentUrl).resolve(location).toString()
                } catch (e: Exception) {
                    throw ProbeException("BAD_REQUEST", "重定向地址不合法")
                }
                if (response.status == 301 || response.status == 302 || response.status == 303) {
                    currentMethod = "GET"
                    currentBody = null
                }
                continue
            }

            val outHeaders = LinkedHashMap<String, String>()
            for ((name, values) in response.headers) {
                val lower = name.lowercase(Locale.ROOT)
                if (lower == "set-cookie" || lower == "set-cookie2") continue
                if (outHeaders.size >= 50) break
                outHeaders[lower] = values.joinToString(", ").take(1024)
            }
            val rawBytes = response.body.toByteArray(Charsets.UTF_8)
            val truncated = response.truncated || rawBytes.size > PROBE_MAX_RESPONSE_BYTES
            val text = if (rawBytes.size > PROBE_MAX_RESPONSE_BYTES) {
                rawBytes.copyOf(PROBE_MAX_RESPONSE_BYTES).toString(Charsets.UTF_8)
            } else {
                response.body
            }
            return ProbeResult(
                url = currentUrl,
                status = response.status,
                headers = outHeaders,
                body = text,
                truncated = truncated,
            )
        }
    }

    private fun validateHeaders(raw: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var total = 0
        for ((name, value) in raw) {
            val key = name.trim()
            if (key.isEmpty() || key.any { it <= ' ' } || key.any { it == ':' || it == '\r' || it == '\n' }) {
                throw ProbeException("BAD_REQUEST", "请求头名不合法：$name")
            }
            if (key.lowercase(Locale.ROOT) in BANNED_HEADERS) {
                throw ProbeException("BAD_REQUEST", "PROBE 不允许设置请求头 $key")
            }
            if (value.any { it == '\r' || it == '\n' || it.code < 0x20 && it != '\t' }) {
                throw ProbeException("BAD_REQUEST", "请求头 $key 含控制字符")
            }
            total += key.length + value.length
            if (out.size >= 30 || total > 16 * 1024) {
                throw ProbeException("BAD_REQUEST", "请求头过多或过大")
            }
            out[key] = value
        }
        return out
    }

    private companion object {
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        val BANNED_HEADERS = setOf("host", "content-length", "cookie")
    }
}
