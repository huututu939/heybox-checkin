package com.heybox.checkin

import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.QrState
import com.heybox.checkin.core.platform.netease.NeteaseClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.heybox.checkin.data.PlatformOptions
import org.junit.Test

/** 网易云：扫码状态机、从 Set-Cookie 取凭据、签到结果映射。 */
class NeteaseClientTest {

    private class Fake(private val handler: (PreparedRequest) -> TransportResponse) : Transport {
        val requests = mutableListOf<PreparedRequest>()

        override fun execute(request: PreparedRequest): String = executeWithHeaders(request).body

        override fun executeWithHeaders(request: PreparedRequest): TransportResponse {
            requests += request
            return handler(request)
        }
    }

    private fun client(fake: Transport) = NeteaseClient(PlatformHttp(fake))

    private fun json(body: String, headers: Map<String, List<String>> = emptyMap()) =
        TransportResponse(body, headers)

    @Test
    fun `二维码内容指向网页登录页`() {
        val fake = Fake { json("""{"code":200,"unikey":"abc-123"}""") }
        val (url, key) = client(fake).generateQr()

        assertEquals("abc-123", key)
        assertEquals("https://music.163.com/login?codekey=abc-123", url)
    }

    @Test
    fun `轮询区分等待与已扫码`() {
        val states = ArrayDeque(listOf("""{"code":801}""", """{"code":802}"""))
        val fake = Fake { json(states.removeFirst()) }
        val client = client(fake)

        assertEquals(QrState.Waiting, client.pollQr("k"))
        assertEquals(QrState.Scanned, client.pollQr("k"))
        assertTrue(fake.requests.first().url.contains("key=k"))
    }

    @Test
    fun `扫码成功从 Set-Cookie 取凭据并读出账号`() {
        val fake = Fake { request ->
            if (request.url.startsWith(NeteaseClient.QR_POLL)) {
                json(
                    """{"code":803}""",
                    mapOf(
                        "set-cookie" to listOf(
                            "NMTID=nm; Path=/, MUSIC_U=token-1; Path=/; Domain=music.163.com; HTTPOnly, __csrf=csrf-1; Path=/",
                        ),
                    ),
                )
            } else {
                json("""{"code":200,"account":{"id":42},"profile":{"nickname":"夜航"}}""")
            }
        }

        val state = client(fake).pollQr("k") as QrState.Success

        assertEquals("token-1", state.auth.cookies["MUSIC_U"])
        assertEquals("csrf-1", state.auth.cookies["__csrf"])
        assertEquals("42", state.auth.accountId)
        assertEquals("夜航", state.auth.displayName)
        assertTrue(fake.requests.last().headers["Cookie"].orEmpty().contains("MUSIC_U=token-1"))
    }

    @Test
    fun `登录成功但没拿到 MUSIC_U 时判失败`() {
        val fake = Fake {
            json("""{"code":803}""", mapOf("set-cookie" to listOf("OTHER=1; Path=/")))
        }

        assertTrue(client(fake).pollQr("k") is QrState.Failed)
    }

    private fun dailyFake(growth: String, yunbei: String) = Fake { request ->
        if (request.url.startsWith(NeteaseClient.YUNBEI_SIGN)) json(yunbei) else json(growth)
    }

