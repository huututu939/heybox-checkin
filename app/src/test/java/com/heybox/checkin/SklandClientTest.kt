package com.heybox.checkin

import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.QrState
import com.heybox.checkin.core.platform.skland.SklandClient
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 森空岛：扫码换 cred、HMAC 签名、方舟/终末地签到。 */
class SklandClientTest {

    private class Fake(private val handler: (PreparedRequest) -> String) : Transport {
        val requests = mutableListOf<PreparedRequest>()

        override fun execute(request: PreparedRequest): String {
            requests += request
            return handler(request)
        }

        override fun executeWithHeaders(request: PreparedRequest): TransportResponse =
            TransportResponse(execute(request))
    }

    private fun client(fake: Transport) = SklandClient(PlatformHttp(fake), deviceId = "device-1", sleep = {})

    private fun json(body: String) = body

    private val arknightsBinding = """
        {"code":0,"data":{"list":[{"appCode":"arknights","bindingList":[
          {"uid":"u1","channelMasterId":"1","channelName":"官服","nickName":"博士"}
        ]}]}}
    """.trimIndent()

    @Test
    fun `二维码生成返回 scanUrl 和 scanId`() {
        val fake = Fake {
            json("""{"status":0,"data":{"scanId":"scan-1","scanUrl":"https://skland.example/qr"}}""")
        }

        val (url, key) = client(fake).generateQr()

        assertEquals("https://skland.example/qr", url)
        assertEquals("scan-1", key)
        assertEquals("device-1", fake.requests.single().headers["dId"])
    }

    @Test
    fun `轮询区分未扫码和已扫码`() {
        val replies = ArrayDeque(
            listOf(
                """{"status":1,"msg":"未扫码"}""",
                """{"status":1,"msg":"已扫码，待确认"}""",
            ),
        )
        val fake = Fake { json(replies.removeFirst()) }
        val client = client(fake)

        assertEquals(QrState.Waiting, client.pollQr("scan-1"))
        assertEquals(QrState.Scanned, client.pollQr("scan-1"))
    }

    @Test
    fun `二维码失效`() {
        val fake = Fake { json("""{"status":1,"msg":"二维码已失效"}""") }

        assertEquals(QrState.Expired, client(fake).pollQr("scan-1"))
    }

