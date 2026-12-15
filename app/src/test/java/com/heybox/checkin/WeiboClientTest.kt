package com.heybox.checkin

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.weibo.WeiboClient
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 微博：关注超话列表、逐个签到、登录失效。 */
class WeiboClientTest {

    private class Fake(private val handler: (PreparedRequest) -> String) : Transport {
        val requests = mutableListOf<PreparedRequest>()

        override fun execute(request: PreparedRequest): String {
            requests += request
            return handler(request)
        }

        override fun executeWithHeaders(request: PreparedRequest): TransportResponse =
            TransportResponse(execute(request))
    }

    private fun client(fake: Transport) = WeiboClient(PlatformHttp(fake), sleep = {})

    private fun page(vararg topics: Pair<String, String>, maxPage: Int = 1): String {
        val list = topics.joinToString(",") { (id, name) ->
            """{"oid":"1022:$id","topic_name":"$name"}"""
        }
        return """{"ok":1,"data":{"list":[$list],"max_page":$maxPage}}"""
    }

    private fun checkinOk(id: String) = """{"code":100000,"msg":"签到成功","title":"超话$id"}"""

    @Test
    fun `翻页取关注的超话并逐个签到`() {
        var listCalls = 0
        val fake = Fake { request ->
            when {
                request.url.contains("topicContent") -> {
                    listCalls++
                    if (listCalls == 1) {
                        page("100808aa" to "原神", "100808bb" to "崩铁", maxPage = 2)
                    } else {
                        page("100808cc" to "明日方舟", maxPage = 2)
                    }
                }
                request.url.endsWith("/ajax_proxy/chaohua/page/checkin") -> {
                    when {
                        request.body.orEmpty().contains("page_id=100808aa") -> checkinOk("aa")
                        request.body.orEmpty().contains("page_id=100808bb") ->
                            """{"code":382004,"msg":"今天已签到"}"""
                        else -> """{"code":382010,"msg":"已签到"}"""
                    }
                }
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf("SUB" to "sub-token", "SUBP" to "subp"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertEquals("微博 超话签到 3 个", result.summary)
        assertEquals("finish", result.tasks["topics"])
        assertEquals(3L, result.rewards["topics"])
        assertEquals(3L, result.rewards["signed"])
        // 两页列表 + 三次签到
        assertEquals(5, fake.requests.size)
        val sign = fake.requests.first { it.url.endsWith("page/checkin") }
        assertTrue(sign.body.orEmpty().contains("scene_id=pc_checkin"))
        assertTrue(sign.body.orEmpty().contains("page_id="))
        assertEquals("https://weibo.com/p/100808aa/super_index", sign.headers["Referer"])
        assertTrue(sign.headers["Cookie"].orEmpty().contains("SUB=sub-token"))
    }

    @Test
    fun `没有关注的超话不算失败`() {
        val fake = Fake { page(maxPage = 1) }

        val result = client(fake).runDaily(mapOf("SUB" to "sub"), PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals("微博 没有关注的超话", result.summary)
        assertEquals("none", result.tasks["topics"])
    }

    @Test
    fun `列表为空但登录态失效时仍按过期处理`() {
        val fake = Fake { request ->
            when {
                request.url.contains("topicContent") -> page(maxPage = 1)
                request.url.contains("getPrivacy") -> """{"ok":-100,"msg":"请先登录"}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(mapOf("SUB" to "guest"), PlatformOptions()) {}

        assertTrue(result.sessionExpired)
    }

    @Test
    fun `列表被重定向到登录页时按过期处理`() {
        val fake = Fake {
            throw HeyboxHttpException(302, """<a href="https://passport.weibo.com/visitor/visitor">login</a>""")
        }

        val result = client(fake).runDaily(mapOf("SUB" to "stale"), PlatformOptions()) {}

        assertTrue(result.sessionExpired)
    }

    @Test
    fun `列表返回访客页 HTML 时按过期处理`() {
        val fake = Fake { "<html>passport.weibo.com/visitor/visitor</html>" }

        val result = client(fake).runDaily(mapOf("SUB" to "stale"), PlatformOptions()) {}

        assertTrue(result.sessionExpired)
    }

    @Test
    fun `部分超话签到失败时其余照常`() {
        val fake = Fake { request ->
            when {
                request.url.contains("topicContent") ->
                    page("100808aa" to "原神", "100808bb" to "崩铁")
                request.body.orEmpty().contains("page_id=100808aa") -> checkinOk("aa")
                else -> """{"code":382005,"msg":"签到失败，请稍后再试"}"""
            }
        }

        val result = client(fake).runDaily(mapOf("SUB" to "sub"), PlatformOptions()) {}

        assertTrue(result.success)
        assertTrue(result.summary.contains("1/2"))
        assertTrue(result.summary.contains("1 个失败"))
        assertEquals("partial", result.tasks["topics"])
    }

    @Test
    fun `全部失败才报失败`() {
        val fake = Fake { request ->
            when {
                request.url.contains("topicContent") -> page("100808aa" to "原神")
                else -> """{"code":382005,"msg":"签到失败，请稍后再试"}"""
            }
        }

        val result = client(fake).runDaily(mapOf("SUB" to "sub"), PlatformOptions()) {}

        assertTrue(!result.success)
        assertTrue(result.summary.contains("签到失败"))
        assertTrue(!result.sessionExpired)
    }

    @Test
    fun `列表返回未登录时按登录过期处理`() {
        val fake = Fake { """{"ok":-100,"msg":"请先登录"}""" }

        val result = client(fake).runDaily(mapOf("SUB" to "stale"), PlatformOptions()) {}

        assertTrue(result.sessionExpired)
        assertEquals(FailureKind.SESSION, result.errorKind)
    }

    @Test
    fun `签到返回 100003 时按登录过期处理`() {
        val fake = Fake { request ->
            when {
                request.url.contains("topicContent") -> page("100808aa" to "原神")
                else -> """{"code":100003,"msg":"请先登录"}"""
            }
        }

        val result = client(fake).runDaily(mapOf("SUB" to "stale"), PlatformOptions()) {}

        assertTrue(result.sessionExpired)
    }

    @Test
    fun `没有 SUB 直接按登录过期`() {
        val fake = Fake { "{}" }

        val result = client(fake).runDaily(mapOf("SUBP" to "x"), PlatformOptions()) {}

        assertTrue(result.sessionExpired)
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `从首页 CONFIG 里取 uid 和昵称`() {
        val fake = Fake { request ->
            when {
                request.url == "https://weibo.com/" ->
                    """<html><script>${'$'}CONFIG['uid']='1234567890';</script></html>"""
                request.url.contains("/ajax/profile/info?uid=1234567890") ->
                    """{"ok":1,"data":{"user":{"id":1234567890,"screen_name":"冲浪选手"}}}"""
                else -> "{}"
            }
        }

        val profile = client(fake).profile(mapOf("SUB" to "sub"))!!

        assertEquals("1234567890", profile.uid)
        assertEquals("冲浪选手", profile.name)
    }

    @Test
    fun `首页没有 uid 时返回 null，交给调用方哈希兜底`() {
        val fake = Fake { "<html>login</html>" }

        assertNull(client(fake).profile(mapOf("SUB" to "sub")))
    }

    @Test
    fun `游客 uid 0 或读不到昵称时不算登录`() {
        val zero = Fake { request ->
            when {
                request.url == "https://weibo.com/" ->
                    """<html><script>${'$'}CONFIG['uid']='0';</script></html>"""
                else -> "{}"
            }
        }
        assertNull(client(zero).profile(mapOf("SUB" to "guest")))

        val noName = Fake { request ->
            when {
                request.url == "https://weibo.com/" ->
                    """<html><script>${'$'}CONFIG['uid']='1234567890';</script></html>"""
                else -> """{"ok":-100,"msg":"请先登录"}"""
            }
        }
        assertNull(client(noName).profile(mapOf("SUB" to "guest")))
    }

    @Test
    fun `签到接口 HTTP 432 按限流处理`() {
        val fake = Fake { request ->
            when {
                request.url.contains("topicContent") -> page("100808aa" to "原神")
                else -> throw HeyboxHttpException(432, "")
            }
        }

        val result = client(fake).runDaily(mapOf("SUB" to "sub"), PlatformOptions()) {}

        assertTrue(!result.success)
        assertEquals(FailureKind.RATE_LIMIT, result.errorKind)
    }

    @Test
    fun `一个超话断网、另一个签上时标出断网漏项`() {
        val fake = Fake { request ->
            when {
                request.url.contains("topicContent") ->
                    page("100808aa" to "原神", "100808bb" to "崩铁")
                request.url.endsWith("/ajax_proxy/chaohua/page/checkin") -> {
                    if (request.body.orEmpty().contains("page_id=100808bb")) {
                        throw java.io.IOException("连接超时")
                    }
                    checkinOk("aa")
                }
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(
            mapOf("SUB" to "sub-token", "SUBP" to "subp"),
            PlatformOptions(),
        ) {}

        assertTrue(result.success)
        assertTrue(result.networkIncomplete)
        assertEquals("partial", result.tasks["topics"])
        assertTrue(result.summary, result.summary.contains("1 个失败"))
    }
}
