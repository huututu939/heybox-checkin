package com.heybox.checkin

import com.heybox.checkin.core.PlatformHttpException
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.bilibili.BilibiliClient
import com.heybox.checkin.core.platform.bilibili.WatchTarget
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.runRecordFromJson
import com.heybox.checkin.data.toJsonObject
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B 站分享的请求形态与风控熔断。
 *
 * 背景：真实账号分享返回 `-403 账号异常,操作失败`；根因是 buvid3 没有服务端设备档案，
 * 且旧代码失败后每天都会再试。这里把「先建档、再分享、被拦就暂停」固定成契约。
 */
class BilibiliShareTest {

    private class Fake(private val handler: (PreparedRequest) -> TransportResponse) : Transport {
        val requests = mutableListOf<PreparedRequest>()

        override fun execute(request: PreparedRequest): String = executeWithHeaders(request).body

        override fun executeWithHeaders(request: PreparedRequest): TransportResponse {
            requests += request
            return handler(request)
        }
    }

    private fun client(fake: Transport) = BilibiliClient(PlatformHttp(fake))

    private val target = WatchTarget(aid = 123, cid = 456, bvid = "BV1xx", duration = 100)

    private val navOk =
        """{"code":0,"data":{"isLogin":true,"uname":"夜航","mid":42,"money":472,"level_info":{"current_level":5}}}"""

    private fun expLog(vararg entries: Triple<Int, String, String>): String {
        val items = entries.joinToString(",") { (delta, time, reason) ->
            """{"delta":$delta,"time":"$time","reason":"$reason"}"""
        }
        return """{"code":0,"data":{"list":[$items]}}"""
    }

    private fun today(): String {
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Shanghai"))
        return "%04d-%02d-%02d".format(
            cal.get(java.util.Calendar.YEAR),
            cal.get(java.util.Calendar.MONTH) + 1,
            cal.get(java.util.Calendar.DAY_OF_MONTH),
        )
    }

    private fun cookies() = mapOf(
        "SESSDATA" to "s",
        "bili_jct" to "csrf",
        "DedeUserID" to "42",
        "buvid3" to "B3",
        "buvid4" to "B4",
        "buvid_fp" to "B3",
        "b_nut" to "1",
        "_uuid" to "UUIDinfoc",
    )

    private fun options() = PlatformOptions(watch = false, share = true, manga = false, vip = false)

    @Test
    fun `分享被 -403 拦住会标记熔断并给出人话`() {
        val fake = Fake { request ->
            when {
                request.url.contains("web-interface/nav") -> TransportResponse(navOk)
                request.url.contains("exp/log") -> TransportResponse(expLog())
                request.url.contains("gaia-gateway/ExClimbWuzhi") ->
                    TransportResponse("""{"code":0,"message":"OK"}""")
                request.url.contains("share/add") ->
                    TransportResponse("""{"code":-403,"message":"账号异常,操作失败"}""")
                else -> TransportResponse("""{"code":0,"data":{}}""")
            }
        }

        val result = client(fake).runDaily(cookies(), options(), target)

        assertTrue(result.success)
        assertTrue(result.shareBlocked)
        assertEquals("blocked", result.tasks["share"])
        assertTrue(result.summary.contains("已暂停 7 天"))
        assertFalse("不要把上游原文当成用户文案", result.summary.contains("账号异常,操作失败"))
        // 先建档，再分享
        val gaiaAt = fake.requests.indexOfFirst { it.url.contains("ExClimbWuzhi") }
        val shareAt = fake.requests.indexOfFirst { it.url.contains("share/add") }
        assertTrue(gaiaAt >= 0)
        assertTrue(shareAt > gaiaAt)
    }

    @Test
    fun `暂停期内不再请求分享接口`() {
        val fake = Fake { request ->
            when {
                request.url.contains("web-interface/nav") -> TransportResponse(navOk)
                request.url.contains("exp/log") -> TransportResponse(expLog())
                else -> TransportResponse("""{"code":0,"data":{}}""")
            }
        }

        val result = client(fake).runDaily(cookies(), options(), target, skipShare = true)

        assertTrue(result.success)
        assertTrue(fake.requests.none { it.url.contains("share/add") })
        assertTrue(fake.requests.none { it.url.contains("ExClimbWuzhi") })
        assertEquals("blocked", result.tasks["share"])
        assertTrue(result.summary.contains("分享暂停中"))
    }

    @Test
    fun `HTTP 403 也按风控处理`() {
        val fake = Fake { request ->
            when {
                request.url.contains("web-interface/nav") -> TransportResponse(navOk)
                request.url.contains("exp/log") -> TransportResponse(expLog())
                request.url.contains("gaia-gateway/ExClimbWuzhi") ->
                    TransportResponse("""{"code":0,"message":"OK"}""")
                request.url.contains("share/add") -> throw PlatformHttpException(403, "<html>")
                else -> TransportResponse("""{"code":0,"data":{}}""")
            }
        }

        val result = client(fake).runDaily(cookies(), options(), target)

        assertTrue(result.shareBlocked)
        assertEquals("blocked", result.tasks["share"])
    }