    @Test
    fun `扫码确认后换出 cred 和 token`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("scan_status?scanId=scan-1") ->
                    json("""{"status":0,"data":{"scanCode":"sc-1"}}""")
                request.url.endsWith("token_by_scan_code") ->
                    json("""{"status":0,"data":{"token":"oauth-1"}}""")
                request.url.endsWith("oauth2/v2/grant") ->
                    json("""{"status":0,"data":{"code":"grant-1"}}""")
                request.url.endsWith("generate_cred_by_code") ->
                    json("""{"code":0,"data":{"cred":"cred-1","token":"sign-1","userId":"user-1"}}""")
                request.url.endsWith("player/binding") -> json(arknightsBinding)
                else -> json("{}")
            }
        }

        val state = client(fake).pollQr("scan-1") as QrState.Success

        assertEquals("user-1", state.auth.accountId)
        assertEquals("cred-1", state.auth.cookies["cred"])
        assertEquals("sign-1", state.auth.cookies["token"])
        // OAuth token 必须一起存：cred 两小时就过期，没有它签到时换不了新凭据
        assertEquals("oauth-1", state.auth.cookies["oauth_token"])
        assertEquals("博士", state.auth.displayName)
    }

    @Test
    fun `明日方舟未签到会提交并带回奖励`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("player/binding") -> json(arknightsBinding)
                request.url.contains("game/attendance?") ->
                    json("""{"code":0,"data":{"records":[]}}""")
                request.url.endsWith("game/attendance") ->
                    json("""{"code":0,"data":{"awards":[{"resource":{"name":"龙门币"},"count":3000}]}}""")
                else -> json("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("cred" to "c", "token" to "t"),
            PlatformOptions(games = setOf("arknights")),
        ) {}

        assertTrue(result.success)
        assertEquals("明日方舟 1/1（龙门币×3000）", result.summary)
        assertEquals("finish", result.tasks["arknights"])
        assertEquals(1L, result.rewards["signed"])
        val sign = fake.requests.first { it.url.endsWith("game/attendance") && it.body != null }
        assertTrue(Regex("""^[0-9a-f]{32}$""").matches(sign.headers["sign"].orEmpty()))
        assertEquals("1", sign.headers["platform"])
        assertTrue(sign.body.orEmpty().contains("\"gameId\": \"1\""))
    }

    @Test
    fun `今天已经签过就不再提交`() {
        val today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"))
            .atStartOfDay(java.time.ZoneId.of("Asia/Shanghai"))
            .toEpochSecond() + 3600
        val fake = Fake { request ->
            when {
                request.url.endsWith("player/binding") -> json(arknightsBinding)
                request.url.contains("game/attendance?") ->
                    json("""{"code":0,"data":{"records":[{"ts":"$today"}]}}""")
                else -> json("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("cred" to "c", "token" to "t"),
            PlatformOptions(games = setOf("arknights")),
        ) {}

        assertTrue(result.success)
        assertEquals("明日方舟 1/1", result.summary)
        assertTrue(fake.requests.none { it.url.endsWith("game/attendance") && it.body != null })
    }

    @Test
    fun `终末地按角色头签到`() {
        val binding = """
            {"code":0,"data":{"list":[{"appCode":"endfield","bindingList":[
              {"uid":"acc-1","gameId":"3","gameName":"终末地","roles":[
                {"roleId":"r1","serverId":"s1","nickname":"管理员"}
              ]}
            ]}]}}
        """.trimIndent()
        val fake = Fake { request ->
            when {
                request.url.endsWith("player/binding") -> json(binding)
                request.url.endsWith("endfield/attendance") -> json("""{"code":0,"data":{}}""")
                else -> json("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("cred" to "c", "token" to "t"),
            PlatformOptions(games = setOf("endfield")),
        ) {}

        assertTrue(result.success)
        assertEquals("终末地 1/1", result.summary)
        val sign = fake.requests.single { it.url.endsWith("endfield/attendance") }
        assertEquals("3_r1_s1", sign.headers["sk-game-role"])
    }

    @Test
    fun `没有绑定角色时给出提示`() {
        val fake = Fake { request ->
            if (request.url.endsWith("player/binding")) json("""{"code":0,"data":{"list":[]}}""") else json("{}")
        }

        val result = client(fake).runDaily(
            mapOf("cred" to "c", "token" to "t"),
            PlatformOptions(games = setOf("arknights")),
        ) {}

        assertTrue(!result.success)
        assertEquals("没有找到绑定角色，先在森空岛绑定游戏账号", result.summary)
    }

    /* ------------------------------------------------ cred 过期自动刷新 */

    @Test
    fun `凭据过期时用 oauth 换一张新的再签一次`() {
        // 旧 cred 已经被服务端判过期（真机日志里的 401 + code 10000）
        var bindingCalls = 0
        val fake = Fake { request ->
            when {
                request.url.endsWith("player/binding") -> {
                    bindingCalls++
                    if (bindingCalls == 1) {
                        throw com.heybox.checkin.core.HeyboxHttpException(
                            401,
                            """{"code":10000,"message":"请求异常"}""",
                        )
                    } else {
                        json(arknightsBinding)
                    }
                }
                request.url.endsWith("oauth2/v2/grant") ->
                    json("""{"status":0,"data":{"code":"grant-2"}}""")
                request.url.endsWith("generate_cred_by_code") ->
                    json("""{"code":0,"data":{"cred":"cred-2","token":"sign-2","userId":"user-1"}}""")
                request.url.endsWith("game/attendance") ->
                    json("""{"code":0,"data":{"awards":[{"resource":{"name":"龙门币"},"count":3000}]}}""")
                request.url.contains("game/attendance?") -> json("""{"code":0,"data":{"records":[]}}""")
                else -> json("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("cred" to "stale", "token" to "stale-sign", "oauth_token" to "oauth-1"),
            PlatformOptions(games = setOf("arknights")),
        ) {}

        assertTrue("刷新后应该签到成功，实际：${result.summary}", result.success)
        // 第二次读角色用的是新 cred
        assertEquals("cred-2", result.refreshedCookies?.get("cred"))
        assertEquals("sign-2", result.refreshedCookies?.get("token"))
        // oauth token 要留着，下次还能再换
        assertEquals("oauth-1", result.refreshedCookies?.get("oauth_token"))
        assertTrue(fake.requests.any { it.url.endsWith("generate_cred_by_code") })
    }

    @Test
    fun `刷新时网络断了不算掉登录`() {
        val fake = Fake { request ->
            when {
                request.url.endsWith("player/binding") ->
                    throw com.heybox.checkin.core.HeyboxHttpException(
                        401,
                        """{"code":10000,"message":"请求异常"}""",
                    )
                request.url.endsWith("oauth2/v2/grant") -> throw java.io.IOException("连接超时")
                else -> json("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("cred" to "stale", "token" to "stale-sign", "oauth_token" to "oauth-1"),
            PlatformOptions(games = setOf("arknights")),
        ) {}

        assertTrue(!result.success)
        // 只是这一趟网络不通，oauth 还是好的：不能标成过期让用户重扫
        assertTrue(!result.sessionExpired)
        assertEquals(FailureKind.NETWORK, result.errorKind)
    }

    @Test
    fun `刷新过的新凭据会带回来让调用方落盘`() {        val fake = Fake { request ->
            when {
                request.url.endsWith("player/binding") -> json(arknightsBinding)
                request.url.contains("game/attendance?") -> json("""{"code":0,"data":{"records":[]}}""")
                request.url.endsWith("game/attendance") ->
                    json("""{"code":0,"data":{"awards":[{"resource":{"name":"龙门币"},"count":3000}]}}""")
                else -> json("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("cred" to "c", "token" to "t", "oauth_token" to "o"),
            PlatformOptions(games = setOf("arknights")),
        ) {}

        // 没触发刷新时不带多余凭据，避免每次签到都白写一次存储
        assertEquals(null, result.refreshedCookies)
    }

    @Test
    fun `没有 oauth token 时过期只能重登`() {
        val fake = Fake { request ->
            if (request.url.endsWith("player/binding")) {
                throw com.heybox.checkin.core.HeyboxHttpException(
                    401,
                    """{"code":10000,"message":"请求异常"}""",
                )
            } else {
                json("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("cred" to "stale", "token" to "stale-sign"),
            PlatformOptions(games = setOf("arknights")),
        ) {}

        assertTrue(result.sessionExpired)
        // 森空岛是网页登录，不是扫码；两种情况的提示要区分开
        assertEquals("登录已过期，请重新登录一次", result.summary)
        // 没有 oauth 就不该去瞎试换证接口
        assertTrue(fake.requests.none { it.url.endsWith("generate_cred_by_code") })
    }

    @Test
    fun `有 oauth token 时提示会自动续期`() {
        val fake = Fake { request ->
            if (request.url.endsWith("player/binding")) {
                throw com.heybox.checkin.core.HeyboxHttpException(
                    401,
                    """{"code":10000,"message":"请求异常"}""",
                )
            } else {
                json("{}")
            }
        }

        val result = client(fake).runDaily(
            mapOf("cred" to "stale", "token" to "stale-sign", "oauth_token" to "oauth-1"),
            PlatformOptions(games = setOf("arknights")),
        ) {}

        assertTrue(result.sessionExpired)
        // 有 oauth 就说明下次能自己换新 cred，用户只要重登这一次
        assertEquals("登录已过期，请重新登录一次（下次会自动续期）", result.summary)
    }
}
