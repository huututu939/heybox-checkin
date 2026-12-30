package com.heybox.checkin

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.core.platform.qidian.QidianClient
import com.heybox.checkin.core.platform.qidian.QidianCredentials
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
 * 起点读书契约：四项凭据解析、签名请求、签到/签到详情与登录态三态。
 *
 * QDInfo / SDKSign 是用协议常量加密的假数据，账号、昵称、ywkey 都是测试值；
 * 夹具按 qdapi 的公开响应形状构造，真实响应要等真机验证后再补。
 */
class QidianContractTest {

    private val qdInfo =
        "qEBBSLTwYH1fFUOfYVrhw5NBKmV7KIrMd9lBb3L/FkLScNpfOFSpjcvuv5r9HZFFyZQGBIV3KJiugzgTjWpMSpOjD+nRF5PEyGIiytjVB5Z1GYBeITs3Cb6kbIkQkdQeXLCShNyk2Pk3IMtBaV+9Ug=="
    private val sdkSign =
        "tDG5aDrD9B1LspMTVKtN3Miw8+hPWkgdTN+uwo+TwrumEqvv5FMAkgWG3pzr8QpZ0+vYbPcyy+4SkjUvhegnrSLtlw/MGDtcrV/iYEFOPrRY1BqAzzkWwaivJeVFgbq+8UBJgnob0ebsgcF1YpfH5MkrZSIsFj1W"

    private fun cookies(): Map<String, String> = mapOf(
        "QDInfo" to qdInfo,
        "SDKSign" to sdkSign,
        "ywkey" to "test-ywkey",
        "ywguid" to "517242860",
    )

    private fun client(fake: FakeTransport) = QidianClient(PlatformHttp(fake))

