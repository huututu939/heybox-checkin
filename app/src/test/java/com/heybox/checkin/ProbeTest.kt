package com.heybox.checkin

import com.heybox.checkin.core.recipe.Probe
import com.heybox.checkin.core.recipe.ProbeException
import com.heybox.checkin.core.recipe.ProbeHttp
import com.heybox.checkin.core.recipe.ProbeHttpResponse
import com.heybox.checkin.core.recipe.ProbeRequest
import com.heybox.checkin.core.recipe.ProbeResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException

class ProbeTest {

    private class FakeHttp(
        private val handler: (String, String, Map<String, String>, String?) -> ProbeHttpResponse,
    ) : ProbeHttp {
        data class Call(val method: String, val url: String, val headers: Map<String, String>, val body: String?)

        val calls = mutableListOf<Call>()

        override fun send(
            method: String,
            url: String,
            headers: Map<String, String>,
            body: String?,
            connectTimeoutMs: Int,
            readTimeoutMs: Int,
        ): ProbeHttpResponse {
            calls += Call(method, url, headers, body)
            return handler(method, url, headers, body)
        }
    }

    private val public = InetAddress.getByName("93.184.216.34")

    private fun probe(
        http: ProbeHttp,
        allowHttp: Set<String> = emptySet(),
        resolver: (String) -> List<InetAddress> = { listOf(public) },
    ): Probe = Probe(allowHttpDomains = allowHttp, http = http, resolve = resolver)

    private fun ok(body: String = "{}") = ProbeHttpResponse(
        status = 200,
        headers = mapOf("Content-Type" to listOf("application/json")),
        body = body,
        truncated = false,
    )

    private fun codeOf(block: () -> Unit): String {
        try {
            block()
        } catch (e: ProbeException) {
            return e.code
        }
        throw AssertionError("应该抛 ProbeException")
    }

    @Test
    fun `基本 GET 请求与响应头处理`() {
        val http = FakeHttp { _, _, _, _ ->
            ProbeHttpResponse(
                status = 200,
                headers = mapOf(
                    "Content-Type" to listOf("application/json"),
                    "Set-Cookie" to listOf("session=secret; Path=/"),
                    "X-Multi" to listOf("a", "b"),
                ),
                body = "{\"ok\":true}",
                truncated = false,
            )
        }
        val result: ProbeResult = probe(http).execute(ProbeRequest("GET", "https://example.com/api"))
        assertEquals(200, result.status)
        assertEquals("https://example.com/api", result.url)
        assertEquals("application/json", result.headers["content-type"])
        assertEquals("a, b", result.headers["x-multi"])
        assertFalse(result.headers.containsKey("set-cookie"))
        assertEquals("{\"ok\":true}", result.body)
        assertEquals("GET", http.calls.single().method)
    }

    @Test
    fun `私网与非 https 被拦截且不发请求`() {
        val http = FakeHttp { _, _, _, _ -> ok() }
        val privateProbe = probe(http, resolver = { listOf(InetAddress.getByName("10.0.0.8")) })
        assertEquals("NETWORK_BLOCKED", codeOf { privateProbe.execute(ProbeRequest("GET", "https://example.com/")) })
        assertTrue(http.calls.isEmpty())

        assertEquals("NETWORK_BLOCKED", codeOf { probe(http).execute(ProbeRequest("GET", "http://example.com/")) })
        assertTrue(http.calls.isEmpty())

        val allowed = probe(http, allowHttp = setOf("example.com"))
        assertEquals(200, allowed.execute(ProbeRequest("GET", "http://example.com/")).status)
    }

    @Test
    fun `禁用请求头与非法参数`() {
        val http = FakeHttp { _, _, _, _ -> ok() }
        val p = probe(http)
        listOf("Cookie", "Host", "Content-Length", "cookie").forEach { name ->
            assertEquals(
                "BAD_REQUEST",
                codeOf { p.execute(ProbeRequest("GET", "https://example.com/", headers = mapOf(name to "x"))) },
            )
        }
        assertEquals("BAD_REQUEST", codeOf { p.execute(ProbeRequest("PUT", "https://example.com/")) })
        assertEquals("BAD_REQUEST", codeOf { p.execute(ProbeRequest("GET", "https://example.com/", body = "x")) })
        assertEquals(
            "BAD_REQUEST",
            codeOf { p.execute(ProbeRequest("POST", "https://example.com/", body = "x".repeat(70_000))) },
        )
        assertEquals(
            "BAD_REQUEST",
            codeOf { p.execute(ProbeRequest("GET", "https://example.com/", headers = mapOf("X-A" to "a\r\nb"))) },
        )
        assertTrue(http.calls.isEmpty())
    }

