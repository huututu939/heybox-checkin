package com.heybox.checkin

import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.QrState
import com.heybox.checkin.core.platform.mihoyo.MihoyoClient
import com.heybox.checkin.data.PlatformOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 米游社：扫码状态机、stoken 换 ltoken、按角色签到。 */
class MihoyoClientTest {

    private class Fake(private val handler: (PreparedRequest) -> String) : Transport {
        val requests = mutableListOf<PreparedRequest>()

        override fun execute(request: PreparedRequest): String {
            requests += request
            return handler(request)
        }

        override fun executeWithHeaders(request: PreparedRequest): TransportResponse =
            TransportResponse(execute(request))
    }

    private fun client(fake: Transport) = MihoyoClient(PlatformHttp(fake), deviceId = "device-1", sleep = {})

    private fun json(body: String) = body

    @Test
    fun `二维码生成返回内容和 ticket`() {
        val fake = Fake {
            json("""{"retcode":0,"data":{"url":"https://qr.example/abc?token_types=1","ticket":"t-1"}}""")
        }

        val (url, key) = client(fake).generateQr()

        assertEquals("https://qr.example/abc?token_types=1", url)
        assertEquals("t-1", key)
        assertEquals("bll8iq97cem8", fake.requests.single().headers["x-rpc-app_id"])
    }

    @Test
    fun `扫码一次返回 stoken 和 ltoken 时不再换证`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("queryQRLoginStatus") -> json(
                    """{"retcode":0,"data":{"status":"Confirmed","tokens":[{"token_type":1,"token":"st-1"},{"token_type":2,"token":"lt-1"}],"user_info":{"mid":"mid-1","aid":"aid-1"}}}""",
                )
                else -> json("{}")
            }
        }

        val state = client(fake).pollQr("t") as QrState.Success

        assertEquals("lt-1", state.auth.cookies["ltoken"])
        assertEquals("st-1", state.auth.cookies["stoken"])
        assertEquals(1, fake.requests.size)
    }

    @Test
    fun `轮询区分等待和已扫码`() {
        val states = ArrayDeque(
            listOf(
                """{"retcode":0,"data":{"status":"Init"}}""",
                """{"retcode":0,"data":{"status":"Scanned"}}""",
            ),
        )
        val fake = Fake { json(states.removeFirst()) }
        val client = client(fake)

        assertEquals(QrState.Waiting, client.pollQr("t"))
        assertEquals(QrState.Scanned, client.pollQr("t"))
    }

    @Test
    fun `扫码确认后用 stoken 换 ltoken`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("queryQRLoginStatus") -> json(
                    """{"retcode":0,"data":{"status":"Confirmed","tokens":[{"token_type":1,"token":"st-1"}],"user_info":{"mid":"mid-1","aid":"aid-1"}}}""",
                )
                request.url.contains("getCookieAccountInfoBySToken") ->
                    json("""{"retcode":0,"data":{"cookie_token":"ct-1"}}""")
                request.url.contains("getLTokenBySToken") ->
                    json("""{"retcode":0,"data":{"ltoken":"lt-1"}}""")
                else -> json("{}")
            }
        }

        val state = client(fake).pollQr("t") as QrState.Success

        assertEquals("aid-1", state.auth.accountId)
        assertEquals("st-1", state.auth.cookies["stoken"])
        assertEquals("lt-1", state.auth.cookies["ltoken"])
        assertEquals("aid-1", state.auth.cookies["ltuid"])
        assertEquals("mid-1", state.auth.cookies["ltmid_v2"])
        val exchange = fake.requests.first { it.url.contains("getLTokenBySToken") }
        assertEquals("1", exchange.headers["x-rpc-client_type"])
        assertEquals("bbs_cn", exchange.headers["x-rpc-game_biz"])
    }

    @Test
    fun `二维码过期`() {
        val fake = Fake { json("""{"retcode":-106,"message":"expired"}""") }

        assertEquals(QrState.Expired, client(fake).pollQr("t"))
    }

    @Test
    fun `未签到角色会提交签到并带 DS`() {
        val fake = Fake { request ->
            when {
                request.url.contains("getUserGameRolesByCookie") -> json(
                    """{"retcode":0,"data":{"list":[{"game_biz":"hk4e_cn","game_uid":"100000001","region":"cn_gf01","nickname":"旅行者"}]}}""",
                )
                request.url.contains("/luna/hk4e/info") ->
                    json("""{"retcode":0,"data":{"is_sign":false}}""")
                request.url.contains("/luna/hk4e/sign") -> json("""{"retcode":0}""")
                else -> json("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("ltoken" to "lt", "ltuid" to "aid"),
            PlatformOptions(games = setOf("genshin")),
        ) {}

        assertTrue(result.success)
        assertEquals("原神 1/1", result.summary)
        assertEquals("finish", result.tasks["genshin"])
        assertEquals(1L, result.rewards["signed"])
        assertEquals(1L, result.rewards["roles"])
        val sign = fake.requests.first { it.url.contains("/luna/hk4e/sign") }
        val ds = sign.headers["DS"].orEmpty()
        assertTrue(ds, Regex("""^\d+,\d{6},[0-9a-f]{32}$""").matches(ds))
        assertTrue(sign.url.contains("act_id=e202311201442471"))
    }

    @Test
    fun `已签到的角色不再发签到请求`() {
        val fake = Fake { request ->
            when {
                request.url.contains("getUserGameRolesByCookie") -> json(
                    """{"retcode":0,"data":{"list":[{"game_biz":"hk4e_cn","game_uid":"100000001","region":"cn_gf01","nickname":"旅行者"}]}}""",
                )
                request.url.contains("/luna/hk4e/info") ->
                    json("""{"retcode":0,"data":{"is_sign":true}}""")
                else -> json("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("ltoken" to "lt", "ltuid" to "aid"),
            PlatformOptions(games = setOf("genshin")),
        ) {}

        assertTrue(result.success)
        assertEquals("finish", result.tasks["genshin"])
        assertTrue(fake.requests.none { it.url.contains("/luna/hk4e/sign") })
    }

    @Test
    fun `没有绑定角色时给出可照做的失败`() {
        val fake = Fake { json("""{"retcode":0,"data":{"list":[]}}""") }

        val result = client(fake).runDaily(
            mapOf("ltoken" to "lt", "ltuid" to "aid"),
            PlatformOptions(games = setOf("genshin")),
        ) {}

        assertTrue(!result.success)
        assertEquals("没有找到绑定角色，先在米游社绑定游戏角色", result.summary)
    }

    @Test
    fun `绑定接口返回 10001 时标记登录过期`() {
        val fake = Fake { json("""{"retcode":10001,"message":"登录失效"}""") }

        val result = client(fake).runDaily(
            mapOf("ltoken" to "lt", "ltuid" to "aid"),
            PlatformOptions(games = setOf("genshin")),
        ) {}

        assertTrue(result.sessionExpired)
    }
}
