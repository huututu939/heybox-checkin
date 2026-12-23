package com.heybox.checkin

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.sonkwo.SonkwoClient
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.testing.FakeTransport
import com.heybox.checkin.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** 杉果契约：clockInfo、doClockIn、greater_than 与 refresh 的边界。 */
class SonkwoContractTest {

    private fun client(fake: FakeTransport) = SonkwoClient(PlatformHttp(fake))

    @Test
    fun `未签到会提交并带回果豆`() {
        val fake = FakeTransport().apply {
            on("clockInfo", Fixtures.load("sonkwo/clock_info_unsigned.json"))
            on("doClockIn", Fixtures.load("sonkwo/do_clock_in.json"))
        }

        val result = client(fake).runDaily(
            mapOf("access_token" to "tok", "id" to "42", "refresh_token" to "rt"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals("杉果 果豆 +10", result.summary)
        assertEquals(10L, result.rewards["beans"])
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `令牌过期时 refresh 换新后继续签到`() {
        var clockCalls = 0
        val fake = FakeTransport().apply {
            on("clockInfo") {
                clockCalls++
                if (clockCalls == 1) throw HeyboxHttpException(401, """{"success":false,"errorCode":1000}""")
                TransportResponse(Fixtures.load("sonkwo/clock_info_unsigned.json"))
            }
            on("login/refresh", Fixtures.load("sonkwo/refresh_ok.json"))
            on("doClockIn", Fixtures.load("sonkwo/do_clock_in.json"))
        }

        val result = client(fake).runDaily(
            mapOf("access_token" to "old", "id" to "42", "refresh_token" to "rt"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals("ACCESS-NEW", result.refreshedCookies?.get("access_token"))
        assertEquals("REFRESH-NEW", result.refreshedCookies?.get("refresh_token"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `refresh 明确被拒判为登录过期`() {
        var clockCalls = 0
        val fake = FakeTransport().apply {
            on("clockInfo") {
                clockCalls++
                if (clockCalls == 1) throw HeyboxHttpException(401, """{"success":false,"errorCode":1000}""")
                TransportResponse(Fixtures.load("sonkwo/clock_info_unsigned.json"))
            }
            on("login/refresh", Fixtures.load("sonkwo/refresh_rejected.json"))
        }

        val result = client(fake).runDaily(
            mapOf("access_token" to "old", "id" to "42", "refresh_token" to "rt"),
            PlatformOptions(),
        ) {}

        assertFalse(result.success)
        assertTrue(result.sessionExpired)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `refresh 断网只是网络失败不是掉登录`() {
        val fake = FakeTransport().apply {
            on("clockInfo") { throw HeyboxHttpException(401, """{"success":false,"errorCode":1000}""") }
            on("login/refresh") { throw IOException("连接被重置") }
        }

        val result = client(fake).runDaily(
            mapOf("access_token" to "old", "id" to "42", "refresh_token" to "rt"),
            PlatformOptions(),
        ) {}

        assertFalse(result.success)
        assertFalse(result.sessionExpired)
        assertEquals(FailureKind.NETWORK, result.errorKind)
        fake.assertAllRequestsMatched()
    }
}
