package com.heybox.checkin

import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.bilibili.BilibiliClient
import com.heybox.checkin.core.platform.bilibili.WatchTarget
import com.heybox.checkin.data.PlatformOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B 站：设备指纹 Cookie、今天的经验流水、当天已做过的任务不再做第二遍。
 *
 * 背景是一份真机诊断包：用户重新扫码登录后，Cookie 里三个 buvid 全没了，
 * 请求被 B 站风控当成机器人（HTTP 403 + HTML 挑战页）。
 *
 * 投币功能已移除（B 站网页端一律要求人机验证），这里只测剩下的日常。
 */
class BilibiliClientTest {

    private class Fake(private val handler: (PreparedRequest) -> TransportResponse) : Transport {
        val requests = mutableListOf<PreparedRequest>()

        override fun execute(request: PreparedRequest): String = executeWithHeaders(request).body

        override fun executeWithHeaders(request: PreparedRequest): TransportResponse {
            requests += request
            return handler(request)
        }
    }

    private fun client(fake: Transport) = BilibiliClient(PlatformHttp(fake))

    private fun json(body: String, headers: Map<String, List<String>> = emptyMap()) =
        TransportResponse(body, headers)

    /** 今天（B 站服务器时区）的日期前缀。 */
    private fun today(): String {
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Shanghai"))
        return "%04d-%02d-%02d".format(
            cal.get(java.util.Calendar.YEAR),
            cal.get(java.util.Calendar.MONTH) + 1,
            cal.get(java.util.Calendar.DAY_OF_MONTH),
        )
    }

    private fun expLog(vararg entries: Triple<Int, String, String>): String {
        val items = entries.joinToString(",") { (delta, time, reason) ->
            """{"delta":$delta,"time":"$time","reason":"$reason"}"""
        }
        return """{"code":0,"data":{"list":[$items]}}"""
    }

    /** 要观看/分享得先有视频：平台层是从推荐流里挑一个。 */
    private val target = WatchTarget(aid = 123, cid = 456, bvid = "BV1xx", duration = 100)

    private val navOk = """{"code":0,"data":{"isLogin":true,"uname":"夜航","mid":42,"money":472,"level_info":{"current_level":5}}}"""

    /** 大会员有效的账号：vip.status = 1。 */
    private val navVip = """{"code":0,"data":{"isLogin":true,"uname":"夜航","mid":42,"money":472,"level_info":{"current_level":5},"vip":{"status":1,"type":1}}}"""

    /** 一个「什么都已经做过了」的账号：只有 nav 与经验流水有内容。 */
    private fun onlyNavAndExp(exp: String) = Fake { request ->
        when {
            request.url.contains("nav") -> json(navOk)
            request.url.contains("exp/log") -> json(exp)
            else -> json("""{"code":0,"data":{}}""")
        }
    }

    @Test
    fun `经验流水能看出今天做过哪几件事`() {
        val fake = onlyNavAndExp(
            expLog(
                Triple(20, "${today()} 09:52:40", "视频投币奖励"),
                Triple(5, "${today()} 09:51:00", "观看视频奖励"),
                Triple(5, "${today()} 16:18:03", "分享视频奖励"),
                Triple(5, "2026-12-14 08:00:00", "观看视频奖励"),
            ),
        )

        val progress = client(fake).todayProgress(mapOf("SESSDATA" to "s"))

        assertNotNull(progress)
        assertEquals(30L, progress!!.exp)
        assertTrue(progress.watched)
        assertTrue(progress.shared)
    }

    @Test
    fun `读不到流水时按没做过处理`() {
        val fake = Fake { json("""{"code":-101}""") }

        assertNull(client(fake).todayProgress(mapOf("SESSDATA" to "s")))
    }

    @Test
    fun `缺设备指纹时去 finger spi 补 buvid`() {
        val fake = Fake { request ->
            if (request.url.contains("finger/spi")) {
                json("""{"code":0,"data":{"b_3":"ABC-123","b_4":"DEF-456"}}""")
            } else {
                json(navOk)
            }
        }

        val merged = client(fake).ensureBrowserCookies(mapOf("SESSDATA" to "s"))

        assertEquals("ABC-123", merged["buvid3"])
        assertEquals("DEF-456", merged["buvid4"])
        // 原来的凭据不能丢
        assertEquals("s", merged["SESSDATA"])
        // 剩下的浏览器指纹本地生成
        assertNotNull(merged["b_nut"])
        assertNotNull(merged["_uuid"])
        assertTrue(merged["_uuid"].orEmpty().endsWith("infoc"))
        // buvid_fp 退回 buvid3（B 站前端也是这么干的）
        assertEquals("ABC-123", merged["buvid_fp"])
    }

