package com.heybox.checkin

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.QrState
import com.heybox.checkin.core.platform.cloud189.Cloud189Client
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * 天翼云盘：扫码登录、换会话与续期、签到、登录失效的判定。
 *
 * 响应形状取自 2026-12 的真实返回：被拒时换会话是 400 + `res_code` 一段英文说明，
 * 签到遇到无效会话是 302，轮询接口票据失效走 `result` / `msg`。
 */
class Cloud189ClientTest {

    private class Fake(private val handler: (PreparedRequest) -> String) : Transport {
        val requests = mutableListOf<PreparedRequest>()

        override fun execute(request: PreparedRequest): String {
            requests += request
            return handler(request)
        }

        override fun executeWithHeaders(request: PreparedRequest): TransportResponse =
            TransportResponse(execute(request))
    }

    /** 官方登录表单页的形态：变量声明之间用逗号 / 分号隔开。 */
    private val loginHtml = """
        <script type="text/javascript">
          var clientType = '10020', appKey = '8025431004',
            lt = "LT-VALUE-0001",
            paramId = "PARAM-VALUE-0001";
          var reqId = "REQ-VALUE-0001";
        </script>
    """.trimIndent()

    /** 跟随重定向去过哪些地址。 */
    private val followed = mutableListOf<String>()

    private fun client(fake: Transport) = Cloud189Client(
        PlatformHttp(fake),
        follow = { url ->
            followed += url
            loginHtml
        },
        now = { 1_700_000_000_000L },
    )

    private fun session(
        access: String = "ACCESS-OLD",
        refresh: String = "REFRESH-OLD",
        loginName: String = "13800138000",
    ) = """{"res_code":0,"res_message":"成功","accessToken":"$access","refreshToken":"$refresh",""" +
        """"familySessionKey":"FAM-KEY-1","familySessionSecret":"FAM-SECRET-1",""" +
        """"loginName":"$loginName","sessionKey":"SESSION-KEY-1"}"""

    private val sizeInfo = """{"res_code":0,"res_message":"成功",""" +
        """"cloudCapacityInfo":{"totalSize":10737418240,"usedSize":1073741824,"freeSize":9663676416},""" +
        """"familyCapacityInfo":{"totalSize":0,"usedSize":0,"freeSize":0}}"""

    private val redirect =
        "https://m.cloud.189.cn/zhuanti/2020/loginErrorPc/index.html?appId=8025431004&paras=TICKET-1&sign=SIGN-1"

    private fun qrKey(fake: Transport): String {
        val withUuid = Fake { request ->
            if (request.url.contains("getUUID.do")) {
                """{"result":0,"msg":"操作成功","uuid":"https://open.e.189.cn/api/account/qrClinentLogin.do?paras=new_uuid%3Dabc%7C8025431004","encryuuid":"ENCRY-UUID-1","encodeuuid":"x"}"""
            } else {
                fake.execute(request)
            }
        }
        return client(withUuid).generateQr().second
    }

    /* ------------------------------------------------------------------ 登录 */

    @Test
    fun `取二维码：登录页参数进 key，二维码内容就是 uuid 那段链接`() {
        val fake = Fake { request ->
            when {
                request.url.contains("getUUID.do") ->
                    """{"result":0,"msg":"操作成功","uuid":"https://open.e.189.cn/api/account/qrClinentLogin.do?paras=new_uuid%3Dabc%7C8025431004","encryuuid":"ENCRY-UUID-1","encodeuuid":"x"}"""
                else -> "{}"
            }
        }

        val (link, key) = client(fake).generateQr()

        assertEquals("https://open.e.189.cn/api/account/qrClinentLogin.do?paras=new_uuid%3Dabc%7C8025431004", link)
        assertTrue(key, key.contains("LT-VALUE-0001"))
        assertTrue(key, key.contains("PARAM-VALUE-0001"))
        assertTrue(key, key.contains("REQ-VALUE-0001"))
        assertTrue(key, key.contains("ENCRY-UUID-1"))
        // 登录页入口只走了一次跟随重定向
        assertEquals(1, followed.size)
        val call = fake.requests.single()
        assertEquals("https://open.e.189.cn/api/logbox/oauth2/getUUID.do", call.url)
        assertEquals("appId=8025431004", call.body)
        assertEquals("https://open.e.189.cn", call.headers["Referer"])
    }

