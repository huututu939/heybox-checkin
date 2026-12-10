package com.heybox.checkin

import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.kuro.KuroClient
import com.heybox.checkin.data.PlatformOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 库街区：网页 token、鸣潮活动签到、登录过期。 */
class KuroClientTest {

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

    private val roleList = """
        {"code":200,"data":[{"gameId":3,"serverId":"1000","roleId":46218962,"userId":10065669,"isDefault":true}]}
    """.trimIndent()

    @Test
    fun `未签到会提交并带回星声`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("/gamer/role/list") -> roleList
                request.url.endsWith("/encourage/signIn/initSignInV2") ->
                    """{"code":200,"data":{"isSigIn":false,"eventStartTimes":"2026-12-01 00:00:00"}}"""
                request.url.endsWith("/encourage/signIn/v2") ->
                    """{"code":200,"data":{"todayList":{"goodsId":30013,"goodsNum":5}}}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf("token" to "t", "devcode" to "dc", "distinct_id" to "d", "user_id" to "u"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals("鸣潮 星声 ×5", result.summary)
        assertEquals("finish", result.tasks["wuthering"])
        assertEquals(5L, result.rewards["goods"])
        val sign = fake.requests.first { it.url.endsWith("/encourage/signIn/v2") }
        assertTrue(sign.body.orEmpty().contains("reqMonth=12"))
        assertEquals("h5", sign.headers["source"])
    }

    @Test
    fun `已签到时不再提交`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("/gamer/role/list") -> roleList
                request.url.endsWith("/encourage/signIn/initSignInV2") ->
                    """{"code":200,"data":{"isSigIn":true}}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf("token" to "t"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals("鸣潮 今日已签到", result.summary)
        assertTrue(fake.requests.none { it.url.endsWith("/encourage/signIn/v2") })
    }

    @Test
    fun `1511 也算今天已签`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("/gamer/role/list") -> roleList
                request.url.endsWith("/encourage/signIn/initSignInV2") ->
                    """{"code":200,"data":{"isSigIn":false,"nowServerTimes":"2026-12-10 12:00:00"}}"""
                request.url.endsWith("/encourage/signIn/v2") ->
                    """{"code":1511,"msg":"请勿重复签到"}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(mapOf("token" to "t"), PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals("鸣潮 今日已签到", result.summary)
    }

    @Test
    fun `220 标记登录过期`() {
        val fake = Fake { """{"code":220,"msg":"用户登录已过期"}""" }

        val result = client(fake).runDaily(mapOf("token" to "t"), PlatformOptions()) {}

        assertTrue(result.sessionExpired)
    }

    @Test
    fun `没有绑定鸣潮角色时提示`() {
        val fake = Fake { """{"code":200,"data":[]}""" }

        val result = client(fake).runDaily(mapOf("token" to "t"), PlatformOptions()) {}

        assertTrue(!result.success)
        assertEquals("没有找到已绑定的鸣潮角色，先在库街区绑定角色", result.summary)
    }
}