    @Test
    fun `指纹齐全时不再请求`() {
        val fake = Fake { json(navOk) }
        val full = mapOf(
            "buvid3" to "a",
            "buvid4" to "b",
            "buvid_fp" to "c",
            "b_nut" to "d",
            "_uuid" to "e",
        )

        val merged = client(fake).ensureBrowserCookies(full)

        assertEquals("a", merged["buvid3"])
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `只有 buvid3 不算齐全，仍会把 buvid4 等补上`() {
        // 真机日志里就是这个状态：buvid3 有，buvid4 / buvid_fp / _uuid 全缺，
        // 投币直接被 verify_captcha_level2 拦。旧逻辑「有 buvid3 就跳过」是错的。
        val fake = Fake { request ->
            if (request.url.contains("finger/spi")) {
                json("""{"code":0,"data":{"b_3":"A","b_4":"B"}}""")
            } else {
                json(navOk)
            }
        }

        val merged = client(fake).ensureBrowserCookies(mapOf("buvid3" to "old", "SESSDATA" to "s"))

        assertTrue(fake.requests.any { it.url.contains("finger/spi") })
        // 旧 buvid3 可能已经被风控标记，连它一起换成新的一对
        assertEquals("A", merged["buvid3"])
        assertEquals("B", merged["buvid4"])
        assertNotNull(merged["_uuid"])
        assertEquals("A", merged["buvid_fp"])
    }

    @Test
    fun `buvid3 换了 buvid_fp 要跟着换`() {
        val fake = Fake { request ->
            if (request.url.contains("finger/spi")) {
                json("""{"code":0,"data":{"b_3":"NEW-3","b_4":"NEW-4"}}""")
            } else {
                json(navOk)
            }
        }

        val merged = client(fake).ensureBrowserCookies(
            mapOf("buvid3" to "OLD-3", "buvid_fp" to "OLD-3", "SESSDATA" to "s"),
        )

        assertEquals("NEW-3", merged["buvid3"])
        assertEquals("NEW-3", merged["buvid_fp"])
    }

    @Test
    fun `bili_ticket 生成后存进 Cookie`() {
        val fake = Fake { request ->
            when {
                request.url.contains("GenWebTicket") -> json(
                    """{"code":0,"data":{"ticket":"tkt-1","created_at":1700000000,"ttl":259200}}""",
                )
                else -> json(navOk)
            }
        }

        val merged = client(fake).ensureBiliTicket(mapOf("bili_jct" to "csrf-1"))

        assertEquals("tkt-1", merged["bili_ticket"])
        assertTrue((merged["bili_ticket_expires"]?.toLongOrNull() ?: 0L) > 0L)
        // csrf 必须带上：留空 B 站回 -111
        val req = fake.requests.first { it.url.contains("GenWebTicket") }
        assertTrue(req.url.contains("csrf=csrf-1"))
    }

    @Test
    fun `bili_ticket 没过期就不重新要`() {
        val fake = Fake { json(navOk) }
        val soon = System.currentTimeMillis() / 1000 + 86_400
        val merged = client(fake).ensureBiliTicket(
            mapOf("bili_ticket" to "tkt-old", "bili_ticket_expires" to soon.toString()),
        )

        assertEquals("tkt-old", merged["bili_ticket"])
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `今天已经分享过就不再分享`() {
        val fake = onlyNavAndExp(expLog(Triple(5, "${today()} 16:18:03", "分享视频奖励")))
        val options = PlatformOptions(watch = false, share = true)

        val result = client(fake).runDaily(mapOf("SESSDATA" to "s", "bili_jct" to "csrf", "DedeUserID" to "42", "buvid3" to "b"), options, target)

        assertTrue(fake.requests.none { it.url.contains("share/add") })
        assertEquals("finish", result.tasks["share"])
    }

    @Test
    fun `所有请求都用登录页的 UA`() {
        // 登录页 WebView 的 UA：会话是它建出来的，接口却用桌面 Chrome 去调，
        // B 站会把这种请求当成「冒用身份」，写操作回 -401 非法访问。
        val loginUa = "Mozilla/5.0 (Linux; Android 12; M2007J17C Build/SKQ1.211006.001; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/120.0.0.0 Mobile Safari/537.36"
        val fake = Fake { request ->
            when {
                request.url.contains("nav") -> json(navOk)
                request.url.contains("exp/log") -> json(expLog())
                else -> json("""{"code":0,"data":{}}""")
            }
        }
        val options = PlatformOptions(watch = false, share = false)

        BilibiliClient(PlatformHttp(fake, userAgent = loginUa))
            .runDaily(mapOf("SESSDATA" to "s", "bili_jct" to "csrf", "DedeUserID" to "42", "buvid3" to "b"), options, target)

        assertTrue(fake.requests.isNotEmpty())
        fake.requests.forEach { request ->
            assertEquals("${request.url} 的 UA 要和登录页一致", loginUa, request.headers["User-Agent"])
        }
    }

    @Test
    fun `不是大会员就不去领权益`() {
        // 真机实测：会员已过期时 B 站回 6034010 会员状态异常。
        // 白打一次请求没意义——nav 里已经说了有没有会员。
        val fake = Fake { request ->
            when {
                request.url.contains("nav") -> json(navOk)
                request.url.contains("exp/log") -> json(expLog())
                else -> json("""{"code":0,"data":{}}""")
            }
        }
        val options = PlatformOptions(watch = false, share = false, vip = true)

        val result = client(fake).runDaily(
            mapOf("SESSDATA" to "s", "bili_jct" to "csrf", "DedeUserID" to "42", "buvid3" to "b"),
            options,
            target,
        )

        assertTrue(fake.requests.none { it.url.contains("vip/privilege") })
        assertEquals("waiting", result.tasks["vip"])
    }

    @Test
    fun `是大会员就照常领权益`() {
        val fake = Fake { request ->
            when {
                request.url.contains("nav") -> json(navVip)
                request.url.contains("exp/log") -> json(expLog())
                request.url.contains("vip/privilege") -> json("""{"code":0,"data":{}}""")
                else -> json("""{"code":0,"data":{}}""")
            }
        }
        val options = PlatformOptions(watch = false, share = false, vip = true)

        val result = client(fake).runDaily(
            mapOf("SESSDATA" to "s", "bili_jct" to "csrf", "DedeUserID" to "42", "buvid3" to "b"),
            options,
            target,
        )

        assertTrue(fake.requests.any { it.url.contains("vip/privilege") })
        assertEquals("finish", result.tasks["vip"])
    }
}
