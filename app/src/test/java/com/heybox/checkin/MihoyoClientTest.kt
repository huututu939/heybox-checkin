package com.heybox.checkin

import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.QrState
import com.heybox.checkin.core.platform.mihoyo.MihoyoClient
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun `崩坏3 走 bh3 的 luna 签到`() {
        val fake = Fake { request ->
            when {
                request.url.contains("getUserGameRolesByCookie") -> json(
                    """{"retcode":0,"data":{"list":[{"game_biz":"bh3_cn","game_uid":"100000003","region":"cn_gf01","nickname":"舰长"}]}}""",
                )
                request.url.contains("/luna/bh3/info") ->
                    json("""{"retcode":0,"data":{"is_sign":false}}""")
                request.url.contains("/luna/bh3/sign") -> json("""{"retcode":0}""")
                else -> json("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("ltoken" to "lt", "ltuid" to "aid"),
            PlatformOptions(games = setOf("bh3")),
        ) {}

        assertTrue(result.success)
        assertEquals("崩坏3 1/1", result.summary)
        assertEquals("finish", result.tasks["bh3"])
        val sign = fake.requests.first { it.url.contains("/luna/bh3/sign") }
        assertTrue(sign.url.contains("act_id=e202306201626331"))
        assertEquals("bh3", sign.headers["x-rpc-signgame"])
    }

    @Test
    fun `星布谷地 走 hyg 的 luna 签到`() {
        val fake = Fake { request ->
            when {
                request.url.contains("getUserGameRolesByCookie") -> json(
                    """{"retcode":0,"data":{"list":[{"game_biz":"hyg_cn","game_uid":"100000004","region":"cn_gf01","nickname":"种星人"}]}}""",
                )
                request.url.contains("/luna/hyg/info") ->
                    json("""{"retcode":0,"data":{"is_sign":false}}""")
                request.url.contains("/luna/hyg/sign") -> json("""{"retcode":0}""")
                else -> json("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("ltoken" to "lt", "ltuid" to "aid"),
            PlatformOptions(games = setOf("hyg")),
        ) {}

        assertTrue(result.success)
        assertEquals("星布谷地 1/1", result.summary)
        assertEquals("finish", result.tasks["hyg"])
        val sign = fake.requests.first { it.url.contains("/luna/hyg/sign") }
        // 新接口把参数放在 body：act_id / region / uid，URL 上不再带 query
        val body = JSONObject(sign.body.orEmpty())
        assertEquals("e202611241658231", body.getString("act_id"))
        assertEquals("100000004", body.getString("uid"))
        assertEquals("cn_gf01", body.getString("region"))
        assertFalse("参数走 body 时 URL 不该再带 query", sign.url.contains("act_id="))
        assertEquals("hyg", sign.headers["x-rpc-signgame"])
    }

    @Test
    fun `绝区零 走 zzz 的 luna 签到（参数同样放在 body）`() {
        val fake = Fake { request ->
            when {
                request.url.contains("getUserGameRolesByCookie") -> json(
                    """{"retcode":0,"data":{"list":[{"game_biz":"nap_cn","game_uid":"100000005","region":"prod_gf_cn","nickname":"绳匠"}]}}""",
                )
                request.url.contains("/luna/zzz/info") ->
                    json("""{"retcode":0,"data":{"is_sign":false}}""")
                request.url.contains("/luna/zzz/sign") -> json("""{"retcode":0}""")
                else -> json("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("ltoken" to "lt", "ltuid" to "aid"),
            PlatformOptions(games = setOf("zzz")),
        ) {}

        assertTrue(result.success)
        assertEquals("绝区零 1/1", result.summary)
        val sign = fake.requests.first { it.url.contains("/luna/zzz/sign") }
        // 绝区零的活动接口在独立的 nap 集群上
        assertTrue(sign.url.startsWith("https://act-nap-api.mihoyo.com"))
        assertEquals("e202406242138391", JSONObject(sign.body.orEmpty()).getString("act_id"))
        assertEquals("zzz", sign.headers["x-rpc-signgame"])
    }

    @Test
    fun `社区打卡成功带 X6 DS 和 stoken Cookie`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("/apihub/app/api/signIn") ->
                    json("""{"retcode":0,"message":"OK","data":{"points":30}}""")
                else -> json("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("ltoken" to "lt", "ltuid" to "42", "stoken" to "st-1", "mid" to "mid-1"),
            PlatformOptions(games = emptySet(), bbsSign = true),
        ) {}

        assertTrue(result.success)
        assertEquals("社区打卡 成功（米游币 +30）", result.summary)
        assertEquals("finish", result.tasks["bbs"])
        assertEquals(1L, result.rewards["bbs"])
        assertEquals(30L, result.rewards["bbs_points"])
        val sign = fake.requests.single { it.url.endsWith("/apihub/app/api/signIn") }
        assertEquals("https://bbs-api.miyoushe.com/apihub/app/api/signIn", sign.url)
        assertEquals("""{"gids":"2"}""", sign.body)
        assertTrue(Regex("""^\d+,\d{6},[0-9a-f]{32}$""").matches(sign.headers["DS"].orEmpty()))
        val cookie = sign.headers["Cookie"].orEmpty()
        assertTrue(cookie.contains("stuid=42"))
        assertTrue(cookie.contains("stoken=st-1"))
        assertTrue(cookie.contains("mid=mid-1"))
        assertTrue(sign.headers["x-rpc-signgame"] == null)
    }

    @Test
    fun `社区打卡的两个已签返回码`() {
        listOf(-5003, 1008).forEach { code ->
            val fake = Fake { json("""{"retcode":$code,"message":"已签到"}""") }
            val result = client(fake).runDaily(
                mapOf("ltoken" to "lt", "ltuid" to "42", "stoken" to "st-1", "mid" to "mid-1"),
                PlatformOptions(games = emptySet(), bbsSign = true),
            ) {}
            assertTrue("retcode=$code", result.success)
            assertEquals("社区打卡 今日已打卡", result.summary)
        }
    }

    @Test
    fun `社区打卡人机验证归类为 captcha`() {
        val fake = Fake { json("""{"retcode":1034,"message":"需要验证"}""") }

        val outcome = client(fake).communitySignIn(
            mapOf("ltuid" to "42", "stoken" to "st-1", "mid" to "mid-1"),
        )

        val failed = outcome as MihoyoClient.BbsOutcome.Failed
        assertEquals(FailureKind.CAPTCHA, failed.kind)
        assertTrue(failed.message.contains("人机验证"))
    }

    @Test
    fun `stoken 失效不会把整个米游社账号标成过期`() {
        val fake = Fake { json("""{"retcode":-100,"message":"登录过期"}""") }

        val result = client(fake).runDaily(
            mapOf("ltoken" to "lt", "ltuid" to "42", "stoken" to "st-1", "mid" to "mid-1"),
            PlatformOptions(games = emptySet(), bbsSign = true),
        ) {}

        assertTrue(!result.success)
        assertTrue(!result.sessionExpired)
        assertEquals(FailureKind.SESSION, result.errorKind)
        assertTrue(result.summary.contains("社区凭据失效"))
    }

    @Test
    fun `没有 stoken 时社区打卡提示扫码`() {
        val fake = Fake { json("{}") }

        val result = client(fake).runDaily(
            mapOf("ltoken" to "lt", "ltuid" to "42"),
            PlatformOptions(games = emptySet(), bbsSign = true),
        ) {}

        assertTrue(!result.success)
        assertTrue(result.summary.contains("需扫码补全"))
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `游戏成功但缺 stoken 时社区任务显示待扫码`() {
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
            mapOf("ltoken" to "lt", "ltuid" to "42"),
            PlatformOptions(games = setOf("genshin"), bbsSign = true),
        ) {}

        assertTrue(result.success)
        assertEquals("waiting", result.tasks["bbs"])
        assertTrue(result.summary.contains("社区打卡 需扫码补全"))
    }

    @Test
    fun `游戏成功但社区打卡失败仍算整体完成`() {
        val fake = Fake { request ->
            when {
                request.url.contains("getUserGameRolesByCookie") -> json(
                    """{"retcode":0,"data":{"list":[{"game_biz":"hk4e_cn","game_uid":"100000001","region":"cn_gf01","nickname":"旅行者"}]}}""",
                )
                request.url.contains("/luna/hk4e/info") ->
                    json("""{"retcode":0,"data":{"is_sign":false}}""")
                request.url.contains("/luna/hk4e/sign") -> json("""{"retcode":0}""")
                request.url.endsWith("/apihub/app/api/signIn") ->
                    json("""{"retcode":1034,"message":"需要验证"}""")
                else -> json("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("ltoken" to "lt", "ltuid" to "42", "stoken" to "st-1", "mid" to "mid-1"),
            PlatformOptions(games = setOf("genshin"), bbsSign = true),
        ) {}

        assertTrue(result.success)
        assertEquals("原神 1/1 · 社区打卡 失败：需要人机验证，去米游社 App 手动打卡一次", result.summary)
        assertEquals("finish", result.tasks["genshin"])
        assertEquals("executed", result.tasks["bbs"])
    }

    @Test
    fun `login_ticket 能换出 stoken`() {
        val fake = Fake { request ->
            when {
                request.url.contains("getMultiTokenByLoginTicket") -> json(
                    """{"retcode":0,"data":{"list":[{"name":"ltoken","token":"lt-2"},{"name":"stoken","token":"st-2"}]}}""",
                )
                else -> json("{}")
            }
        }

        val added = client(fake).exchangeStokenByLoginTicket(
            mapOf("login_ticket" to "ticket-1", "ltuid" to "42", "mid" to "mid-1"),
        )

        assertEquals("st-2", added?.get("stoken"))
        assertEquals("st-2", added?.get("stoken_v2"))
        assertEquals("mid-1", added?.get("mid"))
        val request = fake.requests.single()
        assertTrue(request.url.contains("token_types=3"))
        assertTrue(request.url.contains("login_ticket=ticket-1"))
    }

    @Test
    fun `没有 login_ticket 时不去换 stoken`() {
        val fake = Fake { json("{}") }

        val added = client(fake).exchangeStokenByLoginTicket(mapOf("ltuid" to "42"))

        assertTrue(added == null)
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `扫码补全只拿 stoken 不要求 ltoken`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("queryQRLoginStatus") -> json(
                    """{"retcode":0,"data":{"status":"Confirmed","tokens":[{"token_type":1,"token":"st-1"}],"user_info":{"mid":"mid-1","aid":"aid-1","nickname":"旅行者"}}}""",
                )
                else -> json("{}")
            }
        }

        val state = client(fake).pollQrForStoken("t") as QrState.Success

        assertEquals("st-1", state.auth.cookies["stoken"])
        assertEquals("mid-1", state.auth.cookies["mid"])
        assertEquals("aid-1", state.auth.accountId)
        assertTrue(state.auth.cookies["ltoken"] == null)
        assertEquals(1, fake.requests.size)
    }

    @Test
    fun `一款游戏断网、另一款签上时标出断网漏项`() {
        val fake = Fake { request ->
            when {
                request.url.contains("game_biz=hk4e_cn") -> json(
                    """{"retcode":0,"data":{"list":[{"game_biz":"hk4e_cn","game_uid":"100000001","region":"cn_gf01","nickname":"旅行者"}]}}""",
                )
                request.url.contains("game_biz=hkrpg_cn") -> throw java.io.IOException("连接被重置")
                request.url.contains("/luna/hk4e/info") ->
                    json("""{"retcode":0,"data":{"is_sign":false}}""")
                request.url.contains("/luna/hk4e/sign") -> json("""{"retcode":0}""")
                else -> json("""{"retcode":0,"data":{}}""")
            }
        }

        val result = client(fake).runDaily(
            mapOf("ltoken" to "lt", "ltuid" to "aid"),
            PlatformOptions(games = setOf("genshin", "hkrpg")),
        ) {}

        // 原神签上了，整次算成功；崩铁被断网打断，要标出来让调用方补跑
        assertTrue(result.success)
        assertTrue(result.networkIncomplete)
        assertEquals("failed", result.tasks["hkrpg"])
        assertTrue(result.summary, result.summary.contains("崩铁 失败"))
    }

    @Test
    fun `接口报错导致的部分失败不标断网漏项`() {
        val fake = Fake { request ->
            when {
                request.url.contains("game_biz=hk4e_cn") -> json(
                    """{"retcode":0,"data":{"list":[{"game_biz":"hk4e_cn","game_uid":"100000001","region":"cn_gf01","nickname":"旅行者"}]}}""",
                )
                request.url.contains("game_biz=hkrpg_cn") ->
                    json("""{"retcode":-1,"message":"活动太火爆了，请稍后再试"}""")
                request.url.contains("/luna/hk4e/info") ->
                    json("""{"retcode":0,"data":{"is_sign":false}}""")
                request.url.contains("/luna/hk4e/sign") -> json("""{"retcode":0}""")
                else -> json("""{"retcode":0,"data":{}}""")
            }
        }

        val result = client(fake).runDaily(
            mapOf("ltoken" to "lt", "ltuid" to "aid"),
            PlatformOptions(games = setOf("genshin", "hkrpg")),
        ) {}

        // 接口报错重试也没用，不能排补跑，免得打成高频
        assertTrue(result.summary, result.success)
        assertTrue(!result.networkIncomplete)
    }

    @Test
    fun `全部游戏都被断网打断时整次判失败`() {
        val fake = Fake { request ->
            if (request.url.contains("getUserGameRolesByCookie")) {
                throw java.io.IOException("域名解析失败")
            }
            json("{}")
        }

        val result = client(fake).runDaily(
            mapOf("ltoken" to "lt", "ltuid" to "aid"),
            PlatformOptions(games = setOf("genshin")),
        ) {}

        // 一款都没签上：走整次失败的常规重试，不用再标断网漏项
        assertTrue(!result.success)
        assertEquals(FailureKind.NETWORK, result.errorKind)
        assertTrue(!result.networkIncomplete)
    }
}
