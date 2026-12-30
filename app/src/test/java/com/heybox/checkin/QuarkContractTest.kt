package com.heybox.checkin

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.core.platform.quark.QuarkClient
import com.heybox.checkin.core.platform.quark.QuarkCrypto
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.testing.FakeTransport
import com.heybox.checkin.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 夸克网盘契约。
 *
 * 重点守两件事：
 * 1. 现算出来的凭据与服务端认的是同一套算法（用固定向量钉死）；
 * 2. **HTTP 200 + 空 data 必须判失败**——那是网页 Cookie 那条路特有的假成功，
 *    不挡住的话记录页会写「签到成功」、月报会算完成率、对账会以为空间涨了。
 */
class QuarkContractTest {

    private val cookies = mapOf(
        "service_ticket" to "SERVICE-TICKET-VECTOR",
        "uid" to "1234567890",
        "nickname" to "tester",
        "utdid" to "axT79testutdid000000",
    )

    private fun client(fake: FakeTransport) = QuarkClient(PlatformHttp(fake))

    @Test
    fun `现算的凭据与服务端认的是同一套算法`() {
        val wg = QuarkCrypto.mint(
            ticket = "SERVICE-TICKET-VECTOR",
            uid = "1234567890",
            nickname = "tester",
            vcode = "1798125902000",
        )
        // 与真实跑通那次同一把密钥算出来的结果（固定向量，防算法漂移）
        assertEquals(
            "NxTM82ydXkgjV9MdrXr25ZO0eyzUaD9BJDx01JboyUQ4OogS47iadr4BAZAh4WuhGsYTNvzZVwnmmGHR440mKF6A",
            wg.kps,
        )
        assertEquals(
            "NxSrKxwrkdEzUKFlRKm+wraVevvNYa8MLSp5A1D+diLFpYLiGe2wnxAHqoAmVsvjMr0=",
            wg.sign,
        )
        // 信封能原样拆回来
        assertEquals(
            "token=SERVICE-TICKET-VECTOR&uid=1234567890&nickname=tester",
            QuarkCrypto.decryptAny(wg.kps),
        )
    }

    @Test
    fun `UOP 签名是 3714 开头加 40 位十六进制`() {
        val sign = QuarkCrypto.uopSign(mapOf("a" to "1", "b" to "2"))
        assertTrue(sign.startsWith("3714"))
        assertEquals(44, sign.length)
    }

    @Test
    fun `签到成功带回空间与连签天数`() {
        var infoCalls = 0
        val fake = FakeTransport().apply {
            on("growth/info") {
                infoCalls++
                val body = if (infoCalls == 1) {
                    Fixtures.load("quark/growth_info.json")
                } else {
                    Fixtures.load("quark/growth_info_signed.json")
                }
                com.heybox.checkin.core.TransportResponse(body)
            }
            on("growth/sign", Fixtures.load("quark/growth_sign.json"))
        }

        val result = client(fake).runDaily(cookies, PlatformOptions(), {})

        assertTrue(result.success)
        assertEquals(1L, result.rewards["signed"])
        assertEquals(100L, result.rewards["bonus"])
        assertEquals(8L, result.rewards["days"])
        assertEquals("finish", result.tasks["sign"])
        assertTrue(result.summary.contains("+100 MB"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `今天已签过就不再请求签到`() {
        val fake = FakeTransport().apply {
            on("growth/info", Fixtures.load("quark/growth_info_signed.json"))
        }

        val result = client(fake).runDaily(cookies, PlatformOptions(), {})

        assertTrue(result.success)
        assertEquals("夸克网盘 今日已签到 · 连续签到 8 天", result.summary)
        assertFalse(result.rewards.containsKey("bonus"))
        assertEquals(8L, result.rewards["days"])
        // 只查了状态，没有发签到请求
        assertTrue(fake.requests.none { it.url.contains("growth/sign") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `HTTP 200 但 data 为空要判失败`() {
        val fake = FakeTransport().apply {
            on("growth/info", Fixtures.load("quark/growth_info_empty.json"))
            // 票据续期：UOP 通道没给出新票据
            on("wsg_access", "{}")
        }

        val result = client(fake).runDaily(cookies, PlatformOptions(), {})

        assertFalse("空 data 不能当成成功", result.success)
        assertTrue(result.sessionExpired)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `重复签到的 44210 当成成功`() {
        val fake = FakeTransport().apply {
            on("growth/info", Fixtures.load("quark/growth_info.json"))
            on("growth/sign", Fixtures.load("quark/growth_sign_repeat.json"))
        }

        val result = client(fake).runDaily(cookies, PlatformOptions(), {})

        assertTrue(result.success)
        assertFalse("重复签到没有新奖励", result.rewards.containsKey("bonus"))
        // 「本来就已经签过」不该说成「刚签到的」
        // （HTTP 200 这条分支和 4xx 那条分支都要标 alreadySigned）
        assertTrue(result.summary.startsWith("夸克网盘 今日已签到"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `重复签到回 400 也要当成成功`() {
        // 真机实测：夸克的「今天已经签过」是 HTTP 400 + body 里的 code 44210，
        // 不是 200。当成失败就会把已经签到的一天记成漏签。
        val fake = FakeTransport().apply {
            on("growth/info", Fixtures.load("quark/growth_info.json"))
            fail(
                "growth/sign",
                HeyboxHttpException(
                    400,
                    Fixtures.load("quark/growth_sign_repeat.json"),
                ),
            )
        }

        val result = client(fake).runDaily(cookies, PlatformOptions(), {})

        assertTrue(result.success)
        assertFalse(result.rewards.containsKey("bonus"))
        // 「本来就已经签过」不该说成「刚签到的」
        assertTrue(result.summary.startsWith("夸克网盘 今日已签到"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `凭据失效回 401 要判登录过期`() {
        val fake = FakeTransport().apply {
            fail(
                "growth/info",
                HeyboxHttpException(401, Fixtures.load("quark/growth_expired.json")),
            )
            on("wsg_access", "{}")
        }

        val result = client(fake).runDaily(cookies, PlatformOptions(), {})

        assertFalse(result.success)
        assertTrue("凭据失效要提示重登", result.sessionExpired)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `凭据失效判为登录过期`() {
        val fake = FakeTransport().apply {
            on("growth/info", Fixtures.load("quark/growth_expired.json"))
            // 票据续期：UOP 通道没给出新票据
            on("wsg_access", "{}")
        }

        val result = client(fake).runDaily(cookies, PlatformOptions(), {})

        assertFalse(result.success)
        assertTrue(result.sessionExpired)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `体检：凭据有效`() {
        val fake = FakeTransport().apply {
            on("growth/info", Fixtures.load("quark/growth_info.json"))
        }

        val result = client(fake).probeSession(cookies)

        assertTrue(result is SessionProbeResult.Ok)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `体检：凭据失效`() {
        val fake = FakeTransport().apply {
            on("growth/info", Fixtures.load("quark/growth_expired.json"))
            // 与 runDaily 一致：票据失效会先走 UOP 续期，续不到才判过期
            on("wsg_access", "{}")
        }

        val result = client(fake).probeSession(cookies)

        assertTrue(result is SessionProbeResult.Expired)
        fake.assertAllRequestsMatched()
    }
}
