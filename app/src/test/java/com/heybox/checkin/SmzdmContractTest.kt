package com.heybox.checkin

import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.core.platform.smzdm.SmzdmClient
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.testing.FakeTransport
import com.heybox.checkin.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 什么值得买契约：error_code 字符串、已签文案、验证码与登录失效的分界。 */
class SmzdmContractTest {

    private val serverDate = "Tue, 22 Dec 2026 09:00:00 GMT"

    private fun client(fake: FakeTransport) = SmzdmClient(PlatformHttp(fake))

    private fun response(body: String, cookies: List<String> = emptyList()): TransportResponse =
        TransportResponse(
            body = body,
            headers = buildMap {
                put("date", listOf(serverDate))
                if (cookies.isNotEmpty()) put("set-cookie", cookies)
            },
        )

    private fun happyTransport(checkin: String): FakeTransport = FakeTransport().apply {
        on("get_server_time") { response("") }
        on("/checkin") { response(checkin, listOf("sess=fresh-sess; Path=/; Domain=.smzdm.com")) }
    }

    @Test
    fun `签到成功带回积分连签和金币`() {
        val fake = happyTransport(Fixtures.load("smzdm/checkin_ok.json"))

        val result = client(fake).runDaily(
            mapOf("sess" to "SESS-1", "smzdm_id" to "123456"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals("什么值得买 签到成功 · 积分 +5 · 连签 6 天", result.summary)
        assertEquals(1L, result.rewards["signed"])
        assertEquals(6L, result.rewards["days"])
        assertEquals(5L, result.rewards["points_add"])
        assertEquals(1234L, result.rewards["gold"])
        assertEquals("fresh-sess", result.refreshedCookies?.get("sess"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `已签到文案不算失败`() {
        val fake = happyTransport(Fixtures.load("smzdm/checkin_already.json"))

        val result = client(fake).runDaily(
            mapOf("sess" to "SESS-1", "smzdm_id" to "123456"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals("什么值得买 今日已签到", result.summary)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `需要验证码是普通失败不是掉登录`() {
        val fake = happyTransport(Fixtures.load("smzdm/checkin_verify.json"))

        val result = client(fake).runDaily(
            mapOf("sess" to "SESS-1", "smzdm_id" to "123456"),
            PlatformOptions(),
        ) {}

        assertFalse(result.success)
        assertFalse(result.sessionExpired)
        assertEquals("请完成验证", result.error)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `登录失效文案判为掉登录`() {
        val fake = happyTransport(Fixtures.load("smzdm/checkin_session.json"))

        val result = client(fake).runDaily(
            mapOf("sess" to "SESS-1", "smzdm_id" to "123456"),
            PlatformOptions(),
        ) {}

        assertFalse(result.success)
        assertTrue(result.sessionExpired)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `vip 返回 smzdm_id 0 时探测判失效`() {
        val fake = FakeTransport().apply {
            on("get_server_time") { response("") }
            on("user-api.smzdm.com/vip", Fixtures.load("smzdm/vip_zero.json"))
            on("jsonp_get_current", """{"data":{"smzdm_id":"0","nickname":""}}""")
        }

        val result = client(fake).probeSession(mapOf("sess" to "SESS-1"))

        assertTrue(result is SessionProbeResult.Expired)
        fake.assertAllRequestsMatched()
    }
}
