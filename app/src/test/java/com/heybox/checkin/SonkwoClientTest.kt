package com.heybox.checkin

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.core.platform.sonkwo.SonkwoClient
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 杉果：Cookie 里的 Bearer、任务中心签到、过期换新。 */
class SonkwoClientTest {

    private class Fake(private val handler: (PreparedRequest) -> String) : Transport {
        val requests = mutableListOf<PreparedRequest>()

        override fun execute(request: PreparedRequest): String {
            requests += request
            return handler(request)
        }

        override fun executeWithHeaders(request: PreparedRequest): TransportResponse =
            TransportResponse(execute(request))
    }

    private fun client(fake: Transport) = SonkwoClient(PlatformHttp(fake))

    private fun bearer(request: PreparedRequest): String? =
        request.headers["Authorization"]?.removePrefix("Bearer ")

    @Test
    fun `未签到会提交并带回果豆`() {
        val fake = Fake { request ->
            when {
                request.url.contains("/activity/clockIn/clockInfo") ->
                    """{"success":true,"data":{"lastClockInAt":"2026-12-10 23:00:00"}}"""
                request.url.endsWith("/activity/clockIn/doClockIn") ->
                    """{"success":true,"data":{"score":10}}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf("access_token" to "tok", "id" to "42", "refresh_token" to "rt"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals("杉果 果豆 +10", result.summary)
        assertEquals("finish", result.tasks["clock_in"])
        assertEquals(10L, result.rewards["beans"])
        assertEquals(1L, result.rewards["signed"])
        assertNull(result.refreshedCookies)
        val sign = fake.requests.first { it.url.endsWith("/activity/clockIn/doClockIn") }
        assertEquals("tok", bearer(sign))
        assertEquals("sonkwo_version=1&sonkwo_client=web", sign.body)
    }

    @Test
    fun `今天已签过就不再提交`() {
        val today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString()
        val fake = Fake {
            """{"success":true,"data":{"lastClockInAt":"$today 09:00:00"}}"""
        }

        val result = client(fake).runDaily(
            mapOf("access_token" to "tok", "id" to "42"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals("杉果 今日已签到", result.summary)
        assertTrue(fake.requests.none { it.url.endsWith("/activity/clockIn/doClockIn") })
    }

    @Test
    fun `greater_than 表示今天已经签过`() {
        val fake = Fake { request ->
            when {
                request.url.contains("clockInfo") ->
                    """{"success":true,"data":{"lastClockInAt":"2026-12-10 23:00:00"}}"""
                request.url.endsWith("doClockIn") ->
                    throw HeyboxHttpException(
                        500,
                        """{"success":false,"data":null,"messages":{"operation":["greater_than"]}}""",
                    )
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf("access_token" to "tok", "id" to "42"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals("杉果 今日已签到", result.summary)
    }

    @Test
    fun `令牌过期时用 refresh_token 换新再签`() {
        var infoCalls = 0
        val fake = Fake { request ->
            when {
                request.url.contains("clockInfo") -> {
                    infoCalls++
                    if (infoCalls == 1) {
                        throw HeyboxHttpException(401, """{"success":false,"errorCode":1000,"errorMsg":"未登录"}""")
                    }
                    """{"success":true,"data":{"lastClockInAt":"2026-12-10 23:00:00"}}"""
                }
                request.url.endsWith("/auth/session/login/refresh") ->
                    """{"success":true,"data":{"token":"tok-2","refresh_token":"rt-2"}}"""
                request.url.endsWith("doClockIn") -> """{"success":true,"data":{"score":10}}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf("access_token" to "stale", "id" to "42", "refresh_token" to "rt"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals("杉果 果豆 +10", result.summary)
        assertEquals("tok-2", result.refreshedCookies?.get("access_token"))
        assertEquals("rt-2", result.refreshedCookies?.get("refresh_token"))
        // 换完 token 之后提交签到用的是新凭据
        assertEquals("tok-2", bearer(fake.requests.first { it.url.endsWith("doClockIn") }))
        // 请求体要和网页端一样用驼峰 refreshToken，发下划线服务端会回「未登录」
        val refresh = fake.requests.first { it.url.endsWith("/auth/session/login/refresh") }
        assertEquals("""{"refreshToken":"rt"}""", refresh.body)
        // 网页端刷新时不带 Authorization：靠 body 里的 refresh token 认人
        assertNull(bearer(refresh))
    }

    @Test
    fun `刷新响应是驼峰时也能拿到新令牌与过期时间`() {
        val today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString()
        var infoCalls = 0
        val fake = Fake { request ->
            when {
                request.url.contains("clockInfo") -> {
                    infoCalls++
                    if (infoCalls == 1) {
                        throw HeyboxHttpException(401, """{"success":false,"errorCode":1000,"errorMsg":"未登录"}""")
                    }
                    """{"success":true,"data":{"lastClockInAt":"$today 09:00:00"}}"""
                }
                request.url.endsWith("/auth/session/login/refresh") ->
                    """{"success":true,"data":{"token":"tok-2","refreshToken":"rt-2","createdAt":1000,"expiresIn":3600}}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf(
                "access_token" to "stale",
                "refresh_token" to "rt",
                "access_token_expires_in" to "1",
            ),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals("tok-2", result.refreshedCookies?.get("access_token"))
        assertEquals("rt-2", result.refreshedCookies?.get("refresh_token"))
        assertEquals(
            (1000L + 3600L * 1000L).toString(),
            result.refreshedCookies?.get("access_token_expires_in"),
        )
    }

    @Test
    fun `令牌快过期时先换再查，不先打一次 401`() {
        val today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString()
        val fake = Fake { request ->
            when {
                request.url.contains("clockInfo") ->
                    """{"success":true,"data":{"lastClockInAt":"$today 09:00:00"}}"""
                request.url.endsWith("/auth/session/login/refresh") ->
                    """{"success":true,"data":{"token":"tok-2","refreshToken":"rt-2"}}"""
                else -> "{}"
            }
        }
        // 已经过期：时钟接口一次 401 都不该出现
        val expiredAt = System.currentTimeMillis() - 60_000L

        val result = client(fake).runDaily(
            mapOf(
                "access_token" to "stale",
                "refresh_token" to "rt",
                "access_token_expires_in" to expiredAt.toString(),
            ),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals("tok-2", result.refreshedCookies?.get("access_token"))
        assertEquals("tok-2", bearer(fake.requests.first { it.url.contains("clockInfo") }))
        assertTrue(fake.requests.none { it.url.contains("clockInfo") && bearer(it) == "stale" })
    }

    @Test
    fun `令牌还很新时不去刷新`() {
        val today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString()
        val fake = Fake {
            """{"success":true,"data":{"lastClockInAt":"$today 09:00:00"}}"""
        }
        val freshAt = System.currentTimeMillis() + 3600_000L

        client(fake).runDaily(
            mapOf(
                "access_token" to "tok",
                "refresh_token" to "rt",
                "access_token_expires_in" to freshAt.toString(),
            ),
            PlatformOptions(),
        ) {}

        assertTrue(fake.requests.none { it.url.endsWith("/auth/session/login/refresh") })
    }

    @Test
    fun `刷新成功但重试仍过期时也要把新凭据带回去`() {
        val fake = Fake { request ->
            when {
                request.url.contains("clockInfo") ->
                    throw HeyboxHttpException(401, """{"success":false,"errorCode":1000,"errorMsg":"未登录"}""")
                request.url.endsWith("/auth/session/login/refresh") ->
                    """{"success":true,"data":{"token":"tok-2","refreshToken":"rt-2"}}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf("access_token" to "stale", "refresh_token" to "rt"),
            PlatformOptions(),
        ) {}

        assertTrue(result.sessionExpired)
        // 旧 refresh_token 可能已经被换掉，必须把新的落盘，下次才不会继续用旧的
        assertEquals("tok-2", result.refreshedCookies?.get("access_token"))
        assertEquals("rt-2", result.refreshedCookies?.get("refresh_token"))
    }

    @Test
    fun `没有 refresh_token 时过期只能重新登录`() {
        val fake = Fake {
            throw HeyboxHttpException(401, """{"success":false,"errorCode":1000,"errorMsg":"未登录"}""")
        }

        val result = client(fake).runDaily(
            mapOf("access_token" to "stale", "id" to "42"),
            PlatformOptions(),
        ) {}

        assertTrue(result.sessionExpired)
        assertEquals("登录已过期，请在杉果网页重新登录", result.summary)
        assertTrue(fake.requests.none { it.url.endsWith("/auth/session/login/refresh") })
    }

    @Test
    fun `刷新失败也按登录过期处理`() {
        val fake = Fake { request ->
            when {
                request.url.contains("clockInfo") ->
                    throw HeyboxHttpException(401, """{"success":false,"errorCode":1000}""")
                request.url.endsWith("/refresh") ->
                    throw HeyboxHttpException(400, """{"success":false,"errorCode":401}""")
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf("access_token" to "stale", "id" to "42", "refresh_token" to "rt"),
            PlatformOptions(),
        ) {}

        assertTrue(result.sessionExpired)
        assertNull(result.refreshedCookies)
    }

    @Test
    fun `刷新时网络断了不算掉登录`() {
        val fake = Fake { request ->
            when {
                request.url.contains("clockInfo") ->
                    throw HeyboxHttpException(401, """{"success":false,"errorCode":1000}""")
                request.url.endsWith("/refresh") -> throw java.io.IOException("连接超时")
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf("access_token" to "stale", "id" to "42", "refresh_token" to "rt"),
            PlatformOptions(),
        ) {}

        assertTrue(!result.success)
        // 只是这一趟网络不通，refresh_token 还是好的：不能标成过期让用户重登
        assertTrue(!result.sessionExpired)
        assertEquals(FailureKind.NETWORK, result.errorKind)
        assertNull(result.refreshedCookies)
    }

    @Test
    fun `主动刷新遇到网络故障不算掉登录，也不再空打一次时钟接口`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("/refresh") -> throw java.io.IOException("连接被重置")
                else -> """{"success":true,"data":{"lastClockInAt":"2026-12-10 23:00:00"}}"""
            }
        }

        val result = client(fake).runDaily(
            mapOf(
                "access_token" to "stale",
                "refresh_token" to "rt",
                // 已经过期：会先走主动刷新
                "access_token_expires_in" to (System.currentTimeMillis() - 60_000L).toString(),
            ),
            PlatformOptions(),
        ) {}

        assertTrue(!result.success)
        assertTrue(!result.sessionExpired)
        assertEquals(FailureKind.NETWORK, result.errorKind)
        assertTrue(fake.requests.none { it.url.contains("clockInfo") })
    }

    @Test
    fun `刷新时服务端 500 不算掉登录`() {
        val fake = Fake { request ->
            when {
                request.url.contains("clockInfo") ->
                    throw HeyboxHttpException(401, """{"success":false,"errorCode":1000}""")
                request.url.endsWith("/refresh") ->
                    throw HeyboxHttpException(500, """{"success":false}""")
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf("access_token" to "stale", "id" to "42", "refresh_token" to "rt"),
            PlatformOptions(),
        ) {}

        assertTrue(!result.success)
        assertTrue(!result.sessionExpired)
        assertEquals(FailureKind.SERVER, result.errorKind)
    }

    @Test
    fun `刷新返回网页时不算掉登录`() {
        val fake = Fake { request ->
            when {
                request.url.contains("clockInfo") ->
                    throw HeyboxHttpException(401, """{"success":false,"errorCode":1000}""")
                request.url.endsWith("/refresh") -> "<html><body>502 Bad Gateway</body></html>"
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf("access_token" to "stale", "id" to "42", "refresh_token" to "rt"),
            PlatformOptions(),
        ) {}

        assertTrue(!result.success)
        // 风控/网关回的 HTML 不是「令牌无效」的证据
        assertTrue(!result.sessionExpired)
        assertEquals(FailureKind.SERVER, result.errorKind)
    }

    @Test
    fun `刷新响应没有时间字段时清掉旧的过期时间`() {
        var infoCalls = 0
        val fake = Fake { request ->
            when {
                request.url.contains("clockInfo") -> {
                    infoCalls++
                    if (infoCalls == 1) {
                        throw HeyboxHttpException(401, """{"success":false,"errorCode":1000}""")
                    }
                    """{"success":true,"data":{"lastClockInAt":"2026-12-10 23:00:00"}}"""
                }
                request.url.endsWith("/refresh") ->
                    """{"success":true,"data":{"token":"tok-2"}}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf(
                "access_token" to "stale",
                "refresh_token" to "rt",
                "access_token_expires_in" to "1",
            ),
            PlatformOptions(),
        ) {}

        assertEquals("tok-2", result.refreshedCookies?.get("access_token"))
        // 旧戳已经过期；响应没给新时间就删掉，免得之后每次都白刷一遍
        assertNull(result.refreshedCookies?.get("access_token_expires_in"))
    }

    @Test
    fun `服务端报错时带出中文提示`() {
        val fake = Fake { request ->
            when {
                request.url.contains("clockInfo") ->
                    """{"success":true,"data":{"lastClockInAt":"2026-12-10 23:00:00"}}"""
                request.url.endsWith("doClockIn") ->
                    throw HeyboxHttpException(
                        500,
                        """{"success":false,"data":null,"errorMsg":"签到失败，请刷新页面后重试"}""",
                    )
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf("access_token" to "tok", "id" to "42"),
            PlatformOptions(),
        ) {}

        assertTrue(!result.success)
        assertEquals("签到失败，请刷新页面后重试", result.summary)
    }

    @Test
    fun `探测遇到 401 时会先刷新再确认，不是直接报过期`() {
        var infoCalls = 0
        val fake = Fake { request ->
            when {
                request.url.contains("clockInfo") -> {
                    infoCalls++
                    if (infoCalls == 1) {
                        throw HeyboxHttpException(401, """{"success":false,"errorCode":1000,"errorMsg":"未登录"}""")
                    }
                    """{"success":true,"data":{"lastClockInAt":"2026-12-10 23:00:00"}}"""
                }
                request.url.endsWith("/auth/session/login/refresh") ->
                    """{"success":true,"data":{"token":"tok-2","refreshToken":"rt-2"}}"""
                else -> "{}"
            }
        }

        val result = client(fake).probeSession(
            mapOf("access_token" to "stale", "refresh_token" to "rt"),
        )

        assertTrue(result is SessionProbeResult.Ok)
        assertEquals("tok-2", (result as SessionProbeResult.Ok).refreshedCookies?.get("access_token"))
        assertEquals(2, infoCalls)
    }

    @Test
    fun `探测时刷新被拒才算登录过期`() {
        val fake = Fake { request ->
            when {
                request.url.contains("clockInfo") ->
                    throw HeyboxHttpException(401, """{"success":false,"errorCode":1000}""")
                request.url.endsWith("/refresh") ->
                    throw HeyboxHttpException(400, """{"success":false,"errorCode":401}""")
                else -> "{}"
            }
        }

        val result = client(fake).probeSession(
            mapOf("access_token" to "stale", "refresh_token" to "rt"),
        )

        assertTrue(result is SessionProbeResult.Expired)
    }

    @Test
    fun `探测时刷新网络失败不算掉登录`() {
        val fake = Fake { request ->
            when {
                request.url.contains("clockInfo") ->
                    throw HeyboxHttpException(401, """{"success":false,"errorCode":1000}""")
                request.url.endsWith("/refresh") -> throw java.io.IOException("连接超时")
                else -> "{}"
            }
        }

        val result = client(fake).probeSession(
            mapOf("access_token" to "stale", "refresh_token" to "rt"),
        )

        assertTrue(result is SessionProbeResult.Unavailable)
        assertEquals(FailureKind.NETWORK, (result as SessionProbeResult.Unavailable).kind)
    }

    @Test
    fun `探测时 token 快过期会先刷新，不空打一次 401`() {
        val fake = Fake { request ->
            when {
                request.url.contains("clockInfo") ->
                    """{"success":true,"data":{"lastClockInAt":"2026-12-10 23:00:00"}}"""
                request.url.endsWith("/auth/session/login/refresh") ->
                    """{"success":true,"data":{"token":"tok-2","refreshToken":"rt-2"}}"""
                else -> "{}"
            }
        }

        val result = client(fake).probeSession(
            mapOf(
                "access_token" to "stale",
                "refresh_token" to "rt",
                "access_token_expires_in" to (System.currentTimeMillis() - 60_000L).toString(),
            ),
        )

        assertTrue(result is SessionProbeResult.Ok)
        assertEquals("tok-2", bearer(fake.requests.first { it.url.contains("clockInfo") }))
        assertTrue(fake.requests.none { it.url.contains("clockInfo") && bearer(it) == "stale" })
        // 刷新后旧 refresh_token 立刻作废：新令牌必须随结果带回去写回，丢掉它就等于掉登录
        val fresh = (result as SessionProbeResult.Ok).refreshedCookies
        assertEquals("rt-2", fresh?.get("refresh_token"))
    }
}