    @Test
    fun `登录页读不到参数时不生成二维码`() {
        val broken = Cloud189Client(
            PlatformHttp(Fake { "{}" }),
            follow = { "<html>风控</html>" },
        )

        val error = runCatching { broken.generateQr() }.exceptionOrNull()

        assertTrue(error?.message.orEmpty().contains("登录页读取失败"))
    }

    @Test
    fun `轮询：等待扫码、已扫、过期三种状态`() {
        val statuses = ArrayDeque(listOf("-106", "-11002", "-11001"))
        val fake = Fake { request ->
            assertTrue(request.url, request.url.contains("qrcodeLoginState.do"))
            """{"status":${statuses.removeFirst()}}"""
        }
        val client = client(fake)
        val key = qrKey(fake)

        assertTrue(client.pollQr(key) is QrState.Waiting)
        assertTrue(client.pollQr(key) is QrState.Scanned)
        assertTrue(client.pollQr(key) is QrState.Expired)

        val poll = fake.requests.last { it.url.contains("qrcodeLoginState.do") }
        val body = poll.body.orEmpty()
        assertTrue(body, body.contains("appId=8025431004"))
        assertTrue(body, body.contains("clientType=10020"))
        assertTrue(body, body.contains("encryuuid=ENCRY-UUID-1"))
        assertTrue(body, body.contains("paramId=PARAM-VALUE-0001"))
        // date 按北京时间格式化，不是 UTC
        assertTrue(body, body.contains("date=2023-11-15+"))
        assertEquals("REQ-VALUE-0001", poll.headers["Reqid"])
        assertEquals("LT-VALUE-0001", poll.headers["lt"])
    }

    @Test
    fun `扫码成功：用回调地址换会话，账号名存哈希、展示名脱敏`() {
        val fake = Fake { request ->
            when {
                request.url.contains("qrcodeLoginState.do") -> """{"status":0,"redirectUrl":"$redirect"}"""
                request.url.contains("getSessionForPC") -> session()
                else -> "{}"
            }
        }
        val client = client(fake)
        val key = qrKey(fake)

        val state = client.pollQr(key)

        val auth = (state as QrState.Success).auth
        assertEquals(Cloud189Client.accountHash("13800138000"), auth.accountId)
        assertEquals("138****8000", auth.displayName)
        assertEquals("ACCESS-OLD", auth.cookies["accessToken"])
        assertEquals("REFRESH-OLD", auth.cookies["refreshToken"])
        // sessionKey 每天都会换，不进凭据；账号名是手机号，也不能明文进凭据
        assertNull(auth.cookies["sessionKey"])
        assertFalse(auth.cookies.toString().contains("13800138000"))
        assertFalse(auth.accountId.contains("138"))

        val exchange = fake.requests.single { it.url.contains("getSessionForPC") }
        assertTrue(exchange.url, exchange.url.contains("redirectURL=https%3A%2F%2Fm.cloud.189.cn"))
        // 参数在地址里、请求体为空，和网页端一致
        assertEquals("", exchange.body)
        assertEquals("https://cloud.189.cn/web/main/", exchange.headers["Referer"])
    }

    @Test
    fun `没给账号名时拿 accessToken 的哈希兜底`() {
        val fake = Fake { request ->
            when {
                request.url.contains("qrcodeLoginState.do") -> """{"status":0,"redirectUrl":"$redirect"}"""
                request.url.contains("getSessionForPC") -> session(loginName = "")
                else -> "{}"
            }
        }
        val client = client(fake)
        val key = qrKey(fake)

        val auth = (client.pollQr(key) as QrState.Success).auth

        assertEquals(Cloud189Client.accountHash("ACCESS-OLD"), auth.accountId)
        assertNull(auth.displayName)
    }

    @Test
    fun `票据失效时轮询按失败处理`() {
        val fake = Fake { request ->
            when {
                request.url.contains("qrcodeLoginState.do") -> """{"result":-20099,"msg":"页面已过期，刷新页面后重试"}"""
                request.url.contains("getUUID.do") ->
                    """{"result":0,"uuid":"https://open.e.189.cn/api/account/qrClinentLogin.do?paras=x","encryuuid":"E"}"""
                else -> "{}"
            }
        }
        val client = client(fake)
        val key = client.generateQr().second

        val state = client.pollQr(key)

        assertTrue(state is QrState.Failed)
        assertEquals("页面已过期，刷新页面后重试", (state as QrState.Failed).message)
    }

