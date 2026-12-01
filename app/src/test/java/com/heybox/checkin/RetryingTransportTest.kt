package com.heybox.checkin

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.RetryingTransport
import com.heybox.checkin.core.Transport
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** 只重试安全 GET：签到与上报这类有副作用的请求不能因为一次超时被重复提交。 */
class RetryingTransportTest {

    private class Fake(private val failures: Int, private val error: () -> Throwable) : Transport {
        var calls = 0
        override fun execute(request: PreparedRequest): String {
            calls++
            if (calls <= failures) throw error()
            return "ok"
        }
    }

    private fun get(url: String) = PreparedRequest(url, emptyMap())

    private fun transport(fake: Transport) = RetryingTransport(fake, sleep = {})

    @Test
    fun `安全 GET 超时后会重试`() {
        val fake = Fake(2) { SocketTimeoutException("timeout") }
        val result = transport(fake).execute(get("https://api.xiaoheihe.cn/task/list_v2/"))

        assertEquals("ok", result)
        assertEquals(3, fake.calls)
    }

    @Test
    fun `签到请求不重试`() {
        val fake = Fake(1) { SocketTimeoutException("timeout") }
        assertThrows(SocketTimeoutException::class.java) {
            transport(fake).execute(get("https://api.xiaoheihe.cn/task/sign_v3/sign?heybox_id=1"))
        }

        assertEquals(1, fake.calls)
    }

    @Test
    fun `有请求体的上报不重试`() {
        val fake = Fake(1) { SocketTimeoutException("timeout") }
        assertThrows(SocketTimeoutException::class.java) {
            transport(fake).execute(
                PreparedRequest("https://data.xiaoheihe.cn/account/data_report/?type=104", emptyMap(), "body"),
            )
        }

        assertEquals(1, fake.calls)
    }

    @Test
    fun `服务端 5xx 重试而 4xx 不重试`() {
        val server = Fake(1) { HeyboxHttpException(502, "") }
        assertEquals("ok", transport(server).execute(get("https://api.xiaoheihe.cn/task/list_v2/")))
        assertEquals(2, server.calls)

        val client = Fake(1) { HeyboxHttpException(400, "") }
        assertThrows(HeyboxHttpException::class.java) {
            transport(client).execute(get("https://api.xiaoheihe.cn/task/list_v2/"))
        }
        assertEquals(1, client.calls)
    }
}