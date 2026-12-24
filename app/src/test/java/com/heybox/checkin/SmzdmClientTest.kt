package com.heybox.checkin

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.RunTimeoutException
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.smzdm.SmzdmClient
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** 什么值得买：App 签名、sk、Cookie 对齐与签到结果。 */
class SmzdmClientTest {

    private class Fake(private val handler: (PreparedRequest) -> TransportResponse) : Transport {
        val requests = mutableListOf<PreparedRequest>()

        override fun execute(request: PreparedRequest): String =
            executeWithHeaders(request).body

        override fun executeWithHeaders(request: PreparedRequest): TransportResponse {
            requests += request
            return handler(request)
        }
    }

    private fun client(fake: Transport) = SmzdmClient(PlatformHttp(fake))

    private fun response(
        body: String,
        setCookies: List<String> = emptyList(),
        date: String? = null,
    ): TransportResponse = TransportResponse(
        body,
        buildMap {
            if (setCookies.isNotEmpty()) put("set-cookie", setCookies)
            if (date != null) put("date", listOf(date))
        },
    )

    private val serverDate = "Tue, 22 Dec 2026 09:00:00 GMT"

    private val vipOk = """
        {"error_code":"0","error_msg":"","data":{"base":{
          "display_name":"测试值友","user_smzdm_id":"123456"
        }}}
    """.trimIndent()

    /** 上游 `smzdm_script` 的实现口径：按字母序、去空值、去空格、追加密钥后取 MD5 大写。 */
    @Test
    fun `签名使用上游黄金向量`() {
        val fields = linkedMapOf(
            "basic_v" to "0",
            "f" to "android",
            "time" to "1700000000000",
            "v" to "11.1.98",
            "weixin" to "1",
            "token" to "hello",
            "empty" to " ",
        )
        val actual = client(Fake { response("") }).sign(fields, key = "test-key")
        assertEquals("4006CF163DC3E5B6FA1469C57970AB3E", actual)
    }

    /** 设备串与 sk 的期望值由上游算法独立算出，不能再拿生产函数自己当期望值。 */
    @Test
    fun `设备串与 sk 对齐上游黄金向量`() {
        val fake = Fake { response("") }
        val subject = client(fake)
        val deviceId = subject.deviceId("123456")

        assertEquals("EO0OsZ0oqWu2rxCH2oZGoIMXlU5W41D5", deviceId)
        assertEquals(encryptSk("123456", deviceId), subject.makeSk("123456", deviceId))
    }

    @Test
    fun `正常签到带回积分金币和连签天数`() {
        val fake = Fake { request ->
            when {
                request.url == "https://app-api.smzdm.com/get_server_time" ->
                    response("", date = serverDate)
                request.url.endsWith("/vip") -> response(vipOk)
                request.url.endsWith("/checkin") -> response(
                    """{"error_code":"0","error_msg":"","data":{"daily_num":6,"cpadd":5,"cpoints":100,"cgold":1234,"pre_re_silver":56,"cards":1}}""",
                    setCookies = listOf("sess=fresh-sess; Path=/; Domain=.smzdm.com"),
                )
                else -> response("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("sess" to "SESS-1", "smzdm_id" to "123456", "device_rid" to "old"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals("什么值得买 签到成功 · 积分 +5 · 连签 6 天", result.summary)
        assertEquals("finish", result.tasks["checkin"])
        assertEquals(1L, result.rewards["signed"])
        assertEquals(6L, result.rewards["days"])
        assertEquals(5L, result.rewards["points_add"])
        assertEquals(100L, result.rewards["points"])
        assertEquals(1234L, result.rewards["gold"])
        assertEquals(1234L, result.balance)
        assertEquals("fresh-sess", result.refreshedCookies?.get("sess"))

        val checkin = fake.requests.last { it.url.endsWith("/checkin") }
        val body = checkin.body.orEmpty()
        assertTrue(body, body.contains("token=SESS-1"))
        assertTrue(body, body.contains("sk="))
        assertTrue(body, body.contains("sign="))
        assertTrue(body, body.contains("basic_v=0"))
        assertTrue(body, body.contains("weixin=1"))
        // 签名时间按秒对齐（以 000 结尾），不是本机毫秒
        val time = Regex("""(?:^|&)time=(\d+)""").find(body)!!.groupValues[1]
        assertTrue(time, time.endsWith("000"))

        // device_rid 必须对齐到 sk 里的设备段
        assertTrue(
            checkin.headers.getValue("Cookie").contains("device_rid=21c455b10474b24042d96b607e8bee55"),
        )
        // 空值 device_type 也要出现在 Cookie 头里，iphone 归一成 android
        val cookieHeader = checkin.headers.getValue("Cookie")
        assertTrue(cookieHeader, cookieHeader.contains("device_type="))
        assertTrue(cookieHeader, cookieHeader.contains("device_smzdm=android"))
    }

    @Test
    fun `今天已签过也按成功处理`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("/checkin") ->
                    response("""{"error_code":"0","error_msg":"今日已签到","data":{"daily_num":7,"cgold":100}}""")
                else -> response(vipOk, date = serverDate)
            }
        }

        val result = client(fake).runDaily(
            mapOf("sess" to "SESS-1", "smzdm_id" to "123456"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals("什么值得买 今日已签到", result.summary)
        assertEquals(7L, result.rewards["days"])
    }

    @Test
    fun `验证码错误不能被当成已签到`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("/checkin") ->
                    response("""{"error_code":"110202","error_msg":"请完成验证"}""")
                else -> response(vipOk, date = serverDate)
            }
        }