    @Test
    fun `签到成功并读取签到详情`() {
        var detailCalls = 0
        val fake = FakeTransport().apply {
            on("checkin/detail") {
                detailCalls++
                val body = if (detailCalls == 1) {
                    Fixtures.load("qidian/checkin_detail_unsigned.json")
                } else {
                    Fixtures.load("qidian/checkin_detail_signed.json")
                }
                TransportResponse(body)
            }
            on("checkin/checkin", Fixtures.load("qidian/checkin_ok.json"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals(
            "起点读书 签到成功 · 连签 5 天 · 章节卡碎片 ×1 · 点币 ×10 · 本周 4/7 天",
            result.summary,
        )
        assertEquals(1L, result.rewards["signed"])
        assertEquals(5L, result.rewards["days"])
        assertEquals(4L, result.rewards["week"])
        assertEquals(3L, result.rewards["fragments"])
        assertEquals(1010L, result.balance)
        assertEquals("finish", result.tasks["checkin"])
        assertTrue(fake.requests.any { it.url.contains("checkin/checkin") && it.body != null })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `今日已签到不再发签到请求`() {
        val fake = FakeTransport().apply {
            on("checkin/detail", Fixtures.load("qidian/checkin_detail_signed.json"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals("起点读书 今日已签到 · 本周 4/7 天", result.summary)
        assertEquals(1L, result.rewards["signed"])
        assertNull(result.rewards["days"])
        assertEquals(4L, result.rewards["week"])
        assertTrue(fake.requests.none { it.url.contains("checkin/checkin") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `签到被极验拦截报失败`() {
        val fake = FakeTransport().apply {
            on("checkin/detail", Fixtures.load("qidian/checkin_detail_unsigned.json"))
            on("checkin/checkin", Fixtures.load("qidian/checkin_risk.json"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions()) {}

        assertFalse(result.success)
        assertFalse(result.sessionExpired)
        // 风控/验证码归为 CAPTCHA：不复用自动重试预算（重试也过不去，还会加重风控）
        assertEquals(FailureKind.CAPTCHA, result.errorKind)
        assertTrue(result.error.orEmpty().contains("验证码"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `签到业务错误是普通失败`() {
        val fake = FakeTransport().apply {
            on("checkin/detail", Fixtures.load("qidian/checkin_detail_unsigned.json"))
            on("checkin/checkin", Fixtures.load("qidian/checkin_error.json"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions()) {}

        assertFalse(result.success)
        assertFalse(result.sessionExpired)
        assertEquals(FailureKind.OTHER, result.errorKind)
        assertTrue(result.error.orEmpty().contains("活动已结束"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `未登录文案判为掉登录`() {
        val fake = FakeTransport().apply {
            on("checkin/detail", Fixtures.load("qidian/checkin_unauth.json"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions()) {}

        assertFalse(result.success)
        assertTrue(result.sessionExpired)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `HTTP 401 判为掉登录`() {
        val fake = FakeTransport().apply {
            on("checkin/detail") { throw HeyboxHttpException(401, "Unauthorized") }
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions()) {}

        assertFalse(result.success)
        assertTrue(result.sessionExpired)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `断网是网络失败不是掉登录`() {
        val fake = FakeTransport().apply {
            fail("checkin/detail", IOException("no network"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions()) {}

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
    fun `凭据解密失败直接判过期不发请求`() {
        val fake = FakeTransport()
        val bad = cookies() + ("QDInfo" to "not-a-valid-qdinfo")

        val result = client(fake).runDaily(bad, PlatformOptions()) {}

        assertFalse(result.success)
        assertTrue(result.sessionExpired)
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `请求带上 SDKSign、Cookie 与动态 UA`() {
        val fake = FakeTransport().apply {
            on("checkin/detail", Fixtures.load("qidian/checkin_detail_signed.json"))
        }

        client(fake).runDaily(cookies(), PlatformOptions()) {}

        val request = fake.requests.first()
        val sdk = request.headers["SDKSign"].orEmpty()
        assertTrue(sdk.isNotBlank())
        assertTrue("SDKSign 应每 60 字符分段", sdk.contains(" "))
        val cookie = request.headers["Cookie"].orEmpty()
        assertTrue(cookie.contains("ywkey=test-ywkey"))
        assertTrue(cookie.contains("ywguid=517242860"))
        assertTrue(cookie.contains("QDInfo="))
        assertTrue(request.headers["User-Agent"].orEmpty().contains("QDReaderAndroid/7.9.486"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `粘贴 cURL 能自动提取四项凭据`() {
        val curl = """
            curl 'https://h5.if.qidian.com/argus/api/v2/checkin/detail' \
              -H 'Cookie: ywkey=curl-key; ywguid=517242860; QDInfo=$qdInfo' \
              -H 'SDKSign: $sdkSign' \
              -H 'User-Agent: QDReaderAndroid'
        """.trimIndent()

        val cookies = QidianCredentials.parse(curl)

        assertEquals("curl-key", cookies["ywkey"])
        assertEquals("517242860", cookies["ywguid"])
        assertEquals(qdInfo, cookies["QDInfo"])
        assertEquals(sdkSign, cookies["SDKSign"])
    }

    @Test
    fun `粘贴纯 Cookie 或 -b 参数也能解析`() {
        val plain = QidianCredentials.parse(
            "QDInfo=$qdInfo; SDKSign=$sdkSign; ywkey=plain-key; ywguid=517242860",
        )
        assertEquals("plain-key", plain["ywkey"])
        assertEquals(sdkSign, plain["SDKSign"])

        val curl = """curl 'https://h5.if.qidian.com/' -b 'ywkey=-b-key; ywguid=517242860; QDInfo=$qdInfo'"""
        val fromB = QidianCredentials.parse(curl)
        assertEquals("-b-key", fromB["ywkey"])
        assertEquals(qdInfo, fromB["QDInfo"])
    }

    @Test
    fun `profile 用主页面和登录信息读取账号`() {
        val fake = FakeTransport().apply {
            on("video/adv/mainPage", Fixtures.load("qidian/main_page_ok.json"))
            on("user/getlogininfo", Fixtures.load("qidian/login_info_ok.json"))
        }

        val profile = client(fake).profile(cookies())

        assertEquals("123456789", profile?.uid)
        assertEquals("测试用户", profile?.name)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `probeSession 登录有效`() {
        val fake = FakeTransport().apply {
            on("video/adv/mainPage", Fixtures.load("qidian/main_page_ok.json"))
        }

        val result = client(fake).probeSession(cookies())

        assertTrue(result is SessionProbeResult.Ok)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `probeSession 未登录判过期`() {
        val fake = FakeTransport().apply {
            on("video/adv/mainPage", Fixtures.load("qidian/main_page_unauth.json"))
        }

        val result = client(fake).probeSession(cookies())

        assertTrue(result is SessionProbeResult.Expired)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `probeSession 断网不算过期`() {
        val fake = FakeTransport().apply {
            fail("video/adv/mainPage", IOException("no network"))
        }

        val result = client(fake).probeSession(cookies())

        assertTrue(result is SessionProbeResult.Unavailable)
        assertEquals(FailureKind.NETWORK, (result as SessionProbeResult.Unavailable).kind)
        fake.assertAllRequestsMatched()
    }
}
