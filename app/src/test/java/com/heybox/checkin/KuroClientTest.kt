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

/** 库街区：网页 token、鸣潮/战双活动签到、登录过期。 */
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

    private val wutheringRole =
        """{"gameId":3,"serverId":"1000","roleId":46218962,"userId":10065669,"isDefault":true}"""

    private val pgrRole =
        """{"gameId":2,"serverId":"1000","roleId":100000001,"userId":10065669,"isDefault":true}"""

    private fun roleList(vararg roles: String) =
        """{"code":200,"data":[${roles.joinToString(",")}]}"""

    private fun only(key: String) = PlatformOptions(games = setOf(key))

    @Test
    fun `未签到会提交并带回星声`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("/gamer/role/list") -> roleList(wutheringRole)
                request.url.endsWith("/encourage/signIn/initSignInV2") ->
                    """{"code":200,"data":{"isSigIn":false,"eventStartTimes":"2026-12-01 00:00:00"}}"""
                request.url.endsWith("/encourage/signIn/v2") ->
                    """{"code":200,"data":{"todayList":{"goodsId":30013,"goodsNum":5}}}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf("token" to "t", "devcode" to "dc", "distinct_id" to "d", "user_id" to "u"),
            only("wuthering"),
        ) {}

        assertTrue(result.success)
        assertEquals("鸣潮 星声 ×5", result.summary)
        assertEquals("finish", result.tasks["wuthering"])
        assertEquals(5L, result.rewards["goods_wuthering"])
        assertEquals(1L, result.rewards["signed"])
        val sign = fake.requests.first { it.url.endsWith("/encourage/signIn/v2") }
        assertTrue(sign.body.orEmpty().contains("reqMonth=12"))
        assertTrue(sign.body.orEmpty().contains("gameId=3"))
        assertEquals("h5", sign.headers["source"])
    }

    @Test
    fun `已签到时不再提交`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("/gamer/role/list") -> roleList(wutheringRole)
                request.url.endsWith("/encourage/signIn/initSignInV2") ->
                    """{"code":200,"data":{"isSigIn":true}}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(mapOf("token" to "t"), only("wuthering")) {}

        assertTrue(result.success)
        assertEquals("鸣潮 今日已签到", result.summary)
        assertEquals("already", result.tasks["wuthering"])
        assertTrue(fake.requests.none { it.url.endsWith("/encourage/signIn/v2") })
    }

    @Test
    fun `1511 也算今天已签`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("/gamer/role/list") -> roleList(wutheringRole)
                request.url.endsWith("/encourage/signIn/initSignInV2") ->
                    """{"code":200,"data":{"isSigIn":false,"nowServerTimes":"2026-12-10 12:00:00"}}"""
                request.url.endsWith("/encourage/signIn/v2") ->
                    """{"code":1511,"msg":"请勿重复签到"}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(mapOf("token" to "t"), only("wuthering")) {}

        assertTrue(result.success)
        assertEquals("鸣潮 今日已签到", result.summary)
    }

    @Test
    fun `同时签鸣潮和战双`() {
        val fake = Fake { request ->
            val body = request.body.orEmpty()
            when {
                request.url.endsWith("/gamer/role/list") ->
                    if (body.contains("gameId=3")) roleList(wutheringRole) else roleList(pgrRole)
                request.url.endsWith("/encourage/signIn/initSignInV2") ->
                    if (body.contains("gameId=3")) {
                        """{"code":200,"data":{"isSigIn":false,"eventStartTimes":"2026-12-01 00:00:00"}}"""
                    } else {
                        """{"code":200,"data":{"isSigIn":true,"nowServerTimes":"2026-12-10 12:00:00"}}"""
                    }
                request.url.endsWith("/encourage/signIn/v2") ->
                    """{"code":200,"data":{"todayList":{"goodsName":"星声","goodsNum":5}}}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf("token" to "t", "user_id" to "u"),
            PlatformOptions(games = setOf("wuthering", "pgr")),
        ) {}

        assertTrue(result.success)
        assertEquals("鸣潮 星声 ×5 · 战双 今日已签到", result.summary)
        assertEquals("finish", result.tasks["wuthering"])
        assertEquals("already", result.tasks["pgr"])
        assertEquals(2L, result.rewards["signed"])
        assertEquals(5L, result.rewards["goods_wuthering"])
        // 战双已经签过，不应该再提交
        assertTrue(fake.requests.count { it.url.endsWith("/encourage/signIn/v2") } == 1)
    }

    @Test
    fun `只签勾选的游戏`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("/gamer/role/list") -> roleList(pgrRole)
                request.url.endsWith("/encourage/signIn/initSignInV2") ->
                    """{"code":200,"data":{"isSigIn":true}}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(mapOf("token" to "t"), only("pgr")) {}

        assertTrue(result.success)
        assertEquals("战双 今日已签到", result.summary)
        val roleCall = fake.requests.first { it.url.endsWith("/gamer/role/list") }
        assertTrue(roleCall.body.orEmpty().contains("gameId=2"))
        assertTrue(fake.requests.none { it.body.orEmpty().contains("gameId=3") })
    }

    @Test
    fun `没有勾选游戏时直接失败`() {
        val fake = Fake { "{}" }

        val result = client(fake).runDaily(mapOf("token" to "t"), PlatformOptions(games = emptySet())) {}

        assertTrue(!result.success)
        assertEquals("没有选择要签到的游戏", result.summary)
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `220 标记登录过期`() {
        val fake = Fake { """{"code":220,"msg":"用户登录已过期"}""" }

        val result = client(fake).runDaily(mapOf("token" to "t"), only("wuthering")) {}

        assertTrue(result.sessionExpired)
    }

    @Test
    fun `没有绑定对应游戏角色时提示`() {
        val fake = Fake { """{"code":200,"data":[]}""" }

        val result = client(fake).runDaily(mapOf("token" to "t"), only("wuthering")) {}

        assertTrue(!result.success)
        assertEquals("鸣潮 无角色", result.summary)
    }
}