        val result = client(fake).runDaily(
            mapOf("sess" to "SESS-1", "smzdm_id" to "123456"),
            PlatformOptions(),
        ) {}

        assertFalse(result.success)
        assertEquals(FailureKind.OTHER, result.errorKind)
        assertFalse(result.sessionExpired)
    }

    @Test
    fun `没有 sess 直接判登录过期`() {
        val fake = Fake { response("{}") }
        val result = client(fake).runDaily(emptyMap(), PlatformOptions()) {}

        assertFalse(result.success)
        assertTrue(result.sessionExpired)
        assertEquals(FailureKind.SESSION, result.errorKind)
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `Cookie 只有 sess 时从 vip 接口补账号信息`() {
        val fake = Fake { response(vipOk, date = serverDate) }

        val profile = client(fake).profile(mapOf("sess" to "SESS-1"))

        assertEquals("123456", profile?.userId)
        assertEquals("测试值友", profile?.name)
        assertEquals("123456", profile?.cookies?.get("smzdm_id"))
    }

    @Test
    fun `没读过账号时返回 null`() {
        val fake = Fake { response("{}", date = serverDate) }
        assertNull(client(fake).profile(mapOf("sess" to "SESS-1")))
    }

    @Test
    fun `过期 Cookie 的 vip 响应不会把 0 或 null 当账号`() {
        val fake = Fake { request ->
            if (request.url.contains("/user/info")) {
                response("""{"error_code":"0","data":{"smzdm_id":null,"nickname":null}}""", date = serverDate)
            } else {
                response(
                    """{"error_code":"0","error_msg":"","smzdm_id":null,"data":{"base":{"user_smzdm_id":"0","display_name":null}}}""",
                    date = serverDate,
                )
            }
        }
        assertNull(client(fake).profile(mapOf("sess" to "SESS-1")))
    }

    @Test
    fun `vip 网络失败不能判成登录过期`() {
        val fake = Fake { request ->
            when {
                request.url == "https://app-api.smzdm.com/get_server_time" ->
                    response("", date = serverDate)
                request.url.contains("/vip") || request.url.contains("/user/info") ->
                    throw IOException("timeout")
                else -> response("{}")
            }
        }

        val result = client(fake).runDaily(mapOf("sess" to "SESS-1"), PlatformOptions()) {}

        assertFalse(result.success)
        assertEquals(FailureKind.NETWORK, result.errorKind)
        assertFalse(result.sessionExpired)
    }

    @Test
    fun `checkin 返回 429 归为限流`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("/checkin") -> throw HeyboxHttpException(429, "")
                else -> response(vipOk, date = serverDate)
            }
        }

        val result = client(fake).runDaily(
            mapOf("sess" to "SESS-1", "smzdm_id" to "123456"),
            PlatformOptions(),
        ) {}

        assertEquals(FailureKind.RATE_LIMIT, result.errorKind)
        assertFalse(result.sessionExpired)
    }

    @Test
    fun `RunTimeoutException 必须向上抛`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("/checkin") ->
                    throw RunTimeoutException("正在签到", 30_000L, 30_000L)
                else -> response(vipOk, date = serverDate)
            }
        }

        assertThrows(RunTimeoutException::class.java) {
            client(fake).runDaily(
                mapOf("sess" to "SESS-1", "smzdm_id" to "123456"),
                PlatformOptions(),
            ) {}
        }
    }

    @Test
    fun `user Cookie 经过 URL 编码也能解析出账号`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("/checkin") -> response("""{"error_code":"0","error_msg":""}""")
                else -> response(vipOk, date = serverDate)
            }
        }

        val result = client(fake).runDaily(
            mapOf("sess" to "SESS-1", "user" to "user%3A123456%7Cnickname"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        val checkin = fake.requests.last { it.url.endsWith("/checkin") }
        assertTrue(
            checkin.headers.getValue("Cookie").contains("device_rid=21c455b10474b24042d96b607e8bee55"),
        )
    }

    /** 独立实现一份上游的 sk 加密，避免拿生产函数自己当期望值。 */
    private fun encryptSk(userId: String, deviceId: String): String {
        val key = "geZm53XAspb02exN".toByteArray(Charsets.UTF_8).copyOf(8)
        val cipher = javax.crypto.Cipher.getInstance("DES/ECB/PKCS5Padding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(key, "DES"),
        )
        return java.util.Base64.getEncoder().encodeToString(
            cipher.doFinal((userId + deviceId).toByteArray(Charsets.UTF_8)),
        )
    }
}
