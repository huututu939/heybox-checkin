package com.heybox.checkin

import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.core.platform.vivo.VivoClient
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.testing.FakeTransport
import com.heybox.checkin.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * vivo 社区契约：auth/auth 的登录态三态、querySignInfo 的成功/已签到/未登录分界。
 *
 * 响应形状取自 2026-12-26 真实账号实测（已脱敏、假值）：
 * auth/auth 未登录回 40000、登录后带 user.openId / bbsName / uid；
 * querySignInfo 签到成功时 nowSignInFlag=1、prizes.point.points=1、signInIndex=1；
 * 同一天再调一次仍回 code 0，但 nowSignInFlag=0、prizes=null、todaySignInFlag=1。
 */
class VivoContractTest {

    private val cookies = mapOf("refresh_token" to "RT-1", "sessionId" to "S-1")

    private fun client(fake: FakeTransport) = VivoClient(PlatformHttp(fake))

    @Test
    fun `签到成功带回积分和连签`() {
        val fake = FakeTransport().apply {
            on("api/community/signIn/querySignInfo", Fixtures.load("vivo/sign_ok.json"))
        }

        val result = client(fake).runDaily(cookies, PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals("vivo社区 签到成功 · 积分 +1 · 连签 1 天", result.summary)
        assertEquals(1L, result.rewards["signed"])
        assertEquals(1L, result.rewards["points"])
        assertEquals(1L, result.rewards["days"])
        assertEquals("finish", result.tasks["checkin"])
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `已签到文案不算失败`() {
        val fake = FakeTransport().apply {
            on("api/community/signIn/querySignInfo", Fixtures.load("vivo/sign_already.json"))
        }

        val result = client(fake).runDaily(cookies, PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals("vivo社区 今日已签到", result.summary)
        assertEquals(1L, result.rewards["signed"])
        assertEquals(null, result.rewards["points"])
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `未登录判为掉登录`() {
        val fake = FakeTransport().apply {
            on("api/community/signIn/querySignInfo", Fixtures.load("vivo/sign_unauth.json"))
        }

        val result = client(fake).runDaily(cookies, PlatformOptions()) {}

        assertFalse(result.success)
        assertTrue(result.sessionExpired)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `业务错误是普通失败不是掉登录`() {
        val fake = FakeTransport().apply {
            on("api/community/signIn/querySignInfo", Fixtures.load("vivo/sign_error.json"))
        }

        val result = client(fake).runDaily(cookies, PlatformOptions()) {}

        assertFalse(result.success)
        assertFalse(result.sessionExpired)
        assertEquals("活动太火爆，请稍后再试", result.error)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `断网不算掉登录`() {
        val fake = FakeTransport().apply {
            fail("api/community/signIn/querySignInfo", IOException("timeout"))
        }

        val result = client(fake).runDaily(cookies, PlatformOptions()) {}

        assertFalse(result.success)
        assertFalse(result.sessionExpired)
        assertEquals(FailureKind.NETWORK, result.errorKind)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `没有凭据直接判过期不发请求`() {
        val fake = FakeTransport()

        val result = client(fake).runDaily(emptyMap(), PlatformOptions()) {}

        assertFalse(result.success)
        assertTrue(result.sessionExpired)
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `profile 解析 openId 与昵称`() {
        val fake = FakeTransport().apply {
            on("api/community/auth/auth", Fixtures.load("vivo/auth_ok.json"))
        }

        val profile = client(fake).profile(cookies)

        assertEquals("0123456789abcdef", profile?.uid)
        assertEquals("测试用户", profile?.name)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `probeSession 登录有效`() {
        val fake = FakeTransport().apply {
            on("api/community/auth/auth", Fixtures.load("vivo/auth_ok.json"))
        }

        val result = client(fake).probeSession(cookies)

        assertTrue(result is SessionProbeResult.Ok)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `probeSession 未登录判过期`() {
        val fake = FakeTransport().apply {
            on("api/community/auth/auth", Fixtures.load("vivo/auth_unauth.json"))
        }

        val result = client(fake).probeSession(cookies)

        assertTrue(result is SessionProbeResult.Expired)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `probeSession 断网不算过期`() {
        val fake = FakeTransport().apply {
            fail("api/community/auth/auth", IOException("no network"))
        }

        val result = client(fake).probeSession(cookies)

        assertTrue(result is SessionProbeResult.Unavailable)
        assertEquals(FailureKind.NETWORK, (result as SessionProbeResult.Unavailable).kind)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `profile 遇到无法解析的响应返回 null`() {
        val fake = FakeTransport().apply {
            on("api/community/auth/auth", "<html>blocked</html>")
        }

        assertNull(client(fake).profile(cookies))
        fake.assertAllRequestsMatched()
    }
}