    @Test
    fun `回调地址已被用过时提示重新扫码`() {
        val fake = Fake { request ->
            when {
                request.url.contains("qrcodeLoginState.do") -> """{"status":0,"redirectUrl":"$redirect"}"""
                request.url.contains("getSessionForPC") ->
                    throw HeyboxHttpException(400, """{"res_message":"analysis redirectURL abnormal","res_code":"AnalysisRedirectURLAbnormal"}""")
                request.url.contains("getUUID.do") ->
                    """{"result":0,"uuid":"https://open.e.189.cn/api/account/qrClinentLogin.do?paras=x","encryuuid":"E"}"""
                else -> "{}"
            }
        }
        val client = client(fake)
        val key = client.generateQr().second

        val state = client.pollQr(key)

        assertEquals("登录结果已失效，请重新扫码", (state as QrState.Failed).message)
    }

    /* ------------------------------------------------------------------ 每日 */

    private val tokens = mapOf(
        "accessToken" to "ACCESS-OLD",
        "refreshToken" to "REFRESH-OLD",
    )

    private fun daily(handler: (PreparedRequest) -> String) = Fake { request -> handler(request) }

    private fun happy(request: PreparedRequest): String = when {
        request.url.contains("getSessionForPC") -> session()
        request.url.contains("userSign.action") -> """{"isSign":"false","netdiskBonus":30}"""
        request.url.contains("getUserSizeInfo") -> sizeInfo
        else -> "{}"
    }

    @Test
    fun `换会话、签到、读容量，新 token 带回去`() {
        val fake = daily(::happy)

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals("天翼云盘 签到成功 +30 MB", result.summary)
        assertEquals(mapOf("sign" to "finish"), result.tasks)
        assertEquals(1L, result.rewards["signed"])
        assertEquals(30L, result.rewards["bonus"])
        assertEquals(10240L, result.rewards["capacity"])
        // 三个请求，顺序是换会话 → 签到 → 容量；容量字节数换算成 MB
        assertEquals(
            listOf("getSessionForPC.action", "userSign.action", "getUserSizeInfo.action"),
            fake.requests.map { it.url.substringAfterLast('/').substringBefore('?') },
        )
        assertTrue(fake.requests[0].url.contains("accessToken=ACCESS-OLD"))
        assertTrue(fake.requests[1].url == "https://cloud.189.cn/api/portal/mkt/userSign.action?rand=1700000000000&clientType=TELEANDROID&version=9.0.6&model=KB2000&sessionKey=SESSION-KEY-1")
        assertTrue(fake.requests[1].url.contains("clientType=TELEANDROID&version=9.0.6&model=KB2000"))
        assertTrue(fake.requests[1].url.contains("sessionKey=SESSION-KEY-1"))
        // 服务端没换发新 token，凭据没变就不必写回
        assertNull(result.refreshedCookies)
    }

