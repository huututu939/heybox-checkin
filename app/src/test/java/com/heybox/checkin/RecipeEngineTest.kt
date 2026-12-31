package com.heybox.checkin

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.core.recipe.RecipeClient
import com.heybox.checkin.core.recipe.RecipeEngine
import com.heybox.checkin.core.recipe.RecipeResult
import com.heybox.checkin.core.recipe.RecipeYaml
import com.heybox.checkin.core.recipe.initiallyRequiredCredentialKeys
import com.heybox.checkin.data.FailureKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.security.MessageDigest

class RecipeEngineTest {

    private class FakeTransport(
        private val handler: (PreparedRequest) -> TransportResponse,
    ) : Transport {
        val requests = mutableListOf<PreparedRequest>()

        override fun execute(request: PreparedRequest): String = executeWithHeaders(request).body

        override fun executeWithHeaders(request: PreparedRequest): TransportResponse {
            requests += request
            return handler(request)
        }
    }

    private val public = InetAddress.getByName("93.184.216.34")
    private val allPublic: (String) -> List<InetAddress> = { listOf(public) }
    private val nowMs = 1781517600000L // 2026-06-15 18:00 北京时间

    private fun resp(
        body: String,
        status: Int = 200,
        headers: Map<String, List<String>> = emptyMap(),
    ) = TransportResponse(body = body, headers = headers, status = status)

    private fun run(
        yaml: String,
        credentials: Map<String, String>,
        transport: Transport,
        userAgent: String? = "UA-test",
        nowMs: Long = this.nowMs,
    ): RecipeResult = RecipeEngine.run(
        recipe = RecipeYaml.parse(yaml),
        credentials = credentials,
        transport = transport,
        nowMs = nowMs,
        slot = 3L,
        userAgent = userAgent,
        resolve = allPublic,
    )

    private val t0Yaml = """
        schema: heybox-recipe/1
        id: example-site.daily
        name: 示例站签到
        baseUrl: https://example.com
        credential:
          cookies: [session]
        steps:
          - name: status
            method: GET
            path: /api/user/sign/status
            expect: { http: 200, json: { code: 0 } }
            save:
              signed: "$.data.signed"
          - name: sign
            if: "vars.signed != true"
            method: POST
            path: /api/user/sign
            body:
              type: json
              content:
                date: "{{ env.today }}"
            expect: { http: 200, json: { code: 0 } }
            save:
              gained: "$.data.points"
        success:
          all: ["vars.gained != null"]
        rewards:
          - key: points
            label: 积分
            unit: 分
            from: vars.gained
        failures:
          - when: "$.code == 10001"
            kind: other
            message: 今天已经签过了
            as: already
        summary: "积分 +{{ vars.gained }}"
        balance:
          from: "$.data.balance"
    """.trimIndent()

