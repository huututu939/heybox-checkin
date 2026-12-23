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
import java.io.IOException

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

    private val vipCookies = mapOf("MUSIC_U" to "t", "__csrf" to "csrf-1")

    /** 会员状态：在 data.userLevel 下面，不在 data 下面。 */
    private fun vipBasic(
        growthPoint: Long = 11379L,
        vipType: Int = 100,
        latestVipStatus: Int = 1,
        maxLevel: Boolean = false,
    ) = """{"code":200,"message":"success","data":{"userLevel":{"userId":"1","level":5,
        |"growthPoint":$growthPoint,"levelName":"黑胶·伍","vipType":$vipType,"latestVipType":100,
        |"latestVipStatus":$latestVipStatus,"normal":true,"maxLevel":$maxLevel
        |},"levelCard":{}}}""".trimMargin()

    /**
     * 乐签卡片：signInfoList 里 today 那一项的 sign 就是今天签没签。
     * [markToday] 关掉就是未登录时见过的那种卡片：不标 today，只有日期文字。
     */
    private fun vipCard(signed: Boolean, markToday: Boolean = true): String {
        val day = java.time.LocalDate.now().dayOfMonth
        return """{"code":200,"data":{"text":"12月黑胶乐签","subText":"再打卡4天得3天高清臻音","redPrize":false,
            |"redDay":true,"btnText":"查看乐签","bgTexture":"","signInfoList":[
            |{"dayText":"17日","sign":true,"songCoverUrl":null,"signTime":1797500000000,"today":false},
            |{"dayText":"${day}日","sign":$signed,"songCoverUrl":null,"signTime":0,"today":$markToday}]},"message":""}
        """.trimMargin().trim()
    }

    /**
     * 黑胶乐签的假服务端。
     *
     * 几条接口的返回形状照真机日志和开源实现的抓包整理，ID 都是假的——
     * 上一版假数据把会员状态少包了一层，测试全绿、真机上永远不跑。
     * [basic] 和 [state] 按第几次调用来给，其余固定。
     */
    private fun vipFake(
        growth: String = """{"code":200,"point":2}""",
        yunbei: String = """{"code":200,"data":{"sign":true,"yunbeiNum":5}}""",
        basic: (call: Int) -> String = { vipBasic() },
        state: (call: Int) -> String = { vipCard(signed = it > 1) },
        sign: () -> String = { """{"code":200,"data":true,"message":""}""" },
        detail: () -> String = { """{"code":200,"data":{"monthCheckInTotalDay":3},"message":""}""" },
        claim: () -> String = { """{"code":200,"data":{"result":true},"message":""}""" },
    ): Fake {
        var basicCalls = 0
        var stateCalls = 0
        return Fake { request ->
            val path = request.url.substringAfter("/weapi/", "")
            when {
                path == NeteaseClient.VIP_BASIC -> json(basic(++basicCalls))
                path == NeteaseClient.VIP_SIGN_STATE -> json(state(++stateCalls))
                path == NeteaseClient.VIP_SIGN -> json(sign())
                path == NeteaseClient.VIP_CHECKIN_DETAIL -> json(detail())
                path == NeteaseClient.VIP_REWARD_ALL -> json(claim())
                request.url.startsWith(NeteaseClient.YUNBEI_SIGN) -> json(yunbei)
                else -> json(growth)
            }
        }
    }

    /** 这次执行打过的 weapi 路径，按先后。 */
    private fun weapiCalls(fake: Fake): List<String> =
        fake.requests.map { it.url.substringAfter("/weapi/", "") }.filter { it.isNotEmpty() }

    @Test
    fun `当日详情带今天的时间、类型 1 和 csrf`() {
        // 请求体是加密的，没法从发出去的请求里读回来，只能验拼出来的这一份
        assertEquals(
            """{"signDayTime":"1797500000000","type":"1","csrf_token":"a\"b"}""",
            NeteaseClient.checkinDetailPayload(1797500000000L, """a"b"""),
        )
    }

    @Test
    fun `不是会员也能签黑胶乐签但不领成长值`() {
        // 会员身份只决定能不能领成长值；乐签本身非会员也能签（参考实现同日历，只把领奖留给会员）
        val fake = vipFake(basic = { vipBasic(vipType = -2, latestVipStatus = 0) })

        val result = client(fake).runDaily(vipCookies, PlatformOptions(vipSign = true)) {}

        assertTrue(result.success)
        assertEquals("finish", result.tasks["vip"])
        assertNull(result.rewards["vip_points"])
        assertEquals("成长值 +2 · 云贝 +5 · 黑胶乐签已签", result.summary)
        assertEquals(
            listOf(
                NeteaseClient.VIP_BASIC,
                NeteaseClient.VIP_SIGN_STATE,
                NeteaseClient.VIP_SIGN,
                NeteaseClient.VIP_CHECKIN_DETAIL,
                NeteaseClient.VIP_SIGN_STATE,
            ),
            weapiCalls(fake),
        )
        assertTrue(fake.requests.none { it.url.contains(NeteaseClient.VIP_REWARD_ALL) })
    }

    @Test
    fun `会员状态没有 userLevel 时仍能签乐签`() {
        // 有些账号 / 接口版本不回 userLevel；它只影响领成长值，不该把乐签本身挡住
        val fake = vipFake(basic = { """{"code":200,"message":"success","data":{}}""" })

        val result = client(fake).runDaily(vipCookies, PlatformOptions(vipSign = true)) {}

        assertTrue(result.success)
        assertEquals("finish", result.tasks["vip"])
        assertEquals("成长值 +2 · 云贝 +5 · 黑胶乐签已签", result.summary)
        assertNull(result.rewards["vip_points"])
        assertTrue(fake.requests.none { it.url.contains(NeteaseClient.VIP_REWARD_ALL) })
    }

    @Test
    fun `会员状态查询失败时任务状态记为失败而不是待执行`() {
        val fake = vipFake(basic = { """{"code":500,"message":"系统繁忙"}""" })

        val result = client(fake).runDaily(vipCookies, PlatformOptions(vipSign = true)) {}

        assertTrue(result.success)
        assertEquals("failed", result.tasks["vip"])
        assertTrue(result.summary.contains("黑胶签到失败"))
        assertEquals(listOf(NeteaseClient.VIP_BASIC), weapiCalls(fake))
    }

    @Test
    fun `非会员今天已经签过乐签就记为今日已签`() {
        val fake = vipFake(
            basic = { vipBasic(vipType = -2, latestVipStatus = 0) },
            state = { vipCard(signed = true) },
        )

        val result = client(fake).runDaily(vipCookies, PlatformOptions(vipSign = true)) {}

        assertTrue(result.success)
        assertEquals("finish", result.tasks["vip"])
        assertNull(result.rewards["vip_points"])
        assertEquals("成长值 +2 · 云贝 +5 · 黑胶今日已签", result.summary)
        assertEquals(listOf(NeteaseClient.VIP_BASIC, NeteaseClient.VIP_SIGN_STATE), weapiCalls(fake))
    }

    @Test
    fun `会员第一次签走完整流程并记下到账的成长值`() {
        var basicCalls = 0
        val fake = vipFake(
            // 领取之后再查一次会员状态：成长值多了 3
            basic = { vipBasic(growthPoint = if (++basicCalls == 1) 11379L else 11382L) },
        )

        val result = client(fake).runDaily(vipCookies, PlatformOptions(vipSign = true)) {}

        assertTrue(result.success)
        assertEquals(3L, result.rewards["vip_points"])
        assertEquals("finish", result.tasks["vip"])
        assertEquals("成长值 +2 · 云贝 +5 · 黑胶 +3", result.summary)
        assertEquals(
            listOf(
                NeteaseClient.VIP_BASIC,
                NeteaseClient.VIP_SIGN_STATE,
                NeteaseClient.VIP_SIGN,
                NeteaseClient.VIP_CHECKIN_DETAIL,
                NeteaseClient.VIP_SIGN_STATE,
                NeteaseClient.VIP_REWARD_ALL,
                NeteaseClient.VIP_BASIC,
            ),
            weapiCalls(fake),
        )
        // 每一步都是加密表单，也都带着凭据
        fake.requests.filter { "/weapi/" in it.url }.forEach { request ->
            assertTrue(request.body.orEmpty().contains("params="))
            assertTrue(request.headers["Cookie"].orEmpty().contains("MUSIC_U=t"))
        }
    }

    @Test
    fun `今天已经签过乐签就不再签也不再领`() {
        val fake = vipFake(
            growth = """{"code":-2,"msg":"重复签到"}""",
            yunbei = """{"code":200,"data":{"sign":false}}""",
            state = { vipCard(signed = true) },
        )

        val result = client(fake).runDaily(vipCookies, PlatformOptions(vipSign = true)) {}

        assertTrue(result.success)
        assertEquals("finish", result.tasks["vip"])
        assertNull(result.rewards["vip_points"])
        assertEquals("今天已签 · 云贝已领 · 黑胶今日已签", result.summary)
        assertEquals(listOf(NeteaseClient.VIP_BASIC, NeteaseClient.VIP_SIGN_STATE), weapiCalls(fake))
    }

    @Test
    fun `签到接口说成了但回查没签上就不算成功`() {
        // 光看签到接口的返回不可靠：它回了 data=true，状态卡片却还是没签
        val fake = vipFake(state = { vipCard(signed = false) })

        val result = client(fake).runDaily(vipCookies, PlatformOptions(vipSign = true)) {}

        assertTrue(result.success)
        assertEquals("executed", result.tasks["vip"])
        assertEquals("成长值 +2 · 云贝 +5 · 黑胶签到失败", result.summary)
        assertNull(result.rewards["vip_points"])
        // 没签上就不去领
        assertTrue(fake.requests.none { it.url.contains(NeteaseClient.VIP_REWARD_ALL) })
    }

    @Test
    fun `签到接口回今日已乐签且状态确认签过就算已完成`() {
        // 预查被服务端缓存坑了，回查才是真的
        val fake = vipFake(sign = { """{"code":200,"data":false,"message":"今日已乐签"}""" })

        val result = client(fake).runDaily(vipCookies, PlatformOptions(vipSign = true)) {}

        assertTrue(result.success)
        assertEquals("finish", result.tasks["vip"])
        assertEquals("成长值 +2 · 云贝 +5 · 黑胶今日已签", result.summary)
        // 不是这次签的：不拉详情，也不领
        assertTrue(fake.requests.none { it.url.contains(NeteaseClient.VIP_CHECKIN_DETAIL) })
        assertTrue(fake.requests.none { it.url.contains(NeteaseClient.VIP_REWARD_ALL) })
    }

    @Test
    fun `领取成长值失败不影响乐签结果`() {
        val fake = vipFake(claim = { throw IOException("boom") })

        val result = client(fake).runDaily(vipCookies, PlatformOptions(vipSign = true)) {}

        assertTrue(result.success)
        assertEquals("finish", result.tasks["vip"])
        assertNull(result.rewards["vip_points"])
        assertEquals("成长值 +2 · 云贝 +5 · 黑胶乐签已签", result.summary)
    }

    @Test
    fun `一键领取连别的任务一起领了就按实际到账记`() {
        var basicCalls = 0
        val fake = vipFake(
            basic = { vipBasic(growthPoint = if (++basicCalls == 1) 11379L else 11392L) },
        )

        val result = client(fake).runDaily(vipCookies, PlatformOptions(vipSign = true)) {}

        assertEquals(13L, result.rewards["vip_points"])
        assertEquals("成长值 +2 · 云贝 +5 · 黑胶 +13", result.summary)
    }

    @Test
    fun `满级会员只签不领`() {
        val fake = vipFake(basic = { vipBasic(maxLevel = true) })

        val result = client(fake).runDaily(vipCookies, PlatformOptions(vipSign = true)) {}

        assertEquals("finish", result.tasks["vip"])
        assertNull(result.rewards["vip_points"])
        assertEquals("成长值 +2 · 云贝 +5 · 黑胶乐签已签", result.summary)
        assertTrue(fake.requests.none { it.url.contains(NeteaseClient.VIP_REWARD_ALL) })
    }

    @Test
    fun `卡片没标 today 时按日期文字认今天`() {
        // 未登录时的卡片就是这样：一项都不标 today，只有「19日」这种日期文字
        val fake = vipFake(state = { vipCard(signed = true, markToday = false) })

        val result = client(fake).runDaily(vipCookies, PlatformOptions(vipSign = true)) {}

        assertEquals("finish", result.tasks["vip"])
        assertEquals("成长值 +2 · 云贝 +5 · 黑胶今日已签", result.summary)
        assertEquals(listOf(NeteaseClient.VIP_BASIC, NeteaseClient.VIP_SIGN_STATE), weapiCalls(fake))
    }

    @Test
    fun `卡片里认不出今天就不当成已签`() {
        // 查不到状态不能当「签过了」：那会从此一天都不再签
        val fake = vipFake(state = { """{"code":200,"data":{"signInfoList":[]},"message":""}""" })

        val result = client(fake).runDaily(vipCookies, PlatformOptions(vipSign = true)) {}

        assertTrue(fake.requests.any { it.url.contains(NeteaseClient.VIP_SIGN) })
        // 回查也认不出来：只能记成「签了没确认」，不能记成功
        assertEquals("executed", result.tasks["vip"])
        assertEquals("成长值 +2 · 云贝 +5 · 黑胶签到失败", result.summary)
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
