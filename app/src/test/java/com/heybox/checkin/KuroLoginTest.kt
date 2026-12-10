package com.heybox.checkin

import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.kuro.KuroClient
import com.heybox.checkin.core.platform.kuro.KuroLoginResult
import com.heybox.checkin.core.platform.kuro.KuroSmsResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 库街区 H5 短信登录。 */
class KuroLoginTest {

    private class Fake(private val handler: (PreparedRequest) -> String) : Transport {
        val requests = mutableListOf<PreparedRequest>()

        override fun execute(request: PreparedRequest): String {
            requests += request
            return handler(request)
        }

        override fun executeWithHeaders(request: PreparedRequest): TransportResponse =
            TransportResponse(execute(request))
    }

    private fun client(fake: Transport) = KuroClient(PlatformHttp(fake))

    @Test
    fun `发码成功`() {
        val fake = Fake {
            """{"code":200,"success":true,"data":{"geeTest":false}}"""
        }

        assertEquals(KuroSmsResult.Sent, client(fake).sendSms("13800138000"))
        assertEquals("13800138000", fake.requests.single().body.orEmpty().substringAfter("mobile=").substringBefore("&"))
    }

    @Test
    fun `触发极验时明确告知`() {
        val fake = Fake {
            """{"code":200,"success":true,"data":{"geeTest":true}}"""
        }

        assertEquals(KuroSmsResult.NeedCaptcha, client(fake).sendSms("13800138000"))
    }

    @Test
    fun `验证码登录换出 token 和用户 id`() {
        val fake = Fake {
            """{"code":200,"success":true,"data":{"token":"tok-1","userId":10065669,"userName":"阿岚"}}"""
        }

        val result = client(fake).login("13800138000", "123456") as KuroLoginResult.Success

        assertEquals("tok-1", result.auth.cookies["token"])
        assertEquals("10065669", result.auth.cookies["user_id"])
        assertEquals("10065669", result.auth.accountId)
        assertEquals("阿岚", result.auth.displayName)
    }

    @Test
    fun `验证码错误时带回服务端提示`() {
        val fake = Fake {
            """{"code":220,"success":false,"msg":"验证码错误或已过期"}"""
        }

        val result = client(fake).login("13800138000", "000000")

        assertTrue(result is KuroLoginResult.Failed)
        assertEquals("验证码错误或已过期", (result as KuroLoginResult.Failed).message)
    }
}