    @Test
    fun `用 accessToken 换会话时响应不带 token 字段也照常签到`() {
        // 2026-12-21 真机日志：getSessionForPC 只回 sessionKey / sessionSecret / loginName，
        // 没有 accessToken、refreshToken；不能把它当成「登录凭据不完整」
        val fake = daily { request ->
            when {
                request.url.contains("getSessionForPC") ->
                    """{"res_code":0,"res_message":"成功","familySessionKey":"FAM-KEY-1","familySessionSecret":"FAM-SECRET-1",""" +
                        """"loginName":"13800138000","sessionKey":"SESSION-KEY-1","sessionSecret":"SESSION-SECRET-1"}"""
                else -> happy(request)
            }
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals("天翼云盘 签到成功 +30 MB", result.summary)
        assertNull(result.refreshedCookies)
        assertTrue(fake.requests[1].url.contains("sessionKey=SESSION-KEY-1"))
    }

    @Test
    fun `服务端换发了新 token 就带回去`() {
        val fake = daily { request ->
            when {
                request.url.contains("getSessionForPC") -> session(access = "ACCESS-NEW", refresh = "REFRESH-NEW")
                else -> happy(request)
            }
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals("ACCESS-NEW", result.refreshedCookies?.get("accessToken"))
        assertEquals("REFRESH-NEW", result.refreshedCookies?.get("refreshToken"))
    }

    @Test
    fun `今天已经签过：不算失败，也不把接口自报的数字记成奖励`() {
        val fake = daily { request ->
            if (request.url.contains("userSign.action")) """{"isSign":"true","netdiskBonus":30}""" else happy(request)
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals("天翼云盘 今日已签到", result.summary)
        assertEquals(1L, result.rewards["signed"])
        assertNull(result.rewards["bonus"])
        // 容量照常读
        assertEquals(10240L, result.rewards["capacity"])
    }

    @Test
    fun `isSign 是 JSON 布尔时也认`() {
        val fake = daily { request ->
            if (request.url.contains("userSign.action")) """{"isSign":true,"netdiskBonus":30}""" else happy(request)
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertEquals("天翼云盘 今日已签到", result.summary)
        assertNull(result.rewards["bonus"])
    }

    @Test
    fun `容量读不到不影响签到结果`() {
        val fake = daily { request ->
            if (request.url.contains("getUserSizeInfo")) {
                throw HeyboxHttpException(400, """{"errorCode":"InvalidSessionKey","errorMsg":"cookieUserSession is null or invalid"}""")
            }
            happy(request)
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals(30L, result.rewards["bonus"])
        assertNull(result.rewards["capacity"])
    }

    @Test
    fun `accessToken 被拒时用 refreshToken 续一张再换会话`() {
        var sessions = 0
        val fake = daily { request ->
            when {
                request.url.contains("getSessionForPC") -> {
                    sessions++
                    if (sessions == 1) {
                        throw HeyboxHttpException(
                            400,
                            """{"res_message":"error in login get unifyAccountInfo is null","res_code":"UserInvalidOpenToken"}""",
                        )
                    }
                    session(access = "ACCESS-NEW", refresh = "REFRESH-NEW")
                }
                request.url.contains("refreshToken.do") ->
                    """{"expiresIn":604800,"accessToken":"ACCESS-NEW","refreshToken":"REFRESH-NEW"}"""
                else -> happy(request)
            }
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals("ACCESS-NEW", result.refreshedCookies?.get("accessToken"))
        assertEquals("REFRESH-NEW", result.refreshedCookies?.get("refreshToken"))
        assertEquals(
            listOf("getSessionForPC.action", "refreshToken.do", "getSessionForPC.action", "userSign.action", "getUserSizeInfo.action"),
            fake.requests.map { it.url.substringAfterLast('/').substringBefore('?') },
        )
        val renew = fake.requests[1]
        assertTrue(renew.body.orEmpty().contains("clientId=8025431004"))
        assertTrue(renew.body.orEmpty().contains("refreshToken=REFRESH-OLD"))
        assertTrue(renew.body.orEmpty().contains("grantType=refresh_token"))
    }

    @Test
    fun `续期时服务端没给新 refreshToken 就沿用旧的`() {
        var sessions = 0
        val fake = daily { request ->
            when {
                request.url.contains("getSessionForPC") -> {
                    sessions++
                    if (sessions == 1) {
                        throw HeyboxHttpException(400, """{"res_message":"x","res_code":"UserInvalidOpenToken"}""")
                    }
                    session(access = "ACCESS-NEW")
                }
                request.url.contains("refreshToken.do") -> """{"expiresIn":604800,"accessToken":"ACCESS-NEW"}"""
                else -> happy(request)
            }
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals("REFRESH-OLD", result.refreshedCookies?.get("refreshToken"))
        assertEquals("ACCESS-NEW", result.refreshedCookies?.get("accessToken"))
    }

    @Test
    fun `refreshToken 也作废了才算登录过期`() {
        val fake = daily { request ->
            when {
                request.url.contains("getSessionForPC") ->
                    throw HeyboxHttpException(400, """{"res_message":"x","res_code":"UserInvalidOpenToken"}""")
                request.url.contains("refreshToken.do") -> """{"result":-117,"msg":"InvalidRefreshToken"}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertFalse(result.success)
        assertTrue(result.sessionExpired)
        assertEquals(FailureKind.SESSION, result.errorKind)
        // 不会被反复打：换会话一次、续期一次就停
        assertEquals(2, fake.requests.size)
    }

    @Test
    fun `续期返回系统繁忙时不标登录过期`() {
        val fake = daily { request ->
            when {
                request.url.contains("getSessionForPC") ->
                    throw HeyboxHttpException(400, """{"res_message":"x","res_code":"UserInvalidOpenToken"}""")
                request.url.contains("refreshToken.do") ->
                    """{"result":-1,"msg":"系统繁忙，请稍后重试"}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertFalse(result.success)
        assertFalse(result.sessionExpired)
        assertEquals(FailureKind.SERVER, result.errorKind)
    }

    @Test
    fun `续期响应里的 JSON null 不会把 null 写回凭据`() {
        var sessions = 0
        val fake = daily { request ->
            when {
                request.url.contains("getSessionForPC") -> {
                    sessions++
                    if (sessions == 1) {
                        throw HeyboxHttpException(400, """{"res_message":"x","res_code":"UserInvalidOpenToken"}""")
                    }
                    session(access = "ACCESS-NEW", refresh = "REFRESH-OLD")
                }
                request.url.contains("refreshToken.do") ->
                    """{"expiresIn":604800,"accessToken":"ACCESS-NEW","refreshToken":null}"""
                request.url.contains("userSign.action") -> """{"isSign":false,"netdiskBonus":10}"""
                request.url.contains("getUserSizeInfo") -> sizeInfo
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals("REFRESH-OLD", result.refreshedCookies?.get("refreshToken"))
    }

    @Test
    fun `换会话返回 SystemBusy 时不算掉登录`() {
        val fake = daily { request ->
            when {
                request.url.contains("getSessionForPC") ->
                    """{"res_code":"SystemBusy","res_message":"系统繁忙，请稍后重试"}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertFalse(result.success)
        assertFalse(result.sessionExpired)
    }

    @Test
    fun `续期成功但换会话仍被拒时，新凭据也要带回`() {
        // 续期会换发一对新 token，旧的多半已经作废：这次没带回去，第二天一定要求重登
        val fake = daily { request ->
            when {
                request.url.contains("getSessionForPC") ->
                    throw HeyboxHttpException(400, """{"res_message":"x","res_code":"UserInvalidOpenToken"}""")
                request.url.contains("refreshToken.do") ->
                    """{"expiresIn":604800,"accessToken":"ACCESS-NEW","refreshToken":"REFRESH-NEW"}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertTrue(result.sessionExpired)
        assertEquals("ACCESS-NEW", result.refreshedCookies?.get("accessToken"))
        assertEquals("REFRESH-NEW", result.refreshedCookies?.get("refreshToken"))
    }

    @Test
    fun `续期成功但换会话断网时，按网络失败并带回新凭据`() {
        var sessions = 0
        val fake = daily { request ->
            when {
                request.url.contains("getSessionForPC") -> {
                    sessions++
                    if (sessions == 1) {
                        throw HeyboxHttpException(400, """{"res_message":"x","res_code":"UserInvalidOpenToken"}""")
                    }
                    throw IOException("连接超时")
                }
                request.url.contains("refreshToken.do") ->
                    """{"expiresIn":604800,"accessToken":"ACCESS-NEW","refreshToken":"REFRESH-NEW"}"""
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertFalse(result.success)
        assertFalse(result.sessionExpired)
        assertEquals(FailureKind.NETWORK, result.errorKind)
        assertEquals("ACCESS-NEW", result.refreshedCookies?.get("accessToken"))
    }

    @Test
    fun `什么凭据都没有直接按登录过期，不发请求`() {
        val fake = daily(::happy)

        // 凭据里只剩些不相干的键也算没有
        val result = client(fake).runDaily(mapOf("sessionKey" to "SESSION-KEY-OLD"), PlatformOptions()) {}

        assertTrue(result.sessionExpired)
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `只有 refreshToken 时跳过换会话直接续期`() {
        var sessions = 0
        val fake = daily { request ->
            when {
                request.url.contains("getSessionForPC") -> {
                    sessions++
                    session(access = "ACCESS-NEW", refresh = "REFRESH-NEW")
                }
                request.url.contains("refreshToken.do") ->
                    """{"expiresIn":604800,"accessToken":"ACCESS-NEW","refreshToken":"REFRESH-NEW"}"""
                else -> happy(request)
            }
        }

        val result = client(fake).runDaily(mapOf("refreshToken" to "REFRESH-OLD"), PlatformOptions()) {}

        assertTrue(result.success)
        assertEquals(1, sessions)
        assertEquals(
            listOf("refreshToken.do", "getSessionForPC.action", "userSign.action", "getUserSizeInfo.action"),
            fake.requests.map { it.url.substringAfterLast('/').substringBefore('?') },
        )
    }

    @Test
    fun `被限流不算登录过期`() {
        val fake = daily { request ->
            if (request.url.contains("getSessionForPC")) throw HeyboxHttpException(429, """{"message":"Too many requests"}""")
            happy(request)
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertFalse(result.success)
        assertFalse(result.sessionExpired)
        assertEquals(FailureKind.RATE_LIMIT, result.errorKind)
    }

    @Test
    fun `换会话遇到网络故障按网络失败处理`() {
        val fake = daily { request ->
            if (request.url.contains("getSessionForPC")) throw IOException("连接超时")
            happy(request)
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertFalse(result.success)
        assertFalse(result.sessionExpired)
        assertEquals(FailureKind.NETWORK, result.errorKind)
    }

    @Test
    fun `换会话回了一整页 HTML 时不标过期`() {
        val fake = daily { request ->
            if (request.url.contains("getSessionForPC")) throw HeyboxHttpException(502, "<html>bad gateway</html>")
            happy(request)
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertFalse(result.success)
        assertFalse(result.sessionExpired)
        assertEquals(FailureKind.SERVER, result.errorKind)
    }

    @Test
    fun `续期接口被限流时按限流失败，不标过期也不丢下已刷新的凭据`() {
        val fake = daily { request ->
            when {
                request.url.contains("getSessionForPC") ->
                    throw HeyboxHttpException(400, """{"res_message":"x","res_code":"UserInvalidOpenToken"}""")
                request.url.contains("refreshToken.do") -> throw HeyboxHttpException(429, """{"message":"Too many requests"}""")
                else -> "{}"
            }
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertFalse(result.success)
        assertFalse(result.sessionExpired)
        assertEquals(FailureKind.RATE_LIMIT, result.errorKind)
    }

    @Test
    fun `签到遇到无效会话被 302 跳走：按失败处理，不算掉登录`() {
        val fake = daily { request ->
            if (request.url.contains("userSign.action")) throw HeyboxHttpException(302, "<html>302 Found</html>")
            happy(request)
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertFalse(result.success)
        assertFalse(result.sessionExpired)
        assertEquals(FailureKind.OTHER, result.errorKind)
    }

    @Test
    fun `签到响应里没有可识别的字段时不当作成功`() {
        val fake = daily { request ->
            if (request.url.contains("userSign.action")) """{"res_code":0,"res_message":"成功"}""" else happy(request)
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertFalse(result.success)
        assertTrue(result.summary.contains("无法识别"))
    }

    @Test
    fun `签到断网按网络失败`() {
        val fake = daily { request ->
            if (request.url.contains("userSign.action")) throw IOException("连接被重置")
            happy(request)
        }

        val result = client(fake).runDaily(tokens, PlatformOptions()) {}

        assertFalse(result.success)
        assertEquals(FailureKind.NETWORK, result.errorKind)
    }

    /* ------------------------------------------------------------------ 账号名 */

    @Test
    fun `账号名只露头尾`() {
        assertEquals("138****8000", Cloud189Client.maskLoginName("13800138000"))
        assertEquals("us***@example.com", Cloud189Client.maskLoginName("user@example.com"))
        assertEquals("a***@example.com", Cloud189Client.maskLoginName("a@example.com"))
        // 短名只露头尾各一个：四个字符露两头各两个等于没脱
        assertEquals("a***d", Cloud189Client.maskLoginName("abcd"))
        assertEquals("a***d", Cloud189Client.maskLoginName("acd"))
        assertEquals("***", Cloud189Client.maskLoginName("ab"))
    }

    @Test
    fun `账号哈希稳定且不分大小写`() {
        val hash = Cloud189Client.accountHash("13800138000")
        assertEquals(16, hash.length)
        assertEquals(hash, Cloud189Client.accountHash(" 13800138000 "))
        assertEquals(Cloud189Client.accountHash("User@Example.com"), Cloud189Client.accountHash("user@example.com"))
    }
}
