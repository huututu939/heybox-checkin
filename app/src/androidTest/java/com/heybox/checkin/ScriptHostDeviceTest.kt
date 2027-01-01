package com.heybox.checkin

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.script.ScriptKv
import com.heybox.checkin.core.script.ScriptRunner
import com.heybox.checkin.core.script.ScriptYaml
import com.heybox.checkin.data.FailureKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 脚本异步宿主桥：HTTP Promise、域名白名单、重定向逐跳校验、KV/crypto/log/sleep、超时取消。 */
@RunWith(AndroidJUnit4::class)
class ScriptHostDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolve: (String) -> List<InetAddress> = { listOf(InetAddress.getByName("93.184.216.34")) }

    private class FakeTransport(
        private val respond: (PreparedRequest) -> TransportResponse,
    ) : Transport {
        val requests = mutableListOf<PreparedRequest>()

        override fun execute(request: PreparedRequest): String = executeWithHeaders(request).body

        override fun executeWithHeaders(request: PreparedRequest): TransportResponse {
            synchronized(requests) { requests += request }
            return respond(request)
        }
    }

    private fun yaml(id: String, body: String, timeoutMs: Int = 5000): String {
        val indented = body.trimIndent().lineSequence().joinToString("\n") { "  $it" }
        return "schema: heybox-script/1\n" +
            "id: $id\n" +
            "name: 宿主测试\n" +
            "domains: [api.example.com]\n" +
            "credential:\n" +
            "  cookies: [session]\n" +
            "timeout_ms: $timeoutMs\n" +
            "script: |\n" +
            indented
    }

    private fun run(
        id: String,
        body: String,
        transport: Transport,
        timeoutMs: Int = 5000,
        onStage: (String) -> Unit = {},
        resolve: (String) -> List<InetAddress> = this.resolve,
    ) = runBlocking {
        ScriptRunner.runDaily(
            context = context,
            script = ScriptYaml.parse(yaml(id, body, timeoutMs)),
            credentials = mapOf("session" to "sid-123"),
            transport = transport,
            onStage = onStage,
            resolve = resolve,
        )
    }

    @Test
    fun 异步HTTP请求复用Transport并返回状态头体() {
        val fake = FakeTransport { request ->
            assertEquals("POST", request.method)
            assertEquals("https://api.example.com/mcs-mimp/sign", request.url)
            assertEquals("sid=sid-123", request.headers["Cookie"])
            assertEquals("""{"channelFrom":"SFAPP"}""", request.body)
            assertEquals(2 * 1024 * 1024, request.maxResponseBytes)
            TransportResponse(
                body = """{"ok":true}""",
                headers = mapOf(
                    "X-Test" to listOf("yes"),
                    "Set-Cookie" to listOf("a=1", "b=2"),
                ),
                status = 200,
            )
        }
        val result = run(
            "host-http-ok",
            """
            const r = await host.http({
              method: 'POST',
              url: 'https://api.example.com/mcs-mimp/sign',
              headers: { 'Content-Type': 'application/json', 'Cookie': 'sid=' + host.credentials.session },
              body: JSON.stringify({ channelFrom: 'SFAPP' })
            });
            const data = JSON.parse(r.body);
            return {
              summary: 'HTTP ' + r.status + ' ' + data.ok + ' ' + r.headers['x-test'] + ' ' + host.crypto.sha256('abc').slice(0, 8),
              tasks: { checkin: 'finish' }
            };
            """,
            fake,
        )
        assertTrue(result.summary, result.success)
        assertEquals("HTTP 200 true yes ba7816bf", result.summary)
        assertEquals("finish", result.tasks["checkin"])
        assertEquals(1, fake.requests.size)
    }

    @Test
    fun 白名单外域名被拒绝且不发出请求() {
        val fake = FakeTransport { error("不应该发出请求") }
        val result = run(
            "host-http-blocked",
            """
            try {
              await host.http({ url: 'https://evil.example.com/x' });
              return { summary: 'unexpected' };
            } catch (e) {
              return { summary: 'rejected:' + e.message };
            }
            """,
            fake,
        )
        assertTrue(result.success)
        assertTrue(result.summary, result.summary.contains("域名不在脚本白名单"))
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun 禁止伪造Host等请求头() {
        val fake = FakeTransport { error("不应该发出请求") }
        val result = run(
            "host-header-banned",
            """
            try {
              await host.http({ url: 'https://api.example.com/x', headers: { Host: 'evil.example.com' } });
              return { summary: 'unexpected' };
            } catch (e) {
              return { summary: 'rejected:' + e.message };
            }
            """,
            fake,
        )
        assertTrue(result.success)
        assertTrue(result.summary, result.summary.contains("不允许设置请求头"))
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun 非2xx响应交给脚本而不是抛异常() {
        val fake = FakeTransport {
            throw HeyboxHttpException(
                status = 401,
                body = "unauthorized",
                responseHeaders = mapOf("x-err" to listOf("bad")),
            )
        }
        val result = run(
            "host-http-401",
            """
            const r = await host.http({ url: 'https://api.example.com/protected' });
            return { summary: r.status + ':' + r.body + ':' + r.headers['x-err'] };
            """,
            fake,
        )
        assertTrue(result.success)
        assertEquals("401:unauthorized:bad", result.summary)
    }

    @Test
    fun 非2xx长响应体完整交给脚本() {
        val longBody = """{"code":"RISK","message":"${"x".repeat(300)}","tail":"END"}"""
        val fake = FakeTransport {
            throw HeyboxHttpException(
                status = 429,
                body = longBody.take(200),
                responseHeaders = mapOf("x-err" to listOf("rate")),
                rawBody = longBody,
            )
        }
        val result = run(
            "host-http-429-long",
            """
            const r = await host.http({ url: 'https://api.example.com/limited' });
            return { summary: r.status + ':' + r.body.length + ':' + r.body.slice(-8) };
            """,
            fake,
        )
        assertTrue(result.summary, result.success)
        assertEquals("429:${longBody.length}:${longBody.takeLast(8)}", result.summary)
    }

    @Test
    fun 白名单内重定向逐跳跟随() {
        val fake = FakeTransport { request ->
            when (request.url) {
                "https://api.example.com/start" -> throw HeyboxHttpException(
                    status = 302,
                    body = "",
                    responseHeaders = mapOf("location" to listOf("/next")),
                )
                "https://api.example.com/next" -> TransportResponse(body = "done", status = 200)
                else -> error("意外地址 ${request.url}")
            }
        }
        val result = run(
            "host-redirect-ok",
            """
            const r = await host.http({ url: 'https://api.example.com/start' });
            return { summary: r.body };
            """,
            fake,
        )
        assertTrue(result.summary, result.success)
        assertEquals("done", result.summary)
        assertEquals(listOf("https://api.example.com/start", "https://api.example.com/next"), fake.requests.map { it.url })
    }

    @Test
    fun 重定向到白名单外域名会被拦截() {
        val fake = FakeTransport {
            throw HeyboxHttpException(
                status = 302,
                body = "",
                responseHeaders = mapOf("location" to listOf("https://evil.example.com/x")),
            )
        }
        val result = run(
            "host-redirect-evil",
            """
            try {
              await host.http({ url: 'https://api.example.com/start' });
              return { summary: 'unexpected' };
            } catch (e) {
              return { summary: 'rejected:' + e.message };
            }
            """,
            fake,
        )
        assertTrue(result.success)
        assertTrue(result.summary, result.summary.contains("域名不在脚本白名单"))
        assertEquals(1, fake.requests.size)
    }

    @Test
    fun KV与sleep与日志宿主能力() {
        val id = "host-kv-${System.currentTimeMillis()}"
        val kv = ScriptKv(context, id)
        try {
            val result = run(
                id,
                """
                host.kv.set('counter', '1');
                const v = host.kv.get('counter');
                host.kv.remove('counter');
                host.log('测试日志', { a: 1 });
                await host.sleep(30);
                return { summary: 'kv=' + v };
                """,
                FakeTransport { error("不应该发出请求") },
            )
            assertTrue(result.summary, result.success)
            assertEquals("kv=1", result.summary)
            assertNull(kv.get("counter"))
        } finally {
            kv.clear()
        }
    }

    @Test
    fun 等待宿主HTTP时按墙钟超时并取消() {
        val started = CountDownLatch(1)
        val fake = FakeTransport {
            started.countDown()
            try {
                Thread.sleep(3_000)
            } catch (e: InterruptedException) {
                throw RuntimeException("interrupted")
            }
            TransportResponse(body = "late", status = 200)
        }
        val begin = System.nanoTime()
        val result = run(
            "host-timeout",
            """
            const r = await host.http({ url: 'https://api.example.com/slow' });
            return { summary: r.body };
            """,
            fake,
            timeoutMs = 1000,
        )
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin)
        assertTrue(started.await(500, TimeUnit.MILLISECONDS))
        assertFalse(result.success)
        assertEquals("脚本执行超时", result.summary)
        assertEquals(FailureKind.STALLED, result.errorKind)
        assertTrue("超时打断太慢：${elapsedMs}ms", elapsedMs < 3_000)
    }

    @Test
    fun 脚本返回success_false记为失败() {
        val result = run(
            "host-explicit-failure",
            """
            return { success: false, summary: '业务失败：签名不对' };
            """,
            FakeTransport { error("不应该发出请求") },
        )
        assertFalse(result.success)
        assertEquals("业务失败：签名不对", result.summary)
        assertEquals(FailureKind.OTHER, result.errorKind)
        assertFalse(result.sessionExpired)
    }

    @Test
    fun 失败分类接通登录限流与网络() {
        val unauthorized = run(
            "host-401",
            """
            const r = await host.http({ url: 'https://api.example.com/protected' });
            return { success: false, summary: 'HTTP ' + r.status };
            """,
            FakeTransport { throw HeyboxHttpException(401, "expired") },
        )
        assertFalse(unauthorized.success)
        assertEquals(FailureKind.SESSION, unauthorized.errorKind)
        assertTrue(unauthorized.sessionExpired)

        val forbidden = run(
            "host-403",
            """
            const r = await host.http({ url: 'https://api.example.com/protected' });
            return { success: false, summary: 'HTTP ' + r.status };
            """,
            FakeTransport { throw HeyboxHttpException(403, "forbidden") },
        )
        assertFalse(forbidden.success)
        assertEquals(FailureKind.SESSION, forbidden.errorKind)
        assertTrue(forbidden.sessionExpired)

        val limited = run(
            "host-429",
            """
            const r = await host.http({ url: 'https://api.example.com/limited' });
            return { success: false, summary: '太频繁 ' + r.status };
            """,
            FakeTransport { throw HeyboxHttpException(429, "rate") },
        )
        assertFalse(limited.success)
        assertEquals(FailureKind.RATE_LIMIT, limited.errorKind)

        val network = run(
            "host-network",
            """
            try {
              await host.http({ url: 'https://api.example.com/x' });
              return { summary: 'unexpected' };
            } catch (e) {
              return { success: false, summary: '网络失败' };
            }
            """,
            FakeTransport { throw IOException("offline") },
        )
        assertFalse(network.success)
        assertEquals(FailureKind.NETWORK, network.errorKind)
    }

    @Test
    fun 摘要与错误信息按凭据值脱敏() {
        val ok = run(
            "host-redact-summary",
            """
            return { summary: 'token=' + host.credentials.session };
            """,
            FakeTransport { error("不应该发出请求") },
        )
        assertTrue(ok.success)
        assertFalse(ok.summary, ok.summary.contains("sid-123"))
        assertTrue(ok.summary, ok.summary.contains("<脱敏>"))

        val failed = run(
            "host-redact-error",
            """
            throw new Error('boom ' + host.credentials.session);
            """,
            FakeTransport { error("不应该发出请求") },
        )
        assertFalse(failed.success)
        assertTrue(failed.summary, failed.summary.startsWith("脚本错误："))
        assertFalse(failed.summary, failed.summary.contains("sid-123"))
        assertTrue(failed.summary, failed.summary.contains("<脱敏>"))
    }

    @Test
    fun 协程取消会打断脚本() = runBlocking {
        val started = CountDownLatch(1)
        val script = ScriptYaml.parse(
            yaml(
                "host-cancel-coroutine",
                """
                const r = await host.http({ url: 'https://api.example.com/slow' });
                return { summary: r.body };
                """,
                60_000,
            ),
        )
        val job = launch(Dispatchers.Default) {
            ScriptRunner.runDaily(
                context = context,
                script = script,
                credentials = mapOf("session" to "sid-123"),
                transport = FakeTransport {
                    started.countDown()
                    try {
                        Thread.sleep(3_000)
                    } catch (e: InterruptedException) {
                        throw RuntimeException("interrupted")
                    }
                    TransportResponse(body = "late", status = 200)
                },
                resolve = resolve,
            )
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        val cancelledAt = System.nanoTime()
        job.cancel()
        withTimeout(5_000) { job.join() }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelledAt)
        assertTrue(job.isCancelled)
        assertTrue("取消打断太慢：${elapsedMs}ms", elapsedMs < 3_000)
    }

    @Test
    fun 超时后在途请求不再回调阶段() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stages = java.util.Collections.synchronizedList(mutableListOf<String>())
        val slowResolve: (String) -> List<InetAddress> = {
            entered.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (System.nanoTime() < deadline) {
                try {
                    if (release.await(50, TimeUnit.MILLISECONDS)) break
                } catch (_: InterruptedException) {
                }
            }
            listOf(InetAddress.getByName("93.184.216.34"))
        }
        val result = run(
            "host-stage-after-timeout",
            """
            const r = await host.http({ url: 'https://api.example.com/slow' });
            return { summary: r.body };
            """,
            FakeTransport { TransportResponse(body = "late", status = 200) },
            timeoutMs = 1000,
            onStage = { stages += it },
            resolve = slowResolve,
        )
        assertFalse(result.success)
        assertEquals("脚本执行超时", result.summary)
        assertTrue(entered.await(500, TimeUnit.MILLISECONDS))
        release.countDown()
        Thread.sleep(300)
        assertTrue("超时后不应该再回调阶段：$stages", stages.isEmpty())
    }

    @Test
    fun 内置脚本可在白名单内写回凭据而用户脚本不能() {
        val builtinYaml = "schema: heybox-script/1\n" +
            "id: builtin-host-writeback\n" +
            "name: 写回测试\n" +
            "domains: [api.example.com]\n" +
            "credential:\n" +
            "  cookies: [session]\n" +
            "  secrets: [token]\n" +
            "writable_credentials: true\n" +
            "script: |\n" +
            "  host.updateCredential('session', 'new-session');\n" +
            "  host.updateCredential('token', 'new-token');\n" +
            "  return { summary: 'updated' };\n"
        val builtin = ScriptYaml.parse(builtinYaml, builtIn = true)
        val builtinResult = runBlocking {
            ScriptRunner.runDaily(
                context = context,
                script = builtin,
                credentials = mapOf("session" to "old-session", "token" to "old-token"),
                transport = FakeTransport { error("不应该发出请求") },
                resolve = resolve,
            )
        }
        assertTrue(builtinResult.summary, builtinResult.success)
        assertEquals(mapOf("session" to "new-session"), builtinResult.refreshedCookies)
        assertEquals(mapOf("token" to "new-token"), builtinResult.refreshedSecrets)

        // 内置脚本没声明 writable_credentials 时拒绝
        val readOnlyBuiltin = ScriptYaml.parse(
            yaml(
                "builtin-host-readonly",
                """
                try {
                  host.updateCredential('session', 'x');
                  return { summary: 'unexpected' };
                } catch (e) {
                  return { summary: 'rejected:' + e.message };
                }
                """,
            ),
            builtIn = true,
        )
        val readOnlyResult = runBlocking {
            ScriptRunner.runDaily(
                context = context,
                script = readOnlyBuiltin,
                credentials = mapOf("session" to "old"),
                transport = FakeTransport { error("不应该发出请求") },
                resolve = resolve,
            )
        }
        assertTrue(readOnlyResult.success)
        assertTrue(readOnlyResult.summary, readOnlyResult.summary.contains("不能写回"))
        assertNull(readOnlyResult.refreshedCookies)

        // 用户脚本没有写回权限（解析器也不允许 writable_credentials=true）
        val userScript = ScriptYaml.parse(
            yaml(
                "host-user-writeback",
                """
                try {
                  host.updateCredential('session', 'x');
                  return { summary: 'unexpected' };
                } catch (e) {
                  return { summary: 'rejected:' + e.message };
                }
                """,
            ),
        )
        val userResult = runBlocking {
            ScriptRunner.runDaily(
                context = context,
                script = userScript,
                credentials = mapOf("session" to "old"),
                transport = FakeTransport { error("不应该发出请求") },
                resolve = resolve,
            )
        }
        assertTrue(userResult.success)
        assertTrue(userResult.summary, userResult.summary.contains("不能写回"))
    }

}