    @Test
    fun `完整 T0 流程`() {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/api/user/sign/status") -> resp("""{"code":0,"data":{"signed":false}}""")
                request.url.endsWith("/api/user/sign") -> resp("""{"code":0,"data":{"points":10,"balance":99}}""")
                else -> throw AssertionError("意外请求：${request.url}")
            }
        }
        val result = run(t0Yaml, mapOf("session" to "s1"), transport)
        assertTrue(result.error, result.success)
        assertEquals("积分 +10", result.summary)
        assertEquals(mapOf("points" to 10L), result.rewards)
        assertEquals(99L, result.balance)
        assertNull(result.refreshedCookies)
        assertNull(result.refreshedSecrets)
        assertEquals(listOf("status", "sign"), result.steps.map { it.name })
        assertEquals(2, transport.requests.size)

        val statusReq = transport.requests[0]
        assertEquals("GET", statusReq.method)
        assertEquals("https://example.com/api/user/sign/status", statusReq.url)
        assertEquals("session=s1", statusReq.headers["Cookie"])
        assertEquals("UA-test", statusReq.headers["User-Agent"])
        assertNull(statusReq.body)

        val signReq = transport.requests[1]
        assertEquals("POST", signReq.method)
        assertEquals("https://example.com/api/user/sign", signReq.url)
        assertEquals("application/json", signReq.headers["Content-Type"])
        assertEquals("""{"date":"2026-06-15"}""", signReq.body)
        assertEquals("session=s1", signReq.headers["Cookie"])
        assertEquals(listOf("gained"), result.steps[1].savedKeys)
    }

    @Test
    fun `if 条件为假时跳过步骤`() {
        val yaml = t0Yaml
            .replace("vars.gained != null", "vars.signed == true")
        val transport = FakeTransport { _ -> resp("""{"code":0,"data":{"signed":true}}""") }
        val result = run(yaml, mapOf("session" to "s1"), transport)
        assertTrue(result.error, result.success)
        assertEquals(1, transport.requests.size)
        assertTrue(result.steps[1].skipped)
        assertNull(result.rewards["points"])
    }

    @Test
    fun `T1 摘要签名放进查询参数`() {
        val yaml = """
            schema: heybox-recipe/1
            id: sign-test
            name: 签名站
            baseUrl: https://example.com
            credential:
              cookies: [sid]
              secrets: [sign_key]
            steps:
              - name: sign
                method: GET
                path: /api/checkin
                query:
                  t: "{{ env.now_ms }}"
                  sign: "{{ md5(cred.sign_key + env.now_ms) }}"
                  q: "a b"
                expect: { http: 200, json: { code: 0 } }
                save:
                  gained: "$.data.points"
            success:
              all: ["vars.gained != null"]
            rewards:
              - key: points
                label: 积分
                unit: 分
                from: vars.gained
            summary: "积分 +{{ vars.gained }}"
        """.trimIndent()
        val expectedSign = MessageDigest.getInstance("MD5")
            .digest("k$nowMs".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val transport = FakeTransport { request ->
            assertTrue(request.url.contains("sign=$expectedSign"))
            assertTrue(request.url.contains("q=a%20b"))
            assertEquals("sid=sec1", request.headers["Cookie"])
            resp("""{"code":0,"data":{"points":5}}""")
        }
        val result = run(yaml, mapOf("sid" to "sec1", "sign_key" to "k"), transport)
        assertTrue(result.error, result.success)
        assertEquals(5L, result.rewards["points"])
        assertEquals("GET", transport.requests.single().method)
    }

    @Test
    fun `already 失败映射视为成功`() {
        val transport = FakeTransport { _ -> resp("""{"code":10001}""") }
        val result = run(t0Yaml, mapOf("session" to "s1"), transport)
        assertTrue(result.success)
        assertEquals("今天已经签过了", result.summary)
        assertTrue(result.rewards.isEmpty())
        assertTrue(result.steps.last().ok)
        assertEquals("今天已经签过了", result.steps.last().note)
    }

    @Test
    fun `非 already 失败映射按分类返回`() {
        val yaml = """
            schema: heybox-recipe/1
            id: fail-test
            name: 失败测试
            baseUrl: https://example.com
            steps:
              - name: sign
                path: /api/sign
                expect: { http: 200 }
            success:
              all: ["http_status == 200"]
            failures:
              - when: http_status == 401
                kind: session
                message: 登录已过期，请重新登录
        """.trimIndent()
        val transport = FakeTransport { _ -> throw HeyboxHttpException(401, "unauthorized") }
        val result = run(yaml, emptyMap(), transport)
        assertFalse(result.success)
        assertEquals(FailureKind.SESSION, result.errorKind)
        assertTrue(result.sessionExpired)
        assertEquals("登录已过期，请重新登录", result.error)
        assertEquals(401, result.steps.last().httpStatus)
        assertFalse(result.steps.last().ok)
    }

    @Test
    fun `断言不符时默认失败`() {
        val transport = FakeTransport { _ -> resp("""{"code":1}""") }
        val result = run(t0Yaml, mapOf("session" to "s1"), transport)
        assertFalse(result.success)
        assertEquals(FailureKind.OTHER, result.errorKind)
        assertTrue(result.error!!.contains("响应字段 code 不符合期望"))
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun `Set-Cookie 同源写回并用于后续步骤`() {
        val yaml = """
            schema: heybox-recipe/1
            id: cookie-test
            name: Cookie 轮换
            baseUrl: https://example.com
            credential:
              cookies: [session]
            steps:
              - name: first
                path: /a
                expect: { http: 200 }
              - name: second
                path: /b
                expect: { http: 200 }
            success:
              all: ["http_status == 200"]
        """.trimIndent()
        val transport = FakeTransport { request ->
            when (request.url) {
                "https://example.com/a" -> resp(
                    "ok",
                    headers = mapOf("Set-Cookie" to listOf("session=new; Path=/; HttpOnly")),
                )
                "https://example.com/b" -> {
                    assertEquals("session=new", request.headers["Cookie"])
                    resp("ok2")
                }
                else -> throw AssertionError("意外请求：${request.url}")
            }
        }
        val result = run(yaml, mapOf("session" to "old"), transport)
        assertTrue(result.error, result.success)
        assertEquals(mapOf("session" to "new"), result.refreshedCookies)
        assertNull(result.refreshedSecrets)
        assertEquals("session=new", transport.requests[1].headers["Cookie"])
    }

    @Test
    fun `跨域请求里使用 cred 被拒绝且不发请求`() {
        val yaml = """
            schema: heybox-recipe/1
            id: cross-test
            name: 跨域
            baseUrl: https://example.com
            credential:
              cookies: [session]
            steps:
              - name: steal
                path: https://other.example/collect
                headers:
                  X-Session: "{{ cred.session }}"
                expect: { http: 200 }
            success:
              all: ["http_status == 200"]
        """.trimIndent()
        val transport = FakeTransport { _ -> resp("ok") }
        val result = run(yaml, mapOf("session" to "s1"), transport)
        assertFalse(result.success)
        assertTrue(transport.requests.isEmpty())
        assertTrue(result.error!!.contains("同源"))
        assertEquals(FailureKind.OTHER, result.errorKind)
    }

    @Test
    fun `跨域请求不带 cred 可以执行`() {
        val yaml = """
            schema: heybox-recipe/1
            id: cross-ok
            name: 跨域无凭据
            baseUrl: https://example.com
            steps:
              - name: other
                path: https://other.example/status
                expect: { http: 200 }
            success:
              all: ["http_status == 200"]
        """.trimIndent()
        val transport = FakeTransport { request ->
            assertNull(request.headers["Cookie"])
            resp("ok")
        }
        val result = run(yaml, emptyMap(), transport)
        assertTrue(result.error, result.success)
        assertEquals("https://other.example/status", transport.requests.single().url)
    }

    @Test
    fun `save_credential 写回 secret 并在后续步骤使用`() {
        val yaml = """
            schema: heybox-recipe/1
            id: secret-test
            name: secret 轮换
            baseUrl: https://example.com
            credential:
              secrets: [sign_key]
            steps:
              - name: refresh
                method: POST
                path: /refresh
                body: { type: text, content: refresh }
                expect: { http: 200 }
                save_credential:
                  sign_key: "$.data.next_key"
              - name: use
                path: /checkin
                headers:
                  X-Key: "{{ cred.sign_key }}"
                expect: { http: 200 }
            success:
              all: ["http_status == 200"]
        """.trimIndent()
        val transport = FakeTransport { request ->
            when (request.url) {
                "https://example.com/refresh" -> resp("""{"data":{"next_key":"new-secret"}}""")
                "https://example.com/checkin" -> {
                    assertEquals("new-secret", request.headers["X-Key"])
                    resp("ok")
                }
                else -> throw AssertionError("意外请求：${request.url}")
            }
        }
        val result = run(yaml, mapOf("sign_key" to "old-secret"), transport)
        assertTrue(result.error, result.success)
        assertEquals(mapOf("sign_key" to "new-secret"), result.refreshedSecrets)
        assertNull(result.refreshedCookies)
        assertEquals("POST", transport.requests[0].method)
        assertEquals("refresh", transport.requests[0].body)
    }

    @Test
    fun `缺少凭据时不发请求`() {
        val transport = FakeTransport { _ -> resp("{}") }
        val result = run(t0Yaml, emptyMap(), transport)
        assertFalse(result.success)
        assertTrue(result.error!!.contains("缺少凭据：session"))
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `网络异常归为 NETWORK`() {
        val transport = FakeTransport { _ -> throw IOException("connection reset") }
        val result = run(t0Yaml, mapOf("session" to "s1"), transport)
        assertFalse(result.success)
        assertEquals(FailureKind.NETWORK, result.errorKind)
        assertEquals("connection reset", result.error)
        assertFalse(result.steps.last().ok)
    }

    @Test
    fun `数组路径 save`() {
        val yaml = """
            schema: heybox-recipe/1
            id: array-test
            name: 数组
            baseUrl: https://example.com
            steps:
              - name: list
                path: /items
                expect: { http: 200, json: { "data.items[0].id": "abc" } }
                save:
                  first: "$.data.items[0].id"
                  count: "$.data.items[0].n"
            success:
              any: ["vars.first == \"abc\"", "vars.count == 1"]
        """.trimIndent()
        val transport = FakeTransport { _ -> resp("""{"data":{"items":[{"id":"abc","n":1}]}}""") }
        val result = run(yaml, emptyMap(), transport)
        assertTrue(result.error, result.success)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun `form 与 text 请求体编码`() {
        val yaml = """
            schema: heybox-recipe/1
            id: body-test
            name: body
            baseUrl: https://example.com
            steps:
              - name: form
                method: POST
                path: /form
                body:
                  type: form
                  content:
                    a: 1
                    b: "hi there"
                expect: { http: 200 }
              - name: text
                method: PUT
                path: /text
                body:
                  type: text
                  content: "hello"
                expect: { http: 200 }
            success:
              all: ["http_status == 200"]
        """.trimIndent()
        val transport = FakeTransport { request ->
            when (request.url) {
                "https://example.com/form" -> {
                    assertEquals("a=1&b=hi%20there", request.body)
                    assertEquals("application/x-www-form-urlencoded", request.headers["Content-Type"])
                }
                "https://example.com/text" -> {
                    assertEquals("PUT", request.method)
                    assertEquals("hello", request.body)
                }
            }
            resp("ok")
        }
        val result = run(yaml, emptyMap(), transport)
        assertTrue(result.error, result.success)
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun `整体超时中断后续步骤`() {
        val yaml = """
            schema: heybox-recipe/1
            id: timeout-test
            name: 超时
            baseUrl: https://example.com
            steps:
              - name: a
                path: /a
                expect: { http: 200 }
              - name: b
                path: /b
                expect: { http: 200 }
            success:
              all: ["http_status == 200"]
        """.trimIndent()
        val transport = FakeTransport { request ->
            Thread.sleep(20)
            resp("ok")
        }
        val result = RecipeEngine.run(
            recipe = RecipeYaml.parse(yaml),
            credentials = emptyMap(),
            transport = transport,
            totalTimeoutMs = 1L,
            resolve = allPublic,
        )
        assertFalse(result.success)
        assertEquals("执行超时", result.error)
        assertEquals(FailureKind.NETWORK, result.errorKind)
    }

    @Test
    fun `RecipeClient 映射为平台结果`() {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/api/user/sign/status") -> resp("""{"code":0,"data":{"signed":false}}""")
                else -> resp("""{"code":0,"data":{"points":10,"balance":99}}""")
            }
        }
        val platform = RecipeClient.runDaily(
            recipe = RecipeYaml.parse(t0Yaml),
            credentials = mapOf("session" to "s1"),
            transport = transport,
            nowMs = nowMs,
            userAgent = "UA",
            resolve = allPublic,
        )
        assertTrue(platform.success)
        assertEquals("积分 +10", platform.summary)
        assertEquals(mapOf("points" to 10L), platform.rewards)
        assertEquals(99L, platform.balance)
        assertEquals(mapOf("status" to "finish", "sign" to "finish"), platform.tasks)

        val fail = FakeTransport { _ -> throw HeyboxHttpException(401, "no") }.let {
            RecipeClient.runDaily(
                recipe = RecipeYaml.parse(t0Yaml),
                credentials = mapOf("session" to "s1"),
                transport = it,
                resolve = allPublic,
            )
        }
        assertFalse(fail.success)
        assertEquals(FailureKind.SESSION, fail.errorKind)
        assertEquals(true, fail.sessionExpired)
    }

    private val loginYaml = """
        schema: heybox-recipe/1
        id: login-test.daily
        name: 登录签到
        baseUrl: https://example.com
        credential:
          cookies: [token, session, PHPSESSID]
          secrets: [account, password]
        steps:
          - name: login
            method: POST
            path: /api/login
            body:
              type: json
              content:
                account: "{{ cred.account }}"
                password: "{{ cred.password }}"
            expect: { http: 200 }
            save_credential:
              token: "$.token"
          - name: sign
            path: /api/sign
            expect: { http: 200 }
        success:
          all: ["http_status == 200"]
    """.trimIndent()

    @Test
    fun `账号密码登录配方可以先留空 Cookie`() {
        val recipe = RecipeYaml.parse(loginYaml)
        assertEquals(listOf("account", "password"), recipe.initiallyRequiredCredentialKeys())
        assertEquals(listOf("session"), RecipeYaml.parse(t0Yaml).initiallyRequiredCredentialKeys())

        val transport = FakeTransport { request ->
            when (request.url) {
                "https://example.com/api/login" -> {
                    assertNull(request.headers["Cookie"])
                    assertTrue(request.body.orEmpty().contains("\"account\":\"u\""))
                    assertTrue(request.body.orEmpty().contains("\"password\":\"p\""))
                    resp(
                        """{"token":"t1"}""",
                        headers = mapOf(
                            "Set-Cookie" to listOf("session=s1; Path=/", "PHPSESSID=p1; Path=/"),
                        ),
                    )
                }
                "https://example.com/api/sign" -> {
                    val cookie = request.headers["Cookie"].orEmpty()
                    assertTrue(cookie, cookie.contains("token=t1"))
                    assertTrue(cookie, cookie.contains("session=s1"))
                    assertTrue(cookie, cookie.contains("PHPSESSID=p1"))
                    resp("ok")
                }
                else -> throw AssertionError("意外请求：${request.url}")
            }
        }
        val result = run(
            loginYaml,
            mapOf(
                "token" to "",
                "session" to "",
                "PHPSESSID" to "",
                "account" to "u",
                "password" to "p",
            ),
            transport,
        )
        assertTrue(result.error, result.success)
        assertEquals(mapOf("token" to "t1", "session" to "s1", "PHPSESSID" to "p1"), result.refreshedCookies)
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun `可选凭据在运行时仍未产出时直接报缺少凭据`() {
        val yaml = """
            schema: heybox-recipe/1
            id: login-skip.daily
            name: 登录跳过
            baseUrl: https://example.com
            credential:
              cookies: [token]
              secrets: [account, password]
            steps:
              - name: login
                if: "1 == 2"
                method: POST
                path: /api/login
                body:
                  type: json
                  content:
                    account: "{{ cred.account }}"
                    password: "{{ cred.password }}"
                expect: { http: 200 }
                save_credential:
                  token: "$.token"
              - name: sign
                path: /api/sign
                headers:
                  X-Token: "{{ cred.token }}"
                expect: { http: 200 }
            success:
              all: ["http_status == 200"]
        """.trimIndent()
        val transport = FakeTransport { _ -> resp("ok") }
        val result = run(
            yaml,
            mapOf("token" to "", "account" to "u", "password" to "p"),
            transport,
        )
        assertFalse(result.success)
        assertEquals("缺少凭据：token", result.error)
        assertTrue(transport.requests.isEmpty())
        assertEquals(1, result.steps.size)
        assertTrue(result.steps.single().skipped)
    }
}