    @Test
    fun `签到成功同时拿成长值和云贝`() {
        val fake = dailyFake(
            growth = """{"code":200,"point":2}""",
            yunbei = """{"code":200,"data":{"sign":true,"yunbeiNum":5}}""",
        )

        val result = client(fake).runDaily(mapOf("MUSIC_U" to "t"), PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals(2L, result.rewards["point"])
        assertEquals(5L, result.rewards["yunbei"])
        assertEquals("成长值 +2 · 云贝 +5", result.summary)
        assertEquals("finish", result.tasks["sign"])
        assertEquals("finish", result.tasks["yunbei"])
        assertEquals(2, fake.requests.size)
        // 成长值是网页端 GET；云贝是另一个 POST
        assertTrue(fake.requests[0].url.contains("type=1"))
        assertNull(fake.requests[0].body)
        assertEquals(NeteaseClient.YUNBEI_SIGN, fake.requests[1].url)
    }

    @Test
    fun `云贝今天已经领过时仍算完成`() {
        val fake = dailyFake(
            growth = """{"code":200,"point":2}""",
            yunbei = """{"code":200,"data":{"sign":false}}""",
        )

        val result = client(fake).runDaily(mapOf("MUSIC_U" to "t"), PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals("成长值 +2 · 云贝已领", result.summary)
        assertNull(result.rewards["yunbei"])
        assertEquals("finish", result.tasks["yunbei"])
    }

    @Test
    fun `云贝失败不影响成长值签到`() {
        val fake = dailyFake(
            growth = """{"code":200,"point":2}""",
            yunbei = """{"code":301,"message":"用户未登录"}""",
        )

        val result = client(fake).runDaily(mapOf("MUSIC_U" to "t"), PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals("成长值 +2 · 云贝签到失败", result.summary)
        assertEquals("failed", result.tasks["yunbei"])
    }

    @Test
    fun `功能暂不支持下判失败而不是成功`() {
        val fake = dailyFake(
            growth = """{"code":200,"msg":"功能暂不支持"}""",
            yunbei = """{"code":200,"data":{"sign":true,"yunbeiNum":5}}""",
        )

        val result = client(fake).runDaily(mapOf("MUSIC_U" to "t"), PlatformOptions()) {}

        assertTrue(!result.success)
        assertEquals("签到失败：功能暂不支持", result.summary)
        // 成长值没签上就不必再打云贝接口
        assertEquals(1, fake.requests.size)
    }

    @Test
    fun `重复签到算完成而不是失败`() {
        val fake = dailyFake(
            growth = """{"code":-2,"msg":"重复签到"}""",
            yunbei = """{"code":200,"data":{"sign":true,"yunbeiNum":3}}""",
        )

        val result = client(fake).runDaily(mapOf("MUSIC_U" to "t"), PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals("今天已签 · 云贝 +3", result.summary)
        assertNull(result.rewards["point"])
        assertEquals(3L, result.rewards["yunbei"])
    }

    @Test
    fun `301 标记登录过期`() {
        val fake = dailyFake(
            growth = """{"code":301}""",
            yunbei = """{"code":200,"data":{"sign":true,"yunbeiNum":5}}""",
        )

        val result = client(fake).runDaily(mapOf("MUSIC_U" to "t"), PlatformOptions()) {}

        assertTrue(result.sessionExpired)
        assertEquals("登录已过期，请重新登录", result.summary)
        assertEquals(1, fake.requests.size)
    }

    @Test
    fun `8821 停止轮询并提示换登录方式`() {
        val fake = Fake {
            json("""{"code":8821,"message":"请切换其他登录方式或升级新版本再试"}""")
        }

        val state = client(fake).pollQr("k")

        assertTrue(state is QrState.Blocked)
        assertEquals(
            "网易云拦截了扫码登录：请切换其他登录方式或升级新版本再试",
            (state as QrState.Blocked).message,
        )
    }

    @Test
    fun `登录过期时用长期凭据续期并重跑`() {
        // 网易云轮换 MUSIC_U：不续期就一直拿旧值，次日必然 301
        var growthCalls = 0
        val fake = Fake { request ->
            when {
                request.url.startsWith(NeteaseClient.RENEW) -> json(
                    """{"code":200}""",
                    mapOf("set-cookie" to listOf("MUSIC_U=fresh-token; Path=/")),
                )
                request.url.startsWith(NeteaseClient.YUNBEI_SIGN) ->
                    json("""{"code":200,"data":{"sign":true,"yunbeiNum":5}}""")
                else -> {
                    growthCalls++
                    if (growthCalls == 1) json("""{"code":301,"message":"用户未登录"}""")
                    else json("""{"code":200,"point":2}""")
                }
            }
        }

        val result = client(fake).runDaily(
            mapOf("MUSIC_U" to "old-token", "__csrf" to "csrf-1"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals(2L, result.rewards["point"])
        // 新凭据要带回去：下次不用再拿同一张过期的
        assertEquals("fresh-token", result.refreshedCookies?.get("MUSIC_U"))
    }

    @Test
    fun `续期接口换不到新凭据时仍按过期处理`() {
        val fake = Fake { request ->
            if (request.url.startsWith(NeteaseClient.RENEW)) {
                json("""{"code":200}""", mapOf("set-cookie" to listOf("MUSIC_U=old-token; Path=/")))
            } else {
                json("""{"code":301,"message":"用户未登录"}""")
            }
        }

        val result = client(fake).runDaily(
            mapOf("MUSIC_U" to "old-token", "__csrf" to "csrf-1"),
            PlatformOptions(),
        ) {}

        assertTrue(result.sessionExpired)
        assertEquals("登录已过期，请重新登录", result.summary)
    }

    @Test
    fun `关掉自动续期就不去调续期接口`() {
        val fake = Fake { request ->
            if (request.url.startsWith(NeteaseClient.RENEW)) json("""{"code":200}""")
            else json("""{"code":301,"message":"用户未登录"}""")
        }

        val result = client(fake).runDaily(
            mapOf("MUSIC_U" to "old-token", "__csrf" to "csrf-1"),
            PlatformOptions(autoRenew = false),
        ) {}

        assertTrue(result.sessionExpired)
        assertTrue(fake.requests.none { it.url.startsWith(NeteaseClient.RENEW) })
    }

    @Test
    fun `不是会员就不签黑胶乐签`() {
        val fake = Fake { request ->
            when {
                request.url.startsWith(NeteaseClient.VIP_BASIC) ->
                    json("""{"code":200,"data":{"vipType":0,"latestVipStatus":0}}""")
                else -> json("""{"code":200,"point":2}""")
            }
        }

        val result = client(fake).runDaily(
            mapOf("MUSIC_U" to "t", "__csrf" to "csrf-1"),
            PlatformOptions(vipSign = true),
        ) {}

        assertTrue(result.success)
        assertNull(result.rewards["vip_points"])
        assertTrue(fake.requests.none { it.url.startsWith(NeteaseClient.VIP_SIGN) })
    }

    @Test
    fun `会员签到黑胶乐签记 3 点成长值`() {
        // 第一次查状态是「还没签」，签完再查才是「签过了」
        var stateCalls = 0
        val fake = Fake { request ->
            when {
                request.url.startsWith(NeteaseClient.VIP_BASIC) ->
                    json("""{"code":200,"data":{"vipType":1,"latestVipStatus":1}}""")
                request.url.startsWith(NeteaseClient.VIP_SIGN_STATE) -> {
                    stateCalls++
                    val signed = stateCalls > 1
                    json("""{"code":200,"data":{"signInfoList":[{"today":true,"sign":$signed}]}}""")
                }
                request.url.startsWith(NeteaseClient.VIP_SIGN) -> json("""{"code":200}""")
                request.url.startsWith(NeteaseClient.YUNBEI_SIGN) ->
                    json("""{"code":200,"data":{"sign":true,"yunbeiNum":5}}""")
                else -> json("""{"code":200,"point":2}""")
            }
        }

        val result = client(fake).runDaily(
            mapOf("MUSIC_U" to "t", "__csrf" to "csrf-1"),
            PlatformOptions(vipSign = true),
        ) {}

        assertTrue(result.success)
        assertEquals(3L, result.rewards["vip_points"])
        assertEquals("finish", result.tasks["vip"])
    }

    @Test
    fun `从 Set-Cookie 的 Max-Age 读出凭据有效期`() {
        // 掉登录之前能提前几天提醒用户，取决于能不能读到这个头
        val fake = Fake { request ->
            if (request.url.startsWith(NeteaseClient.YUNBEI_SIGN)) {
                json("""{"code":200,"data":{"sign":true,"yunbeiNum":5}}""")
            } else {
                json(
                    """{"code":200,"point":2}""",
                    mapOf(
                        "set-cookie" to listOf(
                            "MUSIC_U=token-1; Path=/; Max-Age=1296000; HttpOnly",
                        ),
                    ),
                )
            }
        }

        val before = System.currentTimeMillis()
        val result = client(fake).runDaily(mapOf("MUSIC_U" to "t"), PlatformOptions()) {}

        val expiresAt = result.expiresAt
        assertTrue(expiresAt != null)
        // 15 天后，误差留给执行耗时
        assertTrue(expiresAt!! >= before + 1296000L * 1000)
        assertTrue(expiresAt <= System.currentTimeMillis() + 1296000L * 1000)
    }

    @Test
    fun `没有有效期信息时就不报有效期`() {
        val fake = dailyFake(
            growth = """{"code":200,"point":2}""",
            yunbei = """{"code":200,"data":{"sign":true,"yunbeiNum":5}}""",
        )

        val result = client(fake).runDaily(mapOf("MUSIC_U" to "t"), PlatformOptions()) {}

        assertNull(result.expiresAt)
    }
}
