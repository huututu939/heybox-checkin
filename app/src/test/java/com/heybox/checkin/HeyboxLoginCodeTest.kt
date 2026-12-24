package com.heybox.checkin

import com.heybox.checkin.core.*
import com.heybox.checkin.data.sendCodeHint
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 小黑盒发验证码这一段。
 *
 * 以前 `sendCode` 拿到响应就当成功：上游回 `show_captcha`（短信根本没发出去）时，
 * App 照样提示「验证码已发送」，用户就一直等不到码，还以为是自己手机号或网络的问题。
 */
class HeyboxLoginCodeTest {

    private val config = HeyboxConfig(
        session = SessionInfo(heyboxId = "-1", pkey = "", deviceId = "device-uuid", tokenId = "Btoken"),
        device = DeviceInfo(model = "PKJ110", osVersion = "17"),
        app = AppInfo(),
    )

    private class FakeTransport(private val body: String) : Transport {
        var lastUrl: String? = null
        override fun execute(request: PreparedRequest): String {
            lastUrl = request.url
            return body
        }
    }

    @Test
    fun `人机验证要当成发码失败`() {
        val transport = FakeTransport(
            """{"status":"show_captcha","msg":"请先验证","version":"1.0","result":{"appid":2061805035}}""",
        )
        val error = runCatching {
            LoginApi.sendCode(HeyboxClient(config, transport), FAKE_PHONE)
        }.exceptionOrNull()
        assertTrue("show_captcha 必须当失败", error is HeyboxApiException)
        assertTrue((error as HeyboxApiException).captchaRequired)
    }

    @Test
    fun `上游说成功才走成功分支`() {
        val transport = FakeTransport("""{"status":"ok","result":{}}""")
        LoginApi.sendCode(HeyboxClient(config, transport), FAKE_PHONE)
        assertTrue(transport.lastUrl!!.contains("/account/get_login_code/"))
    }

    @Test
    fun `人机验证的提示要告诉用户接下来怎么办`() {
        val hint = sendCodeHint(HeyboxApiException("/account/get_login_code/", "show_captcha", "请先验证"))
        assertTrue(hint.contains("人机验证"))
        assertTrue(hint.contains("官方小黑盒 App"))
    }

    @Test
    fun `频繁的提示要说等一分钟`() {
        val hint = sendCodeHint(HeyboxApiException("/account/get_login_code/", "failed", "请求过于频繁"))
        assertTrue(hint.contains("频繁"))
    }

    private companion object {
        /** 只要号码格式合法即可，不对应真实号码。 */
        const val FAKE_PHONE = "19900000000"
    }
}