    @Test
    fun `重定向最多两次且逐跳校验`() {
        val http = FakeHttp { _, url, _, _ ->
            when (url) {
                "https://example.com/a" -> ProbeHttpResponse(302, mapOf("Location" to listOf("/b")), "", false)
                "https://example.com/b" -> ProbeHttpResponse(301, mapOf("Location" to listOf("https://example.com/c")), "", false)
                else -> ok("done")
            }
        }
        val result = probe(http).execute(ProbeRequest("POST", "https://example.com/a", body = "x"))
        assertEquals("https://example.com/c", result.url)
        assertEquals(3, http.calls.size)
        assertEquals("POST", http.calls[0].method)
        assertEquals("GET", http.calls[1].method)
        assertEquals(null, http.calls[1].body)
    }

    @Test
    fun `307 保持方法与请求体`() {
        val http = FakeHttp { _, url, _, _ ->
            if (url == "https://example.com/a") {
                ProbeHttpResponse(307, mapOf("Location" to listOf("/b")), "", false)
            } else {
                ok()
            }
        }
        probe(http).execute(ProbeRequest("POST", "https://example.com/a", body = "body"))
        assertEquals("POST", http.calls[1].method)
        assertEquals("body", http.calls[1].body)
    }

    @Test
    fun `超过两次重定向报错`() {
        val http = FakeHttp { _, url, _, _ ->
            val n = url.substringAfterLast('/').toIntOrNull() ?: 0
            ProbeHttpResponse(302, mapOf("Location" to listOf("/${n + 1}")), "", false)
        }
        assertEquals("NETWORK_BLOCKED", codeOf {
            probe(http).execute(ProbeRequest("GET", "https://example.com/0"))
        })
        assertEquals(3, http.calls.size)
    }

    @Test
    fun `重定向到私网地址被拦截`() {
        val http = FakeHttp { _, _, _, _ ->
            ProbeHttpResponse(302, mapOf("Location" to listOf("https://internal.local/secret")), "", false)
        }
        val p = probe(http, resolver = { host ->
            if (host == "internal.local") listOf(InetAddress.getByName("192.168.1.1")) else listOf(public)
        })
        assertEquals("NETWORK_BLOCKED", codeOf { p.execute(ProbeRequest("GET", "https://example.com/")) })
        assertEquals(1, http.calls.size)
    }

    @Test
    fun `域名预算二十个`() {
        val http = FakeHttp { _, _, _, _ -> ok() }
        val p = probe(http)
        val domains = mutableSetOf<String>()
        repeat(20) { index ->
            p.execute(ProbeRequest("GET", "https://h$index.example.com/"), domains)
        }
        assertEquals(20, domains.size)
        // 同一域名不增加计数
        p.execute(ProbeRequest("GET", "https://h0.example.com/other"), domains)
        assertEquals(20, domains.size)
        assertEquals("QUOTA_EXCEEDED", codeOf {
            p.execute(ProbeRequest("GET", "https://h20.example.com/"), domains)
        })
    }

    @Test
    fun `响应体截断到 64KB`() {
        val http = FakeHttp { _, _, _, _ ->
            ProbeHttpResponse(200, emptyMap(), "x".repeat(70_000), truncated = false)
        }
        val result = probe(http).execute(ProbeRequest("GET", "https://example.com/"))
        assertTrue(result.truncated)
        assertTrue(result.body.toByteArray(Charsets.UTF_8).size <= 64 * 1024)
        assertEquals(64 * 1024, result.body.toByteArray(Charsets.UTF_8).size)
    }

    @Test
    fun `超时与网络异常`() {
        val timeout = FakeHttp { _, _, _, _ -> throw SocketTimeoutException("slow") }
        assertEquals("TIMEOUT", codeOf { probe(timeout).execute(ProbeRequest("GET", "https://example.com/")) })

        val broken = FakeHttp { _, _, _, _ -> throw IOException("reset") }
        assertEquals("NETWORK_ERROR", codeOf { probe(broken).execute(ProbeRequest("GET", "https://example.com/")) })
    }
}
