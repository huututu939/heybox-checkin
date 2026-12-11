package com.heybox.checkin

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.sonkwo.SonkwoClient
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
}