    @Test
    fun `71000 当成今天已经分享过`() {
        val fake = Fake { request ->
            when {
                request.url.contains("web-interface/nav") -> TransportResponse(navOk)
                request.url.contains("exp/log") -> TransportResponse(expLog())
                request.url.contains("gaia-gateway/ExClimbWuzhi") ->
                    TransportResponse("""{"code":0,"message":"OK"}""")
                request.url.contains("share/add") ->
                    TransportResponse("""{"code":71000,"message":"重复分享"}""")
                else -> TransportResponse("""{"code":0,"data":{}}""")
            }
        }

        val result = client(fake).runDaily(cookies(), options(), target)

        assertFalse(result.shareBlocked)
        assertEquals("finish", result.tasks["share"])
    }

    @Test
    fun `-403 但经验流水已经有分享奖励时按已完成`() {
        var expCalls = 0
        val fake = Fake { request ->
            when {
                request.url.contains("web-interface/nav") -> TransportResponse(navOk)
                request.url.contains("exp/log") -> {
                    expCalls++
                    if (expCalls == 1) {
                        TransportResponse(expLog())
                    } else {
                        TransportResponse(expLog(Triple(5, "${today()} 16:18:03", "分享视频奖励")))
                    }
                }
                request.url.contains("gaia-gateway/ExClimbWuzhi") ->
                    TransportResponse("""{"code":0,"message":"OK"}""")
                request.url.contains("share/add") ->
                    TransportResponse("""{"code":-403,"message":"账号异常,操作失败"}""")
                else -> TransportResponse("""{"code":0,"data":{}}""")
            }
        }

        val result = client(fake).runDaily(cookies(), options(), target)

        assertFalse(result.shareBlocked)
        assertEquals("finish", result.tasks["share"])
    }

    @Test
    fun `分享只挑普通视频并带视频页 Referer`() {
        val fake = Fake { request ->
            when {
                request.url.contains("top/rcmd") -> TransportResponse(
                    """{"code":0,"data":{"item":[
                        {"goto":"live","id":1,"cid":0},
                        {"goto":"av","id":2,"cid":3,"bvid":"BV2","duration":10}
                    ]}}""",
                )
                else -> TransportResponse("""{"code":0,"data":{}}""")
            }
        }

        val picked = client(fake).pickVideo(cookies())

        assertEquals(2L, picked?.aid)
        assertEquals(3L, picked?.cid)
        assertEquals("BV2", picked?.bvid)
    }

    @Test
    fun `分享请求带网页端参数并使用视频页 Referer`() {
        val fake = Fake { request ->
            when {
                request.url.contains("web-interface/nav") -> TransportResponse(navOk)
                request.url.contains("exp/log") -> TransportResponse(expLog())
                request.url.contains("gaia-gateway/ExClimbWuzhi") ->
                    TransportResponse("""{"code":0,"message":"OK"}""")
                request.url.contains("share/add") -> TransportResponse("""{"code":0,"data":{}}""")
                else -> TransportResponse("""{"code":0,"data":{}}""")
            }
        }

        client(fake).runDaily(cookies(), options(), target)

        val share = fake.requests.first { it.url.contains("share/add") }
        assertEquals("https://www.bilibili.com/video/BV1xx", share.headers["Referer"])
        assertTrue(share.body.orEmpty().contains("aid=123"))
        assertTrue(share.body.orEmpty().contains("bvid=BV1xx"))
        assertTrue(share.body.orEmpty().contains("eab_x=1"))
        assertTrue(share.body.orEmpty().contains("source=web_normal"))
    }

    @Test
    fun `设备档案只上报一次`() {
        var gaiaCalls = 0
        val fake = Fake { request ->
            when {
                request.url.contains("web-interface/nav") -> TransportResponse(navOk)
                request.url.contains("exp/log") -> TransportResponse(expLog())
                request.url.contains("gaia-gateway/ExClimbWuzhi") -> {
                    gaiaCalls++
                    TransportResponse("""{"code":0,"message":"OK"}""")
                }
                request.url.contains("share/add") -> TransportResponse("""{"code":0,"data":{}}""")
                else -> TransportResponse("""{"code":0,"data":{}}""")
            }
        }
        val client = client(fake)

        val first = client.runDaily(cookies(), options(), target)
        val second = client.runDaily(first.refreshedCookies.orEmpty(), options(), target)

        assertEquals(1, gaiaCalls)
        assertEquals("B3", first.refreshedCookies?.get("bili_gaia_for"))
        assertTrue(second.success)
    }

    @Test
    fun `blocked 状态能写进历史再读出来`() {
        val record = RunRecord.fromPlatform(
            at = 1_700_000_000_000L,
            platform = Platform.BILIBILI,
            success = true,
            summary = "经验 +0\n分享暂停中",
            tasks = mapOf("share" to "blocked"),
        )

        val restored = runRecordFromJson(record.toJsonObject())

        assertEquals("blocked", restored?.taskStates?.get("share"))
    }

    @Test
    fun `没有视频时不发分享请求`() {
        val fake = Fake { request ->
            when {
                request.url.contains("web-interface/nav") -> TransportResponse(navOk)
                request.url.contains("exp/log") -> TransportResponse(expLog())
                else -> TransportResponse("""{"code":0,"data":{}}""")
            }
        }

        val result = client(fake).runDaily(cookies(), options(), watchTarget = null)

        assertTrue(fake.requests.none { it.url.contains("share/add") })
        assertNull(result.tasks["share"])
        assertTrue(result.summary.contains("没取到视频"))
    }
}
